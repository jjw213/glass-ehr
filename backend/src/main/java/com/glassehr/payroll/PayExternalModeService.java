package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayExtStore.ExtRow;
import com.glassehr.payroll.PayExtStore.Statement;
import com.glassehr.payroll.PayRunStore.Run;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 외부 묶음을 계산 결과로 고정한다. 이후 확정·되돌리기·공개·누계는 공통 경로를 쓴다. */
@Service
public class PayExternalModeService {
    private final PayRetroStore retro;
    private final PayRunService service;
    private final PayRunStore runs;
    private final PayExtStore external;
    private final PayItemStore items;
    private final PayCalcStore calc;
    private final PayExtResultService comparison;

    public PayExternalModeService(PayRunService service, PayRunStore runs, PayExtStore external,
            PayItemStore items, PayCalcStore calc, PayExtResultService comparison, PayRetroStore retro) {
        this.retro = retro;
        this.comparison = comparison;
        this.service = service;
        this.runs = runs;
        this.external = external;
        this.items = items;
        this.calc = calc;
    }

    public record Decision(long sourceId, int installmentNo, long amount, Boolean included) {}

    public record Change(String calcMode, Long batchId, List<Decision> decisions) {
        public Change(String calcMode, Long batchId) {
            this(calcMode, batchId, List.of());
        }
    }

    private List<InsuranceAdjustment.Posting> reconcile(String enter, Run run, Set<Long> targets, List<Decision> decisions) {
        var pending = new HashMap<Long, Decision>();
        for (var d : decisions) {
            if (d == null || d.included() == null || pending.put(d.sourceId(), d) != null) {
                throw PayrollInputException.badRequest("정산 회차마다 포함 여부를 한 번씩 선택해 주세요");
            }
        }
        var postings = new ArrayList<InsuranceAdjustment.Posting>();
        if (PayRunService.REGULAR.equals(run.runKind())) {
            runs.lockEnter(enter);
            for (var source : calc.adjustments(enter, run.payMonth())) {
                if (!targets.contains(source.empId())) continue;
                for (int i = 0; i < source.plan().size(); i++) {
                    var payment = source.plan().get(i);
                    if (!payment.month().equals(run.payMonth())) continue;
                    var d = pending.remove(source.id());
                    if (d == null || d.installmentNo() != i + 1 || d.amount() != payment.amount()) {
                        throw PayrollInputException.conflict("보험 정산 회차와 금액을 새로 확인하고 포함 여부를 선택해 주세요");
                    }
                    if (d.included()) {
                        if (source.paidCount() != i) {
                            throw PayrollInputException.conflict("이전 보험 정산 회차부터 반영하고 확정해 주세요");
                        }
                        postings.add(new InsuranceAdjustment.Posting(source, payment));
                    }
                }
            }
        }
        if (!pending.isEmpty()) throw PayrollInputException.conflict("이 차수의 보험 정산 일정이 아니에요. 새로 확인해 주세요");
        return postings;
    }

