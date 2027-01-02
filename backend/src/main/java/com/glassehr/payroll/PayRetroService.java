package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayCalcStore.ItemRow;
import com.glassehr.payroll.PayCalcStore.ResultRow;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import com.glassehr.payroll.PayRunStore.Run;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 임금 인상 소급 재산정과 소급 차수 반영(#511, docs/payroll-design.md 10장, DECISIONS #510).
 * <ol>
 *   <li>인상 적용 기간의 원래 귀속월마다 우리 계산(INTERNAL) 정기 확정본(CONFIRMED·PAID)만 임금을 바꿔 다시 계산한다
 *       ({@link PayCalcService#simulate}). 확정본(pay_result*)과 임금 이력은 바꾸지 않는다.</li>
 *   <li>항목별 차액 = 재산정액 − (확정본 금액 + 이미 반영한 같은 달 소급분). 비과세는 원래 귀속월의 한도로 다시 판정한 결과다.</li>
 *   <li>세액: 소급분은 근로를 제공한 날이 속하는 원래 귀속월의 근로소득이다(소득세법 시행령 제49조제1항제1호,
 *       소득세 집행기준 134-0-2). 원래 귀속월의 간이세액을 다시 계산해 기존 세액과의 차액을 지급 차수에서 원천징수한다.</li>
 *   <li>귀속연도가 다른 소급은 재연말정산·지급명세서 수정 제출이 따라와 409(후속 이슈). 기타(OTHER) 차수 반영도 후속.</li>
 *   <li>과거 4대보험료는 다시 산정하지 않는다(설계 10.3, 각 공단 정산).</li>
 * </ol>
 * 법인은 세션에서만 꺼낸다.
 */
@Service
public class PayRetroService {

    private static final Set<String> CLOSED = Set.of("CONFIRMED", "PAID");
    private static final Set<String> OPEN = Set.of("INPUT", "CALCULATED");
    private static final int REASON_MAX = 500;

    private final PayRunService runService;
    private final PayRunStore runs;
    private final PayCalcStore results;
    private final PayCalcService calc;
    private final PayRetroStore store;
    private final PayItemStore items;
    private final PayrollInputWriter writer;
    private final PayrollInputStore inputs;

    public PayRetroService(PayRunStore runs, PayCalcStore results, PayCalcService calc, PayRetroStore store,
            PayItemStore items, PayrollInputWriter writer, PayrollInputStore inputs, PayRunService runService) {
        this.runService = runService;
        this.runs = runs;
        this.results = results;
        this.calc = calc;
        this.store = store;
        this.items = items;
        this.writer = writer;
        this.inputs = inputs;
    }

    public record EmpWage(Long empId, String wageType, Long amount) {
    }

    /** effectiveFrom = 인상 적용일(매월 1일), toMonth = 재산정할 마지막 원래 귀속월. */
    public record Request(LocalDate effectiveFrom, YearMonth toMonth, List<EmpWage> employees, String reason) {
    }

    public record ItemDiff(String itemCode, String itemName, long paid, long recalculated, long diff, long diffTaxable,
            long diffNontax, String nontaxKind) {
    }

    public record EmpMonth(long empId, String origMonth, long origRunId, String wageType, long wageAmount,
            List<ItemDiff> items, long taxableDiff, long nontaxDiff, long incomeTaxBefore, long incomeTaxAfter,
            long incomeTaxDiff, long localTaxDiff, long flatNontaxDiff) {
    }

    /** blockers 가 있으면 반영할 수 없다. notes 는 수기 처리 안내(외부 결과 달 등). */
    public record Preview(long runId, List<EmpMonth> rows, List<String> blockers, List<String> notes, long totalPay,
            long totalIncomeTax, long totalLocalTax) {
    }

    public record SettingView(String taxableItem, String nontaxItem) {
    }

    public record BatchView(long batchId, LocalDate effectiveFrom, String toMonth, String reason, String status,
            String createdBy, java.time.LocalDateTime createdAt, List<EmpMonth> rows) {
    }

    public record ItemOption(String itemCode, String itemName, String taxType) {
    }

    /** 소급분 항목으로 고를 수 있는 것: 지급·원장 금액(INPUT) 항목. 같은 코드의 여러 버전은 마지막 버전 이름으로 하나. */
    public List<ItemOption> settingItems(AuthUser user) {
        java.util.Map<String, ItemOption> byCode = new java.util.TreeMap<>();
        for (PayItemStore.Row r : items.list(user.enterCd())) {
            if (PayItemService.PAY.equals(r.itemKind()) && r.usesLedgerAmount()) {
                byCode.put(r.itemCode(), new ItemOption(r.itemCode(), r.itemName(), r.taxType()));
            }
        }
        return List.copyOf(byCode.values());
    }

    public SettingView setting(AuthUser user) {
        return store.setting(user.enterCd()).map(s -> new SettingView(s.taxableItem(), s.nontaxItem()))
                .orElse(new SettingView(null, null));
    }

    /** 소급분 원장 금액 항목 지정: 지급·원장 금액(INPUT) 항목이어야 하고 둘이 달라야 한다. */
    @Transactional
    public SettingView saveSetting(AuthUser user, SettingView req) {
        String enterCd = user.enterCd();
        String taxable = blankToNull(req.taxableItem());
        String nontax = blankToNull(req.nontaxItem());
        if (taxable == null || nontax == null || taxable.equals(nontax)) {
            throw PayrollInputException.badRequest("소급분(과세)·소급분(비과세) 항목을 서로 다르게 골라 주세요");
        }
        List<PayItemStore.Row> all = items.list(enterCd);
        for (String code : List.of(taxable, nontax)) {
            boolean ok = all.stream().anyMatch(r -> r.itemCode().equals(code) && PayItemService.PAY.equals(r.itemKind())
                    && r.usesLedgerAmount());
            if (!ok) {
                throw PayrollInputException.badRequest(code + " 는 지급 항목이고 계산 방식이 원장 금액이어야 해요");
            }
        }
        var next = new PayRetroStore.Setting(taxable, nontax);
        if (store.lockSetting(enterCd).filter(next::equals).isEmpty() && store.hasActiveLines(enterCd)) {
            throw PayrollInputException.conflict("반영 중인 소급 내역이 있어 소급분 항목을 변경할 수 없어요");
        }
        store.saveSetting(enterCd, next, user.loginId());
        return new SettingView(taxable, nontax);
    }

    /** 차액 미리보기. 저장하지 않는다. */
    @Transactional(readOnly = true)
    public Preview preview(AuthUser user, long runId, Request req) {
        Run run = runs.find(user.enterCd(), runId).orElseThrow(() -> PayrollInputException.notFound("차수를 찾을 수 없어요"));
        return compute(user, run, req, store.setting(user.enterCd()));
    }

    /** 소급 차수에 반영한다. 막힘이 있으면 409. 같은 차수에 반영 중인 같은 사원·귀속월은 교체한다. */
    @Transactional
    public BatchView apply(AuthUser user, long runId, Request req) {
        String enterCd = user.enterCd();
        Run run = runService.lockRun(enterCd, runId);
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty() || reason.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("반영 근거를 1~" + REASON_MAX + "자로 적어 주세요");
        }
        // 설정 변경과 반영을 직렬화해 차액 비교와 원장 기록에 같은 코드를 쓴다.
        var setting = store.lockSetting(enterCd);
        Preview p = compute(user, run, req, setting);
        if (!p.blockers().isEmpty()) {
            throw PayrollInputException.conflict("소급 반영을 막는 항목이 있어요: " + String.join(" / ", p.blockers()));
        }
        if (p.rows().isEmpty()) {
            throw PayrollInputException.conflict("반영할 소급 차액이 없어요");
        }
        PayRetroStore.Setting s = setting.orElseThrow();
        long batchId = store.insertBatch(enterCd, runId, req.effectiveFrom(), req.toMonth(), reason, user.loginId());
        String ledgerReason = "임금 인상 소급 #" + batchId + " · " + reason;
        if (ledgerReason.length() > REASON_MAX) ledgerReason = ledgerReason.substring(0, REASON_MAX);
        for (EmpMonth m : p.rows()) {
            store.replaceActive(enterCd, runId, m.empId(), m.origMonth());
            if (!m.items().isEmpty()) {
                store.insertLine(enterCd, new PayRetroStore.Line(batchId, m.empId(), m.origMonth(), m.origRunId(),
                        m.wageType(), m.wageAmount(), m.taxableDiff(), m.nontaxDiff(), m.incomeTaxDiff(), m.localTaxDiff(),
                        "ACTIVE", m.flatNontaxDiff()), m.items().stream().map(i -> new PayRetroStore.Item(batchId, m.empId(), m.origMonth(),
                        i.itemCode(), i.itemName(), i.paid(), i.recalculated(), i.diff(), i.diffTaxable(), i.diffNontax(),
                        i.nontaxKind())).toList());
            }
            // 원장에는 원래 귀속월별 합계만 넣는다(source_ref = 원래 귀속월). 0 이면 이전 반영 행을 취소한다.
            writer.putPayItem(enterCd, m.empId(), run.payMonth(), s.taxableItem(), m.taxableDiff(),
                    PayrollInputSource.RETRO, m.origMonth(), ledgerReason, user.loginId());
            writer.putPayItem(enterCd, m.empId(), run.payMonth(), s.nontaxItem(), m.nontaxDiff(),
                    PayrollInputSource.RETRO, m.origMonth(), ledgerReason, user.loginId());
        }
        return view(enterCd, store.lockBatch(enterCd, batchId).orElseThrow());
    }

    /** 반영 취소: 이 건이 넣은(교체되지 않은) 원장 행만 취소한다. 다른 지급 행·수기 조정은 그대로. 확정 뒤 409. */
    @Transactional
    public BatchView cancel(AuthUser user, long runId, long batchId, String reason) {
        String enterCd = user.enterCd();
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty() || why.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("취소 사유를 1~" + REASON_MAX + "자로 적어 주세요");
        }
        Run run = runService.lockRun(enterCd, runId);
        PayRetroStore.Batch b = store.lockBatch(enterCd, batchId).filter(x -> x.runId() == runId)
                .orElseThrow(() -> PayrollInputException.notFound("소급 반영 건을 찾을 수 없어요"));
        if (!"APPLIED".equals(b.status())) {
            throw PayrollInputException.conflict("이미 취소된 소급 반영이에요");
        }
        if (!OPEN.contains(run.stage())) {
            throw PayrollInputException.conflict("차수가 " + run.stage() + " 단계라 소급 반영을 취소할 수 없어요. 확정을 되돌린 뒤 취소해 주세요");
        }
        PayRetroStore.Setting s = store.setting(enterCd).orElseThrow(
                () -> PayrollInputException.conflict("소급분 항목 설정이 없어요"));
        YearMonth month = run.payMonth();
        for (PayRetroStore.Line l : store.lines(enterCd, batchId)) {
            if (!"ACTIVE".equals(l.status())) continue;
            for (String code : List.of(s.taxableItem(), s.nontaxItem())) {
                inputs.findActive(enterCd, l.empId(), month, PayrollInputSource.RETRO, l.origMonth(), code)
                        .ifPresent(row -> writer.cancel(enterCd, row.inputId(), "소급 반영 #" + batchId + " 취소 · " + why,
                                user.loginId()));
            }
        }
        store.cancelBatch(enterCd, batchId, user.loginId());
        return view(enterCd, store.lockBatch(enterCd, batchId).orElseThrow());
    }

    @Transactional(readOnly = true)
    public List<BatchView> batches(AuthUser user, long runId) {
        String enterCd = user.enterCd();
        runs.find(enterCd, runId).orElseThrow(() -> PayrollInputException.notFound("차수를 찾을 수 없어요"));
        return store.batches(enterCd, runId).stream().map(b -> view(enterCd, b)).toList();
    }

    private BatchView view(String enterCd, PayRetroStore.Batch b) {
        Map<String, List<PayRetroStore.Item>> byLine = store.items(enterCd, b.batchId()).stream()
                .collect(Collectors.groupingBy(i -> i.empId() + ":" + i.origMonth()));
        List<EmpMonth> rows = store.lines(enterCd, b.batchId()).stream().map(l -> new EmpMonth(l.empId(), l.origMonth(),
                l.origRunId(), l.wageType(), l.wageAmount(), byLine.getOrDefault(l.empId() + ":" + l.origMonth(),
                        List.of()).stream().map(i -> new ItemDiff(i.itemCode(), i.itemName(), i.paidAmount(),
                        i.recalcAmount(), i.diffAmount(), i.diffTaxable(), i.diffNontax(), i.nontaxKind())).toList(),
                l.taxableDiff(), l.nontaxDiff(), 0, 0, l.incomeTaxDiff(), l.localTaxDiff(), l.flatNontaxDiff())).toList();
        return new BatchView(b.batchId(), b.effectiveFrom(), b.toMonth(), b.reason(), b.status(), b.createdBy(),
                b.createdAt(), rows);
    }

    private Preview compute(AuthUser user, Run run, Request req, java.util.Optional<PayRetroStore.Setting> setting) {
        String enterCd = user.enterCd();
        if (req == null || req.effectiveFrom() == null || req.toMonth() == null || req.employees() == null
                || req.employees().isEmpty()) {
            throw PayrollInputException.badRequest("인상 적용일·마지막 귀속월·대상 사원을 입력해 주세요");
        }
        if (req.effectiveFrom().getDayOfMonth() != 1) {
            // 계산 엔진은 귀속월 말일의 임금 한 행으로 그 달을 계산한다(월 중 임금 분할 없음). 월 중간 인상은 수기 조정.
            throw PayrollInputException.badRequest("인상 적용일은 매월 1일이어야 해요. 월 중간 인상분은 수기 소급 조정으로 넣어 주세요");
        }
        YearMonth from = YearMonth.from(req.effectiveFrom());
        YearMonth to = req.toMonth();
        if (to.isBefore(from)) {
            throw PayrollInputException.badRequest("마지막 귀속월이 인상 적용 월보다 앞서요");
        }
        Map<Long, Wage> wages = new HashMap<>();
        for (EmpWage e : req.employees()) {
            if (e == null || e.empId() == null || e.amount() == null || e.amount() <= 0
                    || !("MONTHLY".equals(e.wageType()) || "ANNUAL".equals(e.wageType()))) {
                throw PayrollInputException.badRequest("사원마다 인상 임금(월급·연봉, 1원 이상)을 입력해 주세요");
            }
            if (wages.put(e.empId(), new Wage(0, e.empId(), e.wageType(), e.amount(), req.effectiveFrom(), null, null,
                    null)) != null) {
                throw PayrollInputException.badRequest("같은 사원이 두 번 들어 있어요");
            }
        }
        if (!PayRunService.REGULAR.equals(run.runKind()) || !PayRunService.INTERNAL.equals(run.calcMode())) {
            throw PayrollInputException.conflict("소급분은 우리 계산 정기 차수에만 반영해요. 기타 차수 반영은 후속 기능이에요");
        }
        if (!OPEN.contains(run.stage())) {
            throw PayrollInputException.conflict("차수가 " + run.stage() + " 단계라 소급분을 반영할 수 없어요");
        }
        if (!run.payMonth().isAfter(to)) {
            throw PayrollInputException.badRequest("소급분은 마지막 원래 귀속월보다 뒤 귀속월 차수에 반영해요");
        }
        if (from.getYear() != run.payMonth().getYear() || to.getYear() != run.payMonth().getYear()) {
            throw PayrollInputException.conflict("귀속연도가 다른 소급은 재연말정산·지급명세서 수정 제출이 필요해 아직 반영할 수 없어요."
                    + " 같은 해 귀속월만 골라 주세요");
        }
        PayRetroStore.Setting s = setting.orElseThrow(() -> PayrollInputException.conflict(
                "급여 설정에서 소급분(과세)·소급분(비과세) 원장 항목을 먼저 지정해 주세요"));
        Set<String> retroItems = Set.of(s.taxableItem(), s.nontaxItem());

        List<String> blockers = new ArrayList<>();
        Set<Long> payable = runs.targets(enterCd, run.runId()).stream()
                .filter(t -> t.retireDate() == null || !t.retireDate().isBefore(run.payMonth().atDay(1)))
                .map(PayRunStore.Target::empId).collect(Collectors.toSet());
        for (EmpWage e : req.employees()) {
            if (run.targetsLoadedAt() == null || !payable.contains(e.empId())) {
                blockers.add("사원 " + e.empId() + " 은 지급 차수 대상자가 아니거나 지급월 전에 퇴직해 소급분을 지급할 수 없어요");
            }
        }
        List<String> notes = new ArrayList<>();
        Map<YearMonth, Run> closed = new HashMap<>();
        for (Run r : runs.list(enterCd, from, to)) {
            if (!PayRunService.REGULAR.equals(r.runKind())) continue;
            if (PayRunService.INTERNAL.equals(r.calcMode()) && CLOSED.contains(r.stage())) {
                closed.put(r.payMonth(), r);
            } else if (PayRunService.EXTERNAL.equals(r.calcMode())) {
                notes.add(r.payMonth() + " 외부 결과 차수라 자동 재산정하지 않아요. 차액은 수기 소급 조정으로 넣어 주세요");
            }
        }
        List<EmpMonth> rows = new ArrayList<>();
        // 같은 연도만 재산정한다. 앞선 귀속월에서 DB 사용액 대비 달라진 금액만 다음 달 한도에 반영한다.
        Map<Long, Map<String, Long>> annualAdjustments = new HashMap<>();
        var active = store.activeNontax(enterCd, run.runId()).stream().collect(Collectors.groupingBy(
                PayRetroStore.ActiveNontax::origRunId, Collectors.groupingBy(PayRetroStore.ActiveNontax::empId)));
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            Run orig = closed.get(m);
            if (orig == null) {
                notes.add(m + " 확정된 우리 계산 정기 차수가 없어 건너뛰어요");
                continue;
            }
            String month = m.format(PayRetroStore.YYYYMM);
            Map<Long, PayCalcService.Sim> sims = calc.simulate(user, orig, wages, annualAdjustments);
            Map<Long, List<ItemRow>> paidItems = results.items(enterCd, orig.runId()).stream()
                    .collect(Collectors.groupingBy(ItemRow::empId));
            Map<Long, ResultRow> paid = results.results(enterCd, orig.runId()).stream()
                    .collect(Collectors.toMap(ResultRow::empId, r -> r, (a, b) -> a));
            for (EmpWage e : req.employees()) {
                PayCalcService.Sim sim = sims.get(e.empId());
                ResultRow before = paid.get(e.empId());
                if (sim == null || before == null) {
                    notes.add(m + " 사원 " + e.empId() + " 은 그 달 확정 결과가 없어 건너뛰어요");
                    continue;
                }
                String label = m + " 사원 " + e.empId();
                // 추가 입력을 복원하지 못해 보류된 항목을 0원으로 비교하면 기존 수당이 감액된다.
                var failures = sim.result().warnings().stream().filter(w -> !w.note()).toList();
                if (!failures.isEmpty()) {
                    for (var w : failures) {
                        blockers.add(label + " 재산정 실패: " + (w.itemCode() == null ? "" : w.itemCode() + " ") + w.message());
                    }
                    continue;
                }
                PayRetroStore.Prior prior = store.prior(enterCd, e.empId(), month, run.runId());
                List<ItemDiff> diffs = diffs(paidItems.getOrDefault(e.empId(), List.of()), sim.result().lines(),
                        prior, retroItems, sim.kinds());
                // 교체 시 기존 차액은 이미 DB에 있다. 새 차액이 0이라 취소되는 경우도 빼 준다.
                var changes = annualAdjustments.computeIfAbsent(e.empId(), id -> new HashMap<>());
                for (var old : active.getOrDefault(orig.runId(), Map.of()).getOrDefault(e.empId(), List.of())) {
                    changes.merge(old.kind(), -old.amount(), Long::sum);
                }
                for (ItemDiff diff : diffs) {
                    if (diff.nontaxKind() != null && diff.diffNontax() != 0) {
                        changes.merge(diff.nontaxKind(), diff.diffNontax(), Long::sum);
                    }
                }
                if (diffs.isEmpty()) {
                    // 같은 차수의 기존 반영만 제거한다. 새 지급·세액 차액은 남기지 않는다.
                    if (store.hasActiveLine(enterCd, run.runId(), e.empId(), month)) {
                        long tax = before.incomeTax() == null ? 0 : before.incomeTax() + prior.incomeTax();
                        rows.add(new EmpMonth(e.empId(), month, orig.runId(), e.wageType(), e.amount(), diffs,
                                0, 0, tax, tax, 0, 0, 0));
                    }
                    continue;
                }
                long taxable = diffs.stream().mapToLong(ItemDiff::diffTaxable).sum();
                long nontax = diffs.stream().mapToLong(ItemDiff::diffNontax).sum();
                if (before.incomeTax() == null || before.localTax() == null || sim.tax() == null) {
                    blockers.add(label + ": 확정본이나 재산정의 세액을 계산하지 못해 차액을 낼 수 없어요");
                    continue;
                }
                long incomeDiff = sim.tax().incomeTax() - before.incomeTax() - prior.incomeTax();
                long localDiff = sim.tax().localTax() - before.localTax() - prior.localTax();
                if (taxable < 0 || nontax < 0) {
                    blockers.add(label + ": 차액이 음수예요. 임금 인하·감액은 수기 소급 조정으로 처리해 주세요");
                }
                List<String> conflicts = store.manualConflicts(enterCd, e.empId(), month,
                        diffs.stream().map(ItemDiff::itemCode).toList());
                if (!conflicts.isEmpty()) {
                    blockers.add(label + ": 같은 달·항목에 수기 소급 조정이 있어요(" + String.join(", ", conflicts) + ")");
                }
                List<Long> others = store.openRunsWith(enterCd, e.empId(), month, run.runId());
                if (!others.isEmpty()) {
                    blockers.add(label + ": 다른 미확정 차수(" + others.stream().map(String::valueOf)
                            .collect(Collectors.joining(", ")) + ")에 이미 반영 중이에요. 그 차수에서 취소한 뒤 반영해 주세요");
                }
                rows.add(new EmpMonth(e.empId(), month, orig.runId(), e.wageType(), e.amount(), diffs, taxable, nontax,
                        before.incomeTax() + prior.incomeTax(), sim.tax().incomeTax(), incomeDiff, localDiff,
                        sim.flatApplied() ? nontax : 0));
            }
        }
        LocalDate day = run.payMonth().atEndOfMonth();
        var versions = items.list(enterCd);
        var decisionsFor = calc.itemDecisions(enterCd, day, versions);
        for (var entry : rows.stream().collect(Collectors.groupingBy(EmpMonth::empId)).entrySet()) {
            long empId = entry.getKey();
            long taxable = entry.getValue().stream().mapToLong(EmpMonth::taxableDiff).sum();
            long nontax = entry.getValue().stream().mapToLong(EmpMonth::nontaxDiff).sum();
            blockers.addAll(PayCalcService.retroBlockers(empId, day, versions, decisionsFor.apply(empId), s, taxable, nontax));
        }
        long totalPay = rows.stream().mapToLong(r -> r.taxableDiff() + r.nontaxDiff()).sum();
        return new Preview(run.runId(), rows, blockers, notes, totalPay,
                rows.stream().mapToLong(EmpMonth::incomeTaxDiff).sum(), rows.stream().mapToLong(EmpMonth::localTaxDiff).sum());
    }

    /** 항목별 차액. 소급분 항목 줄(이전 소급 반영)은 양쪽이 같아 비교하지 않는다. 차액이 모두 0인 항목은 뺀다. */
    static List<ItemDiff> diffs(List<ItemRow> paid, List<PayCalcEngine.Line> recalculated, PayRetroStore.Prior prior,
            Set<String> retroItems, Map<String, String> kinds) {
        Map<String, ItemRow> before = new HashMap<>();
        paid.forEach(i -> before.put(i.itemCode(), i));
        Map<String, PayCalcEngine.Line> after = new HashMap<>();
        recalculated.forEach(l -> after.put(l.code(), l));
        Set<String> codes = new LinkedHashSet<>();
        paid.forEach(i -> codes.add(i.itemCode()));
        recalculated.forEach(l -> codes.add(l.code()));
        codes.addAll(prior.items().keySet());
        List<ItemDiff> out = new ArrayList<>();
        for (String code : codes) {
            if (retroItems.contains(code)) continue;
            ItemRow b = before.get(code);
            PayCalcEngine.Line a = after.get(code);
            long[] p = prior.items().getOrDefault(code, new long[3]);
            long paidAmount = (b == null ? 0 : b.amount()) + p[0];
            long recalc = a == null ? 0 : a.amount();
            long diffTaxable = (a == null ? 0 : a.taxable()) - (b == null ? 0 : b.taxable()) - p[1];
            long diffNontax = (a == null ? 0 : a.nontax()) - (b == null ? 0 : b.nontax()) - p[2];
            if (recalc - paidAmount == 0 && diffTaxable == 0 && diffNontax == 0) continue;
            String name = a != null ? a.name() : b != null ? b.itemName() : code;
            out.add(new ItemDiff(code, name, paidAmount, recalc, recalc - paidAmount, diffTaxable, diffNontax,
                    b != null && b.nontaxKind() != null ? b.nontaxKind() : kinds.get(code)));
        }
        return out;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