    @Transactional
    public PayRunService.RunView change(AuthUser user, long id, Change change) {
        String enter = user.enterCd();
        Run run = service.lockRun(enter, id);
        if (!List.of("INPUT", "CALCULATED").contains(run.stage())) {
            throw PayrollInputException.conflict("확정 전 차수에서만 계산 방식을 바꿀 수 있어요");
        }
        if ("INTERNAL".equals(change.calcMode()) && change.batchId() == null) {
            if ("EXTERNAL".equals(run.calcMode())) {
                calc.deleteRun(enter, id);
                runs.setMode(enter, id, "INTERNAL", null, null, user.loginId());
            }
            return service.detail(user, id);
        }
        Long batch = change.batchId();
        if (!"EXTERNAL".equals(change.calcMode()) || batch == null) {
            throw PayrollInputException.badRequest("계산 방식과 외부 결과 묶음을 확인해 주세요");
        }
        if (!retro.forRun(enter, id).isEmpty()) {
            throw PayrollInputException.conflict("소급 반영을 먼저 취소한 뒤 외부 계산으로 전환해 주세요");
        }
        external.batch(enter, id, batch).orElseThrow(() -> PayrollInputException.notFound("외부 묶음을 찾을 수 없어요"));
        var targets = runs.targets(enter, id).stream().map(PayRunStore.Target::empId).collect(Collectors.toSet());
        var decisions = change.decisions() == null ? List.<Decision>of() : change.decisions();
        var postings = reconcile(enter, run, targets, decisions);
        // 같은 묶음은 다시 쓰지 않아 최초 내부 계산과의 대조 건수를 유지한다.
        if ("EXTERNAL".equals(run.calcMode()) && batch.equals(runs.externalBatch(enter, id))) {
            if (!decisions.isEmpty()) {
                external.clearAdjustments(enter, id);
                calc.insertAdjustments(enter, id, postings);
            }
            return "INPUT".equals(run.stage()) ? service.advance(user, id, "INPUT") : service.detail(user, id);
        }
        Map<Long, Statement> statements = external.statements(enter, id, batch);
        if (targets.isEmpty() || !targets.equals(statements.keySet())) {
            throw PayrollInputException.conflict("외부 묶음에 대상자가 누락되거나 초과했어요");
        }
        var rows = external.rows(enter, batch);
        var byEmp = rows.stream().collect(Collectors.groupingBy(ExtRow::empId));
        var codes = items.list(enter).stream().filter(i -> i.covers(run.payMonth().atEndOfMonth()))
                .collect(Collectors.toMap(PayItemStore.Row::itemCode, Function.identity()));
        // 외부 행에는 총액만 있다. 한도가 없는 종류만 전액 비과세로 확정할 수 있다.
        var unlimited = items.nontaxKinds().stream()
                .filter(k -> k.limitItemCode() == null && k.limitPeriod() == null)
                .map(PayItemStore.NontaxKind::kindCode).collect(Collectors.toSet());
        for (ExtRow row : rows) {
            var item = codes.get(row.itemCode());
            if (row.amount() != 0 && item != null && PayItemService.PAY.equals(item.itemKind())
                    && PayItemService.NONTAX.equals(item.taxType()) && !unlimited.contains(item.nontaxKind())) {
                throw PayrollInputException.conflict(item.itemName()
                        + " 항목의 과세·비과세 금액을 확인할 수 없어 외부 결과를 반영할 수 없어요");
            }
        }
        // 기존 우리 계산이 있을 때만 교체 전에 대조한다. 차이 자체는 확정을 막지 않는다.
        Integer differences = "INTERNAL".equals(run.calcMode()) && runs.hasResults(enter, id)
                ? comparison.recon(enter, id, batch).summary().diffCount() : null;
        long version = calc.nextVersion(enter, id);
        calc.deleteRun(enter, id);
        for (Statement s : statements.values()) {
            write(enter, id, batch, version, user.loginId(), s, byEmp.getOrDefault(s.empId(), List.of()), codes);
        }
        // 외부 보험료 합계는 그대로 두고 확인한 회차만 확정 잔액에 연결한다.
        calc.insertAdjustments(enter, id, postings);
        runs.setMode(enter, id, "EXTERNAL", batch, differences, user.loginId());
        return "INPUT".equals(run.stage()) ? service.advance(user, id, "INPUT") : service.detail(user, id);
    }

    private void write(String enter, long id, long batch, long version, String actor, Statement s, List<ExtRow> rows,
            Map<String, PayItemStore.Row> codes) {
        var pay = new ArrayList<PayCalcEngine.Line>();
        var kinds = new ArrayList<String>();
        var deductions = new ArrayList<PayCalcStore.DeductRow>();
        var insurance = new ArrayList<PayCalcStore.InsuranceRow>();
        long gross = 0, deduct = 0, nontax = 0;
        Long income = null, local = null;
        for (ExtRow row : rows) {
            String code = row.itemCode();
            long amount = row.amount();
            if (code.startsWith("SYS.")) {
                switch (code) {
                    case "SYS.INCOME_TAX" -> income = amount;
                    case "SYS.LOCAL_TAX" -> local = amount;
                    default -> insurance.add(new PayCalcStore.InsuranceRow(s.empId(),
                            SocialInsuranceCalculator.Kind.valueOf(code.substring(4)).name(), 0,
                            Math.max(0, amount), Math.min(0, amount), amount, 0, false, "외부"));
                }
            } else {
                var item = codes.get(code);
                if (item == null) {
                    throw PayrollInputException.conflict("귀속월에 적용되는 급여항목이 없어요. 매핑을 확인해 주세요");
                }
                if (PayItemService.PAY.equals(item.itemKind())) {
                    long exempt = PayItemService.NONTAX.equals(item.taxType()) ? amount : 0;
                    pay.add(new PayCalcEngine.Line(code, item.itemName(), amount, null, s.basis(), List.of(),
                            amount - exempt, exempt));
                    kinds.add(item.nontaxKind());
                    gross = Math.addExact(gross, amount);
                    nontax = Math.addExact(nontax, exempt);
                    continue;
                }
                deductions.add(new PayCalcStore.DeductRow(s.empId(), code, item.itemName(), amount, "외부", List.of()));
            }
            deduct = Math.addExact(deduct, amount);
        }
        if (pay.isEmpty() || !s.matches(gross, deduct)) {
            throw PayrollInputException.conflict("지급 항목과 지급합계·공제합계·실지급액이 모두 있고 서로 맞는지 확인해 주세요");
        }
        var result = new PayCalcEngine.Result(s.empId(), pay, List.of(), gross, gross - nontax, nontax);
        calc.insertResult(enter, id, result, kinds, income, local, "외부", batch, version, actor);
        calc.insertDeductions(enter, id, deductions);
        calc.insertInsurances(enter, id, insurance);
    }
}
