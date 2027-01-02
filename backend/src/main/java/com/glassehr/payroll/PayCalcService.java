package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalRateItem;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalScope;
import com.glassehr.legalrate.LegalScopeException;
import com.glassehr.legalrate.LegalScopeKey;
import com.glassehr.payroll.PayCalcEngine.AverageDaily;
import com.glassehr.payroll.PayCalcEngine.CalcMethod;
import com.glassehr.payroll.PayCalcEngine.DailyWage;
import com.glassehr.payroll.PayCalcEngine.EmpInput;
import com.glassehr.payroll.PayCalcEngine.Item;
import com.glassehr.payroll.PayCalcEngine.Ledger;
import com.glassehr.payroll.PayCalcEngine.NontaxLimit;
import com.glassehr.payroll.PayCalcEngine.Premium;
import com.glassehr.payroll.PayCalcEngine.Proration;
import com.glassehr.payroll.PayCalcEngine.Rates;
import com.glassehr.payroll.PayCalcStore.ItemRow;
import com.glassehr.payroll.PayCalcStore.ResultRow;
import com.glassehr.payroll.PayCalcStore.WarningRow;
import com.glassehr.payroll.PayEmpInfoStore.FixedItem;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import com.glassehr.payroll.PayEmpInfoStore.InsuranceProfile;
import com.glassehr.payroll.PayEmpInfoStore.TaxFamily;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PayRunStore.Target;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingMissingException;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.formula.Formula;
import com.glassehr.formula.FormulaException;
import com.glassehr.formula.FormulaResult;
import com.glassehr.formula.FormulaVariable;
import com.glassehr.formula.FormulaVariableProvider;
import com.glassehr.formula.FormulaVariables;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.LongFunction;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여 계산 1: 지급 항목(#417, docs/payroll-design.md 4.1의 1~5·4.3·4.5)과 계산 3: 근로소득세·지방소득세(#419, 4.1의 7·8).
 * 차수 대상자마다 {@link PayCalcEngine}·{@link IncomeTaxCalculator} 로 계산하고 결과(항목별 금액·계산 근거·과세/비과세·
 * 세액·경고)를 pay_result* 에 저장한다. 법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>입력은 급여 원장(payroll_input)·사원 급여 정보(pay_emp_*)·차수 대상자(입·퇴사일)·휴직 발령 기간만 읽는다. 근태 모듈을
 *       부르지 않으므로 근태를 구독하지 않은 고객사도 엑셀·수기 원장으로 계산한다.</li>
 *   <li>기준일은 귀속월 말일(항목 버전·legal_rate·법인 설정, 공통 1.3). 가산율은 legal_rate, 규모는 LegalScope OVERTIME_PREMIUM.</li>
 *   <li>다시 계산하면 이 차수의 이전 결과를 지우고 다시 넣는다. INPUT·CALCULATED 단계에서만 계산하고 확정(CONFIRMED) 뒤에는 거부.</li>
 *   <li>정기 차수만 계산한다. 상여·기타 차수의 지급 항목은 같은 달 원장을 정기와 나눠 써야 해 후속 이슈로 둔다.</li>
 * </ul>
 */
@Service
public class PayCalcService {

    /** 연봉 → 월 금액 나눗수: 1년 = 12개월(달력 단위, 법정 수치 아님). 설계 D3 ① 추천안(연봉 ÷ 12, 원 미만 절사). */
    private static final BigDecimal MONTHS_PER_YEAR = BigDecimal.valueOf(12);
    private static final WorkPeriodKind PAY = WorkPeriodKind.PAYROLL_MONTH;
    private static final List<String> CALCULABLE = List.of("INPUT", "CALCULATED");

    private final PayRunStore runs;
    private final PayCalcStore store;
    private final PayItemStore items;
    private final PayItemService itemService;
    private final PayEmpInfoStore empInfo;
    private final PayrollInputStore inputs;
    private final AppointmentService appointments;
    private final LegalRateService legalRates;
    private final LegalScope scope;
    private final EnterSettingService settings;
    private final WorkPeriodGuard guard;
    private final IncomeTaxStore incomeTaxes;
    private final AverageWageService averageWages;
    private final AccidentRateStore accidentStore;
    private final InsuranceNoticeStore noticeStore;
    private final BonusRuleStore bonusRules;
    private RateOverrideStore rateOverrides;
    private final PayItemRules itemRules;

    public PayCalcService(PayRunStore runs, PayCalcStore store, PayItemStore items, PayItemService itemService,
            PayEmpInfoStore empInfo, PayrollInputStore inputs, AppointmentService appointments,
            LegalRateService legalRates, LegalScope scope, EnterSettingService settings, WorkPeriodGuard guard,
            IncomeTaxStore incomeTaxes, AverageWageService averageWages, AccidentRateStore accidentStore,
            InsuranceNoticeStore noticeStore, BonusRuleStore bonusRules, PayItemRules itemRules) {
        this.itemRules = itemRules;
        this.bonusRules = bonusRules;
        this.accidentStore = accidentStore;
        this.noticeStore = noticeStore;
        this.incomeTaxes = incomeTaxes;
        this.averageWages = averageWages;
        this.runs = runs;
        this.store = store;
        this.items = items;
        this.itemService = itemService;
        this.empInfo = empInfo;
        this.inputs = inputs;
        this.appointments = appointments;
        this.legalRates = legalRates;
        this.scope = scope;
        this.settings = settings;
        this.guard = guard;
    }

    public record LineView(String itemCode, String itemName, long amount, Long quantity, long taxable, long nontax,
            String nontaxKind, String basis) {
    }

    /** note = 경고가 아닌 확인 사항(INPUT_EMPTY 등, 경고 수에 넣지 않음 — 2026-12-27). */
    public record WarningView(String itemCode, String code, String message, boolean note, String itemName) {
    }

    /** incomeTax·localTax 가 null 이면 계산하지 못함(warnings 에 사유). */
    public record EmpResult(long empId, long gross, long taxable, long nontax, Long incomeTax, Long localTax,
            String taxBasis, List<LineView> lines, List<WarningView> warnings, List<InsuranceView> insurances,
            List<DeductView> deductions, long carryBalance) {
    }

    /** 차수 사원별 항목 금액 조정(V169). 테스트·구버전 구성에서는 없을 수 있다. */
    private PayRunAdjustStore adjusts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAdjusts(PayRunAdjustStore adjusts) {
        this.adjusts = adjusts;
    }

    /** 급여표(#513): '급여표 따름' 임금 이력의 그 달 유효 버전 금액. 테스트·구버전 구성에서는 없을 수 있다. */
    private PaySalaryTableStore salaryTables;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSalaryTables(PaySalaryTableStore salaryTables) {
        this.salaryTables = salaryTables;
    }

    /** 휴직 종류별 지급률(#571). 테스트·구버전 구성에서는 없을 수 있다. */
    private PayLeaveRateStore leaveRateStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setLeaveRateStore(PayLeaveRateStore leaveRateStore) {
        this.leaveRateStore = leaveRateStore;
    }

    /**
     * 임금 이력 우선순위(#513). '급여표 따름'이 아니면 개인 임금 이력 금액 그대로(기본). 따름이면 그 날 유효한 급여표 버전의
     * 직급·호봉 금액으로 바꾸고, 버전·칸이 없으면 비워서(임금 없음) 경고를 남긴다.
     */
    static Optional<Wage> applySalaryTable(Optional<Wage> w, LocalDate day,
            java.util.function.BiFunction<Wage, LocalDate, Optional<Long>> tableAmount,
            List<PayCalcEngine.Warning> warnings) {
        if (w.isEmpty() || !w.get().followTable()) {
            return w;
        }
        Optional<Long> amt = tableAmount.apply(w.get(), day);
        if (amt.isEmpty()) {
            warnings.add(new PayCalcEngine.Warning(null, "SALARY_TABLE_MISSING", day + "에 유효한 급여표에 "
                    + w.get().jobGradeCode() + " " + w.get().step() + "호봉 금액이 없어 임금을 넣지 못했어요"));
            return Optional.empty();
        }
        return Optional.of(w.get().withAmount(amt.get()));
    }

    /** 보험 공제 조정을 정산 금액(원장 *_SETTLE)으로 넣을 때 쓴다. 테스트·구버전 구성에서는 없을 수 있다. */
    private PayrollInputWriter inputWriter;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInputWriter(PayrollInputWriter inputWriter) {
        this.inputWriter = inputWriter;
    }

    /** 보험 코드 → 이름(결과 화면 보험 줄 조정). */
    private static final Map<String, String> INSURANCE_NAMES = java.util.Arrays.stream(SocialInsuranceCalculator.Kind.values())
            .collect(Collectors.toMap(SocialInsuranceCalculator.Kind::name, SocialInsuranceCalculator.Kind::label));

    /** 조정할 수 있는 법정 공제(급여항목이 아님): 소득세·지방소득세. */
    static final String INCOME_TAX = "INCOME_TAX";
    static final String LOCAL_TAX = "LOCAL_TAX";
    private static final Map<String, String> TAX_NAMES = Map.of(INCOME_TAX, "소득세", LOCAL_TAX, "지방소득세");
    private static final int ADJUST_REASON_MAX = 200;

    public record AdjustRequest(long empId, String itemCode, Long amount, String reason) {
    }

    public record AdjustView(long empId, String itemCode, String itemName, long amount, String reason, String createdBy,
            LocalDateTime createdAt) {
    }

    /** 차수의 금액 조정 목록. */
    public List<AdjustView> adjustments(AuthUser user, long runId) {
        String enterCd = user.enterCd();
        runs.find(enterCd, runId).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        if (adjusts == null) {
            return List.of();
        }
        Map<String, String> names = itemNames(enterCd);
        return adjusts.list(enterCd, runId).stream().map(a -> new AdjustView(a.empId(), a.itemCode(),
                names.getOrDefault(a.itemCode(), a.itemCode()), a.amount(), a.reason(), a.createdBy(), a.createdAt())).toList();
    }

    /**
     * 사원 한 명의 항목 금액을 담당자가 정한 금액으로 고정한다(2026-12-30). 다시 계산해도 계산값 대신 이 금액을 쓰고,
     * 이 금액을 참조하는 식·과세 합계·소득세는 이 금액 기준으로 다시 계산된다. 확정 전 정기 내부 계산 차수만.
     * 저장만 하고 계산은 하지 않는다(화면이 저장 뒤 다시 계산한다).
     */
    @Transactional
    public AdjustView saveAdjustment(AuthUser user, long runId, AdjustRequest req) {
        String enterCd = user.enterCd();
        Run run = adjustableRun(enterCd, runId);
        if (req == null || req.itemCode() == null) {
            throw PayrollInputException.badRequest("조정할 항목을 골라 주세요");
        }
        Target target = runs.targets(enterCd, run.runId()).stream().filter(t -> t.empId() == req.empId())
                .findFirst().orElseThrow(() -> PayrollInputException.badRequest("이 차수 대상자가 아니에요"));
        String code = req.itemCode().strip();
        if (INSURANCE_NAMES.containsKey(code)) {
            return adjustInsurance(user, run, target, req, code);
        }
        Map<String, String> names = itemNames(enterCd);
        if (!names.containsKey(code)) {
            throw PayrollInputException.badRequest("없는 급여항목이에요: " + code);
        }
        if (req.amount() == null || req.amount() < 0 || req.amount() > PayEmpInfoService.AMOUNT_MAX) {
            throw PayrollInputException.badRequest("금액은 0 이상 원 단위 정수로 넣어 주세요");
        }
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty() || reason.length() > ADJUST_REASON_MAX) {
            throw PayrollInputException.badRequest("조정 사유를 " + ADJUST_REASON_MAX + "자 이내로 넣어 주세요");
        }
        if (adjusts == null) {
            throw PayrollInputException.conflict("금액 조정을 쓸 수 없는 구성이에요");
        }
        var retro = retroStore == null ? null : retroStore.forRun(enterCd, runId).get(req.empId());
        if (retro != null && retroStore.setting(enterCd)
                .map(setting -> retroItems(setting, retro.taxable(), retro.nontax()).contains(code)).orElse(false)) {
            throw PayrollInputException.conflict("소급분이 반영된 지급 항목은 조정할 수 없어요: " + code);
        }
        adjusts.upsert(enterCd, runId, req.empId(), code, req.amount(), reason, user.loginId());
        invalidateResults(enterCd, run, user.loginId());
        return new AdjustView(req.empId(), code, names.get(code), req.amount(), reason, user.loginId(), LocalDateTime.now());
    }

    /**
     * 4대보험 근로자 공제 조정(2026-12-30): 보험료 자체는 덮어쓰지 않고, 원하는 공제액과 지금 결과의 차액만큼 그 보험 정산 금액
     * (원장 *_SETTLE, 수기)을 넣는다 — 휴직 분납·정산 기록과 공제액이 어긋나지 않게. 같은 달 수기 정산이 이미 있으면 그 값에 차액을 더해
     * 바꾼다(원장은 사원·항목·월당 수기 한 행). 원장을 쓰면 급여 월이 입력 단계로 돌아가므로 화면이 '계산하기'로 다시 계산한다.
     * 되돌리려면 급여 입력 원장에서 그 정산 행을 취소한다.
     */
    private AdjustView adjustInsurance(AuthUser user, Run run, Target target, AdjustRequest req, String code) {
        String enterCd = user.enterCd();
        if (inputWriter == null) {
            throw PayrollInputException.conflict("보험 공제 조정을 쓸 수 없는 구성이에요");
        }
        if (req.amount() == null || req.amount() < 0 || req.amount() > PayEmpInfoService.AMOUNT_MAX) {
            throw PayrollInputException.badRequest("금액은 0 이상 원 단위 정수로 넣어 주세요");
        }
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty() || reason.length() > ADJUST_REASON_MAX) {
            throw PayrollInputException.badRequest("조정 사유를 " + ADJUST_REASON_MAX + "자 이내로 넣어 주세요");
        }
        PayCalcStore.InsuranceRow current = store.insurances(enterCd, run.runId()).stream()
                .filter(i -> i.empId() == req.empId() && code.equals(i.insurance())).findFirst()
                .orElseThrow(() -> PayrollInputException.conflict(INSURANCE_NAMES.get(code)
                        + " 계산 결과가 없어 조정할 수 없어요(자격 이력을 확인한 뒤 다시 계산해 주세요)"));
        if (req.amount() == current.employeeAmount()) {
            throw PayrollInputException.badRequest("지금 공제액과 같아요");
        }
        // LeaveSettlement는 휴직 정산 이동이 없어도 양수 원장 정산액에서 고지 포함분을 차감한다.
        if (current.basisText() != null && current.basisText().startsWith("공단 고지 금액 우선")) {
            throw PayrollInputException.conflict(INSURANCE_NAMES.get(code)
                    + "는 공단 고지 금액을 우선 적용해 결과에서 조정할 수 없어요. 급여 입력 원장에서 정산 금액을 고쳐 주세요");
        }
        YearMonth month = run.payMonth();
        if (!canApplySettlement(enterCd, run, target, current)) {
            throw PayrollInputException.conflict(INSURANCE_NAMES.get(code)
                    + " 원장 정산을 반영할 수 없어요. 자격 이력과 보험료 계산 결과를 확인해 주세요");
        }
        String ref = PayrollInputStore.month(month);
        PayrollInputItem item = PayrollInputItem.valueOf(code + "_SETTLE");
        long manual = inputs.list(enterCd, month, req.empId(), false).stream()
                .filter(r -> item.name().equals(r.itemCode()) && PayrollInputSource.MANUAL.name().equals(r.sourceType())
                        && ref.equals(r.sourceRef()) && r.amount() != null)
                .mapToLong(PayrollInputStore.Row::amount).sum();
        List<long[]> moves = store.leaveEmployeeMovements(enterCd, run.runId(), req.empId(), code);
        // 복직 분납 자동 정산분(extra)은 양수 원장 정산액을 먼저 기반영분으로 소비하므로, 차액을 그대로 더하지 않고
        // 분납 대사 후 최종 공제액이 요청액이 되는 원장 정산 합계를 구한다.
        long autoNow = moves.stream().mapToLong(m -> m[0] - m[1] - m[2]).sum();
        // 분납 대사 뒤에 더한 별도 정산은 현재 원장액과 대사 목표 양쪽에서 제외한다.
        long leaveAndLedger = current.settleAmount() - store.employeeAdjustmentPosted(enterCd, run.runId(), req.empId(), code);
        long settleNow = leaveAndLedger - autoNow;
        long settleNew = settleForTarget(req.amount() - current.employeeAmount() + leaveAndLedger, moves);
        inputWriter.put(enterCd, req.empId(), month, item, manual + settleNew - settleNow, PayrollInputSource.MANUAL, ref,
                "급여 차수 결과에서 " + INSURANCE_NAMES.get(code) + " 공제를 " + req.amount() + "원으로 조정: " + reason,
                user.loginId());
        invalidateResults(enterCd, run, user.loginId());
        return new AdjustView(req.empId(), code, INSURANCE_NAMES.get(code), req.amount(), reason, user.loginId(),
                LocalDateTime.now());
    }

    private Map<Long, List<LeaveSettlement.Leave>> activeInsuranceLeaves(String enterCd, YearMonth month,
            Map<Long, List<LeaveSettlement.Prior>> balances) {
        return store.insuranceLeaves(enterCd, month).stream()
                .filter(l -> l.end() == null || !l.end().isBefore(month.atDay(1))
                        || balances.getOrDefault(l.empId(), List.of()).stream().anyMatch(b -> b.id() == l.id()))
                .collect(Collectors.groupingBy(LeaveSettlement.Leave::empId));
    }

    static List<InsuranceStatus> coveragePeriods(String code, YearMonth month, List<Insurance> calculationRows,
            List<Insurance> healthRows) {
        List<Insurance> own = calculationRows.stream().filter(i -> code.equals(i.insurance())).toList();
        if ("LONG_TERM_CARE".equals(code)
                && own.stream().noneMatch(i -> !i.eventDate().isAfter(month.atEndOfMonth()))) {
            // 노인장기요양보험법 제7조제3항: 장기요양보험 가입자는 건강보험 가입자다 — 귀속월 말까지 따로 신고 행이 없으면 건강보험 자격을 쓴다.
            own = healthRows;
        }
        return insurancePeriods(own, month);
    }

    record InsuranceBase(long amount, String note) {}

    // 같은 달 재취득 시 첫 부과 대상 기간을 선택한다. 모두 미부과이면 마지막 기간의 사유를 남긴다.
    static SocialInsuranceCalculator.Premium monthlyPremium(SocialInsuranceCalculator.Kind kind, YearMonth month,
            List<InsuranceStatus> periods, InsuranceProfile profile, Function<String, Optional<BigDecimal>> rates,
            String stabilityKey, Function<InsuranceStatus, InsuranceBase> baseFor) {
        for (InsuranceStatus s : periods) {
            InsuranceBase base = baseFor.apply(s);
            if (base == null) continue;
            var person = new SocialInsuranceCalculator.Person(base.amount(), s.acquire(), s.loss(),
                    profile == null ? null : profile.birthDate(), null,
                    profile == null ? null : profile.weeklyContractMinutes());
            var p = SocialInsuranceCalculator.calculate(kind, month, person, rates, stabilityKey);
            if (p.baseApplied() > 0 || s == periods.get(periods.size() - 1)) {
                return base.note().isEmpty() ? p : new SocialInsuranceCalculator.Premium(p.kind(), p.baseApplied(),
                        p.employee(), p.employer(), p.exempt(), p.basis() + base.note());
            }
        }
        return null;
    }

    private boolean canApplySettlement(String enterCd, Run run, Target target, PayCalcStore.InsuranceRow current) {
        String code = current.insurance();
        YearMonth month = run.payMonth();
        // 고지 방식은 휴직 처리가 없는 경우 자격 이력 없이도 원장 정산을 더한다(noticeRows).
        if (Long.valueOf(1).equals(setting(enterCd, EnterSettingKey.PAY_INSURANCE_NOTICE_MODE, month.atEndOfMonth()))) {
            var balances = store.balances(enterCd, month).stream().collect(Collectors.groupingBy(LeaveSettlement.Prior::empId));
            if (!activeInsuranceLeaves(enterCd, month, balances).containsKey(target.empId())
                    && appointments.leavePeriods(enterCd, month.atDay(1), month.atEndOfMonth()).stream()
                            .noneMatch(l -> l.empId() == target.empId())) {
                return true;
            }
        }
        var rows = empInfo.insurances(enterCd, target.empId());
        if ("EMPLOYMENT".equals(code) && rows.stream().noneMatch(i -> code.equals(i.insurance()))) {
            long taxable = store.results(enterCd, run.runId()).stream().filter(r -> r.empId() == target.empId())
                    .mapToLong(PayCalcStore.ResultRow::taxable).findFirst().orElse(0);
            var retro = retroStore == null ? null : retroStore.forRun(enterCd, run.runId()).get(target.empId());
            rows = withDefaultEmployment(target, rows, retro == null ? taxable : taxable - retro.taxable());
        }
        var healthRows = rows.stream().filter(i -> "HEALTH".equals(i.insurance())).toList();
        var periods = coveragePeriods(code, month, rows, healthRows);
        if (periods.isEmpty()) return false;
        // 기준 금액·요율 누락으로 계산을 건너뛰어 별도 정산만 남은 경우도 막는다.
        // 단, 이전 달에 이미 상실했다면 원장 정산이 생길 때만 계산 행을 만든다.
        var latest = periods.get(periods.size() - 1);
        return !InsuranceAdjustment.SETTLEMENT_ONLY.equals(current.basisText())
                || (latest.loss() != null && latest.loss().isBefore(month.atDay(1)));
    }

    @Transactional
    public void deleteAdjustment(AuthUser user, long runId, long empId, String itemCode) {
        String enterCd = user.enterCd();
        Run run = adjustableRun(enterCd, runId);
        if (adjusts == null || adjusts.delete(enterCd, runId, empId, itemCode) == 0) {
            throw PayrollInputException.notFound("조정 기록을 찾을 수 없어요");
        }
        invalidateResults(enterCd, run, user.loginId());
    }

    /**
     * 조정이 바뀌면 같은 트랜잭션에서 이 차수 계산 결과를 지우고(휴직 정산 이동은 FK CASCADE), CALCULATED 면 급여 월·정기 차수를
     * INPUT 으로 되돌린다(설계 5.1 계산 무효화). 결과가 없으면 진행 검사(hasResults)가 다시 계산하기 전 확정을 막는다.
     * 마지막 계산 버전은 pay_run.calc_version 에 남아(nextVersion) 다음 계산이 버전을 1로 되돌리지 않는다.
     */
    private void invalidateResults(String enterCd, Run run, String actor) {
        if ("CALCULATED".equals(run.stage())) {
            if (inputWriter == null) {
                throw PayrollInputException.conflict("계산 결과를 무효화할 수 없는 구성이에요");
            }
            inputWriter.invalidate(enterCd, run.payMonth(), actor);
        }
        store.deleteRun(enterCd, run.runId());
    }

    /**
     * 휴직 정산 이동(적용액, 고지 포함분, 원장 포함분)이 있을 때 정산 금액(원장 정산 + 자동 분납)이 target 이 되는 원장 정산 합계.
     * LeaveSettlement.calculate 와 같은 소비 규칙: 양수 원장 정산액이 각 이동의 (적용 − 고지 포함) 까지 기반영분으로 먼저 쓰이고
     * 나머지만 자동 가산된다. 정산 금액은 원장 정산액에 대해 기울기 0 또는 1로 늘므로 [target − 자동 합계, target] 안에서 찾는다.
     */
    static long settleForTarget(long target, List<long[]> moves) {
        long auto = moves.stream().mapToLong(m -> m[0] - m[1]).sum();
        long lo = target - auto, hi = target;
        while (lo < hi) {
            long mid = Math.floorDiv(lo + hi, 2);
            if (settleWithAuto(mid, moves) >= target) hi = mid;
            else lo = mid + 1;
        }
        return lo;
    }

    private static long settleWithAuto(long ledgerSettle, List<long[]> moves) {
        long input = Math.max(0, ledgerSettle), extra = 0;
        for (long[] m : moves) {
            long applied = m[0], inNotice = m[1];
            long inInput = Math.min(applied - inNotice, Math.max(0, input - inNotice));
            input = Math.max(0, input - applied);
            extra += applied - inNotice - inInput;
        }
        return ledgerSettle + extra;
    }

    private Run adjustableRun(String enterCd, long runId) {
        if (adjusts == null && inputWriter == null) {
            throw PayrollInputException.conflict("금액 조정을 쓸 수 없는 구성이에요");
        }
        Run run = lock(enterCd, runId);
        if (!PayRunService.REGULAR.equals(run.runKind()) || !"INTERNAL".equals(run.calcMode())
                || !CALCULABLE.contains(run.stage())) {
            throw PayrollInputException.conflict("확정 전 정기 내부 계산 차수에서만 금액을 조정할 수 있어요");
        }
        return run;
    }

    /** 조정할 수 있는 코드 → 이름: 지급·공제 급여항목(최근 버전 이름)과 소득세·지방소득세. */
    private Map<String, String> itemNames(String enterCd) {
        Map<String, String> names = new LinkedHashMap<>();
        for (PayItemStore.Row r : items.list(enterCd)) {
            if (PayItemService.PAY.equals(r.itemKind()) || PayItemService.DEDUCT.equals(r.itemKind())) {
                names.put(r.itemCode(), r.itemName());
            }
        }
        names.putAll(TAX_NAMES);
        return names;
    }

    /** 급여항목 결정(조건·사원 예외)에 차수 조정을 덮어쓴다. 조정이 가장 우선. */
    static Map<String, PayItemRules.Decision> withAdjustments(Map<String, PayItemRules.Decision> decisions,
            Map<String, PayRunAdjustStore.Row> adj) {
        if (adj.isEmpty()) {
            return decisions;
        }
        Map<String, PayItemRules.Decision> out = new HashMap<>(decisions);
        adj.forEach((code, a) -> {
            if (!TAX_NAMES.containsKey(code)) {
                out.put(code, new PayItemRules.Decision(a.amount(), "담당자 조정: " + a.reason()));
            }
        });
        return out;
    }

    /** 소득세·지방소득세 조정. 하나만 조정하면 나머지는 계산값(계산 못 했으면 0)으로 두고 확인하라고 남긴다. */
    static IncomeTaxCalculator.Tax adjustTax(IncomeTaxCalculator.Tax tax, Map<String, PayRunAdjustStore.Row> adj,
            List<PayCalcEngine.Warning> warnings) {
        PayRunAdjustStore.Row inc = adj.get(INCOME_TAX);
        PayRunAdjustStore.Row loc = adj.get(LOCAL_TAX);
        if (inc == null && loc == null) {
            return tax;
        }
        if (inc == null || loc == null) {
            warnings.add(new PayCalcEngine.Warning(inc == null ? INCOME_TAX : LOCAL_TAX, "ADJUST_PARTIAL",
                    (inc == null ? "지방소득세만" : "소득세만") + " 조정했어요. " + (inc == null ? "소득세" : "지방소득세")
                            + "는 계산값 그대로니 함께 확인해 주세요"));
        }
        long income = inc != null ? inc.amount() : tax == null ? 0 : tax.incomeTax();
        long local = loc != null ? loc.amount() : tax == null ? 0 : tax.localTax();
        String basis = "담당자 조정: " + (inc != null ? inc.reason() : loc.reason())
                + (tax == null ? "" : " (계산값 소득세 " + tax.incomeTax() + "원·지방소득세 " + tax.localTax() + "원)");
        return new IncomeTaxCalculator.Tax(income, local, basis);
    }

    /** 반영된 조정은 확인 사항으로, 이 사원 계산에 없는 항목의 조정은 경고로 남긴다. */
    static void adjustNotes(Map<String, PayRunAdjustStore.Row> adj, Set<String> applied, Map<String, String> names,
            List<PayCalcEngine.Warning> warnings) {
        adj.forEach((code, a) -> {
            String name = names.getOrDefault(code, code);
            if (applied.contains(code)) {
                warnings.add(new PayCalcEngine.Warning(code, "ITEM_ADJUSTED",
                        "담당자가 " + name + "을(를) " + a.amount() + "원으로 조정했어요 · " + a.reason() + " (" + a.createdBy() + ")"));
            } else {
                warnings.add(new PayCalcEngine.Warning(code, "ADJUST_UNUSED",
                        name + " 조정(" + a.amount() + "원)은 이 사원 계산에 그 항목이 없어 반영하지 못했어요"));
            }
        });
    }

    /** 회사 임시 기준값(V152): 법령 데이터가 없을 때만 쓴다. 테스트·구버전 구성에서는 없을 수 있다. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRateOverrides(RateOverrideStore rateOverrides) {
        this.rateOverrides = rateOverrides;
    }

    /** 임금 인상 소급 내역(#511). 테스트·구버전 구성에서는 없을 수 있다. */
    private PayRetroStore retroStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRetroStore(PayRetroStore retroStore) {
        this.retroStore = retroStore;
    }

    /** 공제 항목 결과(V151, 2026-12-28). 실지급액에서 빼는 금액(원). */
    public record DeductView(String itemCode, String itemName, long amount, String basis) {
    }

    /** 4대보험 결과(#418). employeeAmount = premium(근로자 보험료) + settleAmount(원장 정산 금액). */
    public record InsuranceView(String insurance, long baseApplied, long premium, long settleAmount,
            long employeeAmount, long employerAmount, boolean exempt, String basis) {
    }

    /** 고용안정·직업능력개발 사업주 요율 키(법인 설정 PAY_EI_STABILITY_TIER 1~4, seed/legal_rate_social_insurance.sql). */
    private static final List<String> STABILITY_KEYS = List.of("EMPLOYMENT_STABILITY_EMPLOYER_RATE_LT150",
            "EMPLOYMENT_STABILITY_EMPLOYER_RATE_PRIORITY_GE150", "EMPLOYMENT_STABILITY_EMPLOYER_RATE_150_999",
            "EMPLOYMENT_STABILITY_EMPLOYER_RATE_GE1000_PUBLIC");

    public record ResultView(long runId, String stage, Long calcVersion, LocalDateTime calculatedAt,
            String calculatedBy, int empCount, int warningCount, List<EmpResult> results, int noteCount) {
    }

    /** 차수 대상자 전원을 계산해 결과를 바꾼다. */
    @Transactional
    public ResultView calculate(AuthUser user, long runId) {
        return calculate(user, runId, Map.of());
    }

    public record ManualWage(LocalDate from, LocalDate to, Long amount) {}

    /** 사원별 산정 기간 전체 임금(연차수당 제외)과 과거 지급 차수별 퇴직 발생 여부. */
    public record AverageInput(List<ManualWage> manualWages, Map<Long, Boolean> fromSeparation) {}

    @Transactional
    public ResultView calculate(AuthUser user, long runId, Map<Long, AverageInput> inputsByEmp) {
        String enterCd = user.enterCd();
        Run run = lock(enterCd, runId);
        if (PayRunService.EXTERNAL.equals(run.calcMode())) {
            throw PayrollInputException.conflict("외부 결과 확정 차수는 우리 계산으로 바꾼 뒤 계산해 주세요");
        }
        if (!PayRunService.REGULAR.equals(run.runKind())) {
            throw PayrollInputException.conflict("상여·기타 차수의 지급 항목 계산은 아직 지원하지 않아요");
        }
        if (!CALCULABLE.contains(run.stage())) {
            throw PayrollInputException.conflict("차수가 " + run.stage()
                    + " 단계라 다시 계산할 수 없어요. 확정을 되돌린 뒤 계산해 주세요");
        }
        compute(user, run, inputsByEmp, null, Map.of());
        return view(enterCd, runs.find(enterCd, runId).orElseThrow());
    }

    /** 소급 재산정(#511) 한 사원·한 귀속월의 다시 계산한 지급 항목과 세액. tax 가 null 이면 세액을 계산하지 못함. */
    record Sim(PayCalcEngine.Result result, IncomeTaxCalculator.Tax tax, Map<String, String> kinds, boolean flatApplied) {
        Sim(PayCalcEngine.Result result, IncomeTaxCalculator.Tax tax) {
            this(result, tax, Map.of(), false);
        }
    }

    /**
     * 임금 인상 소급 재산정(#511, 설계 10.1): 확정된 우리 계산 정기 차수를 **저장하지 않고** 다시 계산한다.
     * 그 달 당시의 항목 버전·법령 데이터·사원 정보·원장을 그대로 쓰고, wages 에 있는 사원의 임금만 새 임금으로 바꾼다.
     * 결과·공제 이월·진행률은 쓰지 않는다. 대상자 명단에 없는 사원은 결과에 없다.
     */
    @Transactional(readOnly = true)
    Map<Long, Sim> simulate(AuthUser user, Run run, Map<Long, Wage> wages,
            Map<Long, Map<String, Long>> annualAdjustments) {
        return compute(user, run, Map.of(), wages, annualAdjustments);
    }

    LongFunction<Map<String, PayItemRules.Decision>> itemDecisions(String enterCd, LocalDate day,
            List<PayItemStore.Row> allVersions) {
        var rules = itemRules.prepare(enterCd, day, allVersions);
        boolean includeFirst = Long.valueOf(1).equals(setting(enterCd, EnterSettingKey.PAY_ITEM_INCLUDE_FIRST, day));
        boolean conditionFirst = Long.valueOf(1).equals(setting(enterCd, EnterSettingKey.PAY_ITEM_CONDITION_FIRST, day));
        return empId -> PayItemRules.decide(rules, empId, includeFirst, conditionFirst);
    }

    private static List<String> retroItems(PayRetroStore.Setting setting, long taxable, long nontax) {
        List<String> codes = new ArrayList<>();
        if (taxable > 0) codes.add(setting.taxableItem());
        if (nontax > 0) codes.add(setting.nontaxItem());
        return codes;
    }

    static List<String> retroBlockers(long empId, LocalDate day, List<PayItemStore.Row> versions,
            Map<String, PayItemRules.Decision> decisions, PayRetroStore.Setting setting, long taxable, long nontax) {
        List<String> blockers = new ArrayList<>();
        for (String code : retroItems(setting, taxable, nontax)) {
            String label = YearMonth.from(day) + " 사원 " + empId + " 소급분 " + code + ": ";
            if (versions.stream().noneMatch(r -> r.itemCode().equals(code) && r.covers(day) && r.use()
                    && PayItemService.PAY.equals(r.itemKind()) && r.usesLedgerAmount())) {
                blockers.add(label + "지급월에 사용 중인 원장 금액 지급 항목이 아니에요");
            } else if (decisions.containsKey(code)) {
                blockers.add(label + decisions.get(code).basis() + " 때문에 원장 금액을 지급할 수 없어요");
            }
        }
        return blockers;
    }

    /** retroWages 가 null 이면 차수 계산(저장), 아니면 소급 재산정용 모의 계산(저장 안 함, 그 사원만). */
    private Map<Long, Sim> compute(AuthUser user, Run run, Map<Long, AverageInput> inputsByEmp,
            Map<Long, Wage> retroWages, Map<Long, Map<String, Long>> annualAdjustments) {
        String enterCd = user.enterCd();
        long runId = run.runId();
        boolean dry = retroWages != null;
        Map<Long, Sim> sims = new HashMap<>();
        List<Target> targets = runs.targets(enterCd, runId);
        if (dry) {
            targets = targets.stream().filter(t -> retroWages.containsKey(t.empId())).toList();
        } else {
            PayRunJobs.progress(0, targets.size());
        }
        if (!dry && (run.targetsLoadedAt() == null || targets.isEmpty())) {
            throw PayrollInputException.conflict("대상자 명단이 비어 있어 계산할 수 없어요. 명단을 다시 불러와 주세요");
        }
        if (!targets.stream().map(Target::empId).collect(Collectors.toSet()).containsAll(inputsByEmp.keySet())
                || inputsByEmp.values().stream().anyMatch(v -> v == null)) {
            throw PayrollInputException.badRequest("평균임금 입력 대상자를 확인해 주세요");
        }
        YearMonth month = run.payMonth();
        LocalDate day = month.atEndOfMonth();
        List<PayrollInputStore.Row> rows = inputs.list(enterCd, month, null, false);
        // 사용 중지 항목은 신청서 취소 정산이 있는 사원의 해당 정산 행만 계산한다.
        var settlements = rows.stream().filter(PayrollInputStore::isRequestSettlement)
                .map(PayrollInputStore.Row::itemCode).collect(Collectors.toSet());
        List<PayItemStore.Row> allVersions = items.list(enterCd);
        // 공제 항목(2026-12-28): 귀속월 말일에 쓰는 사용 중인 공제(DEDUCT) 항목 — 원장 금액 + 사원 고정 공제
        List<PayItemStore.Row> deductItems = allVersions.stream()
                .filter(r -> PayItemService.DEDUCT.equals(r.itemKind()) && r.covers(day) && r.use()).toList();
        List<PayItemStore.Row> versions = allVersions.stream()
                .filter(r -> PayItemService.PAY.equals(r.itemKind()) && r.covers(day))
                .filter(r -> r.use() || (r.usesLedgerAmount() && settlements.contains(r.itemCode()))).toList();
        var disabled = versions.stream().filter(r -> !r.use()).map(PayItemStore.Row::itemCode)
                .collect(Collectors.toSet());
        List<Item> calcItems = new ArrayList<>();
        boolean needRates = versions.stream().anyMatch(r -> r.premiumKind() != null);
        Optional<Rates> rates = needRates ? rates(enterCd, day) : Optional.empty();
        for (PayItemStore.Row r : versions) {
            // 가산율·상시근로자 수가 없어도 가산수당 항목은 의존 그래프에 남긴다. 빼면 이 항목을 ITEM_ 으로 참조하는 식까지
            // 미등록 참조가 되어 순서 계산 전체가 실패한다. 엔진이 이 항목과 그 의존 항목만 보류한다(이슈 #417 리뷰).
            calcItems.add(item(r));
        }
        Map<String, NontaxLimit> baseLimits = new HashMap<>();
        Map<String, String> limitPeriods = new HashMap<>();
        for (PayItemStore.Row r : versions) {
            if (r.nontaxKind() != null && !limitPeriods.containsKey(r.nontaxKind())) {
                limitPeriods.put(r.nontaxKind(), "");
                try {
                    PayItemService.NontaxLimit l = itemService.nontaxLimit(r.nontaxKind(), day);
                    baseLimits.put(r.nontaxKind(), new NontaxLimit(l.limitWon(), false, 0));
                    limitPeriods.put(r.nontaxKind(), l.limitPeriod() == null ? "" : l.limitPeriod());
                } catch (LegalRateException | IllegalStateException e) {
                    baseLimits.put(r.nontaxKind(), new NontaxLimit(null, true, 0));
                }
            }
        }
        // 상여 지급 규칙(V150): 그 달 원장 입력이 없는 원장 금액 항목에 월 임금 × 지급률
        Map<String, PayCalcEngine.Bonus> bonuses = bonusRules.effective(enterCd, month);
        Long stdMinutes = setting(enterCd, EnterSettingKey.PAY_MONTHLY_STD_MINUTES, day);
        Long method = setting(enterCd, EnterSettingKey.PAY_PRORATION_METHOD, day);
        Long dailyStdMinutes = setting(enterCd, EnterSettingKey.PAY_DAILY_STD_MINUTES, day);
        Long dailyWageSetting = setting(enterCd, EnterSettingKey.PAY_ANNUAL_LEAVE_DAILY_WAGE, day);
        DailyWage dailyWage = dailyWageSetting == null ? null
                : dailyWageSetting == 2L ? DailyWage.AVERAGE : DailyWage.ORDINARY;
        Map<Long, List<FixedItem>> fixed = empInfo.fixedItems(enterCd, null).stream()
                .collect(Collectors.groupingBy(FixedItem::empId));
        Map<Long, Map<String, List<Ledger>>> ledger = new HashMap<>();
        for (PayrollInputStore.Row r : rows) {
            if (disabled.contains(r.itemCode()) && !PayrollInputStore.isRequestSettlement(r)) {
                continue;
            }
            ledger.computeIfAbsent(r.empId(), k -> new HashMap<>())
                    .computeIfAbsent(r.itemCode(), k -> new ArrayList<>())
                    .add(new Ledger(r.inputId(), r.amount(), r.quantity(), r.quantityDen(), PayrollInputStore.isCarryRequest(r),
                            PayrollInputSource.RETRO.name().equals(r.sourceType())));
        }
        Map<Long, List<LeavePeriodView>> leaves = appointments.leavePeriods(enterCd, month.atDay(1), day).stream()
                .collect(Collectors.groupingBy(LeavePeriodView::empId));
        List<String> parentalCodes = leaves.isEmpty() ? List.of() : store.parentalLeaveCodes(enterCd);
        List<PayLeaveRateStore.Rule> leaveRules = leaves.isEmpty() || leaveRateStore == null ? List.of()
                : leaveRateStore.rulesOverlapping(enterCd, month.atDay(1), day);
        // 소득세 기준일은 지급일: 간이세액표 개정 부칙(2024.2.29. 제14조·2026.2.27. 제15조)이 "시행 이후 원천징수하는 경우부터"
        // 적용하고 원천징수는 지급할 때 한다(소득세법 제134조제1항). docs/DECISIONS.md #419.
        LocalDate payDate = run.payDate();
        TaxContext taxCtx = taxContext(payDate);
        Map<Long, TaxFamily> families = new HashMap<>();
        for (TaxFamily f : empInfo.taxFamilies(enterCd, null)) {
            if (f.covers(payDate)) {
                families.putIfAbsent(f.empId(), f);
            }
        }
        // 외국인근로자 단일세율(#570): 정기 급여 신청은 퇴직월에는 퇴직일, 그 외에는 귀속월 말일 기준으로 선택한다.
        // 기준값은 소득이 속한 귀속월 말일로 읽는다
        // (법률 제22152호 부칙 제43조 등 — 시행 전 발생 소득은 종전 규정).
        Map<Long, LocalDate> retireDates = targets.stream()
                .filter(t -> t.retireDate() != null && month.equals(YearMonth.from(t.retireDate())))
                .collect(Collectors.toMap(Target::empId, Target::retireDate));
        Map<Long, PayEmpInfoStore.ForeignFlat> flats = new HashMap<>();
        for (PayEmpInfoStore.ForeignFlat f : empInfo.foreignFlats(enterCd, null)) {
            if (PayRunService.REGULAR.equals(f.payKind()) && f.covers(retireDates.getOrDefault(f.empId(), day))) {
                flats.putIfAbsent(f.empId(), f);
            }
        }
        FlatContext flatCtx = flats.isEmpty() ? null : flatContext(day);
        List<PayCalcStore.InsuranceRow> pastInsurances = dry && !flats.isEmpty() ? store.insurances(enterCd, runId) : List.of();

        Set<Long> pastMissingTier = dry && !flats.isEmpty() ? store.warnings(enterCd, runId).stream()
                .filter(w -> "STABILITY_TIER_MISSING".equals(w.warnCode())).map(WarningRow::empId).collect(Collectors.toSet())
                : Set.of();

        // 4대보험(#418): 기준일은 귀속월 말일. 그 달 legal_rate 가 없으면 그 보험만 경고로 남긴다(지난 값으로 대신하지 않음).
        Map<Long, List<Insurance>> insuranceRows = empInfo.insurances(enterCd, null).stream()
                .collect(Collectors.groupingBy(Insurance::empId));
        Map<Long, InsuranceProfile> profiles = empInfo.insuranceProfiles(enterCd).stream()
                .collect(Collectors.toMap(InsuranceProfile::empId, p -> p));
        Map<String, Optional<BigDecimal>> rateCache = new HashMap<>();
        Map<String, String> nameCache = new HashMap<>();
        Function<String, String> keyName = key -> nameCache.computeIfAbsent(key,
                k -> legalRates.itemName(k).orElseGet(() -> SocialInsuranceCalculator.label(k) + " — 법령 데이터 미등록"));
        // 법령 데이터가 없을 때만 회사 임시 기준값(V152). 쓴 항목은 사원별 확인 사항으로 남긴다.
        Map<String, Optional<BigDecimal>> overrideCache = new HashMap<>();
        Set<String> usedOverrides = new java.util.LinkedHashSet<>();
        Function<String, Optional<BigDecimal>> legalOnly = key -> rateCache.computeIfAbsent(key,
                k -> legalRates.findEffective(k, day).map(LegalRateRow::rateValue));
        Function<String, Optional<BigDecimal>> insRates = key -> {
            Optional<BigDecimal> legal = legalOnly.apply(key);
            if (legal.isPresent() || rateOverrides == null) {
                return legal;
            }
            Optional<BigDecimal> company = overrideCache.computeIfAbsent(key,
                    k -> rateOverrides.effective(enterCd, k, day));
            company.ifPresent(v -> usedOverrides.add(key));
            return company;
        };
        // 산재보험(2026-12-27): 사원의 사업장 요율(귀속월 말일 기준, 4대보험 관리에서 회사가 넣은 값)
        Map<String, AccidentRateStore.Row> accidentRates = accidentStore.effective(enterCd, day);
        Map<Long, String> empSites = accidentStore.employeeSites(enterCd);
        // 공제 방식(2026-12-27): 1 이면 보험료를 계산하지 않고 귀속월 공단 고지 금액을 공제한다(값이 없으면 계산)
        Long noticeModeValue = setting(enterCd, EnterSettingKey.PAY_INSURANCE_NOTICE_MODE, day);
        boolean noticeMode = noticeModeValue != null && noticeModeValue == 1L;
        Set<String> payBased = payBasedInsurances(enterCd, day);
        var adjustments = store.adjustments(enterCd, month).stream()
                .collect(Collectors.groupingBy(InsuranceAdjustment::empId));
        var debts = store.debts(enterCd, month).stream().collect(Collectors.groupingBy(DeductionCarry.Debt::empId));
        var carryRules = deductItems.stream().collect(Collectors.toMap(PayItemStore.Row::itemCode, i -> i, (a, b) -> a));
        var balances = store.balances(enterCd, month).stream().collect(Collectors.groupingBy(LeaveSettlement.Prior::empId));
        var active = activeInsuranceLeaves(enterCd, month, balances);
        for (var entry : balances.entrySet()) {
            var periods = active.getOrDefault(entry.getKey(), List.of());
            if (entry.getValue().stream().anyMatch(b -> periods.stream().noneMatch(l -> l.id() == b.id()
                    && "HEALTH".equals(l.insurance())))) {
                throw PayrollInputException.conflict("잔액이 남은 건강보험 휴직 처리가 변경됐어요. 기존 정산 차수를 확인해 주세요");
            }
        }
        Long installments = active.isEmpty() ? null : setting(enterCd, EnterSettingKey.PAY_LEAVE_INSTALLMENTS, day);
        Map<Long, Map<String, long[]>> notices = noticeMode || !active.isEmpty() || !leaves.isEmpty()
                ? noticeStore.byEmployee(enterCd, month) : Map.of();
        Long tier = setting(enterCd, EnterSettingKey.PAY_EI_STABILITY_TIER, day);
        // 1~4 밖(미설정 포함)이면 구간을 정하지 않는다 → 고용보험은 경고로 남는다.
        String stabilityKey = tier == null || tier < 1 || tier > STABILITY_KEYS.size() ? null
                : STABILITY_KEYS.get(tier.intValue() - 1);

        Map<Long, Map<String, PayRunAdjustStore.Row>> adjustByEmp = adjusts == null ? Map.of()
                : adjusts.list(enterCd, runId).stream().collect(Collectors.groupingBy(PayRunAdjustStore.Row::empId,
                        Collectors.toMap(PayRunAdjustStore.Row::itemCode, a -> a, (a, b) -> b)));
        Map<String, String> adjustNames = adjustByEmp.isEmpty() ? Map.of() : itemNames(enterCd);
        // 소급분(#511): 이 차수에 반영한 소급 내역. 소급분은 원래 귀속월의 근로소득이라(소득세 집행기준 134-0-2, 소득세법
        // 시행령 제49조) 이 달 간이세액 과세 기준에서 빼고, 귀속월별로 다시 계산한 세액 차액을 더해 원천징수한다.
        // 과거 4대보험료는 다시 산정하지 않으므로(설계 10.3) 이 달 보험료 기준에서도 뺀다.
        Map<Long, PayRetroStore.RunRetro> retro = retroStore == null ? Map.of() : retroStore.forRun(enterCd, runId);
        PayRetroStore.Setting retroItems = retro.isEmpty() || retroStore == null ? null : retroStore.setting(enterCd).orElse(null);
        long version = 0;
        if (!dry) {
            // 버전은 이전 결과를 지우기 전에 구한다(지운 뒤에는 MAX 가 없어 늘 1). 차수 잠금을 쥔 상태라 사이에 끼어들지 않는다.
            version = store.nextVersion(enterCd, runId);
            store.deleteRun(enterCd, runId);
        }
        int processed = 0;
        var decisionsFor = itemDecisions(enterCd, day, allVersions);
        for (Target t : targets) {
            usedOverrides.clear();
            boolean carry = t.retireDate() != null && t.retireDate().isBefore(month.atDay(1));
            // 이전 퇴직자의 양식 취소 정산은 기존 원장 근거대로 복원한다.
            // 차수 금액 조정(V169)은 조건·사원 예외보다 먼저다. 이전 퇴직자 정산(carry)에는 쓰지 않는다.
            Map<String, PayRunAdjustStore.Row> adj = carry ? Map.of() : adjustByEmp.getOrDefault(t.empId(), Map.of());
            Map<String, PayItemRules.Decision> decisions = carry ? Map.of()
                    : withAdjustments(decisionsFor.apply(t.empId()), adj);
            PayRetroStore.RunRetro empRetro = retro.get(t.empId());
            // 반영 뒤 지급 조건이나 사원 예외가 바뀌어도 원장과 다른 금액으로 과세하지 않는다.
            if (empRetro != null && retroItems != null) {
                var blockers = retroBlockers(t.empId(), day, allVersions, decisions, retroItems,
                        empRetro.taxable(), empRetro.nontax());
                if (!blockers.isEmpty()) throw PayrollInputException.conflict(String.join(" / ", blockers));
            }
            LocalDate wageDay = carry ? t.retireDate() : day;
            List<PayCalcEngine.Warning> extra = new ArrayList<>();
            Long wage = null;
            String wageBasis = null;
            Optional<Wage> w = dry && retroWages.get(t.empId()).covers(wageDay) ? Optional.of(retroWages.get(t.empId()))
                    : empInfo.wages(enterCd, t.empId()).stream().filter(x -> x.covers(wageDay)).findFirst();
            w = applySalaryTable(w, wageDay, (x, d) -> salaryTables == null ? Optional.empty()
                    : salaryTables.amountOn(enterCd, x.jobGradeCode(), x.step(), d), extra);
            if (w.isPresent()) {
                switch (w.get().wageType()) {
                    case "MONTHLY" -> {
                        wage = w.get().amount();
                        wageBasis = "월급";
                    }
                    case "ANNUAL" -> {
                        // 설계 D3 ① 추천안: 연봉 ÷ 12, 원 미만 절사(법정 산식 없음 — 회사 임금 정함). D3 결정 시 바뀔 수 있다.
                        wage = annualToMonthly(w.get().amount());
                        wageBasis = "연봉 " + w.get().amount() + "원 ÷ 12(원 미만 절사)";
                    }
                    default -> extra.add(new PayCalcEngine.Warning(null, "WAGE_TYPE_UNSUPPORTED",
                            "일급·시급 사원의 월 임금 계산은 아직 지원하지 않아요"));
                }
            }
            Map<String, Long> fixedAmounts = new HashMap<>();
            for (FixedItem f : fixed.getOrDefault(t.empId(), List.of())) {
                if (!f.covers(wageDay)) continue;
                fixedAmounts.merge(f.itemCode(), f.amount(), Long::sum);
            }
            Proration pr = carry ? Proration.full(month.lengthOfMonth())
                    : proration(month, t, leaves.getOrDefault(t.empId(), List.of()), parentalCodes, method,
                            leaveRules, extra);
            Map<String, NontaxLimit> limits = new HashMap<>();
            baseLimits.forEach((kind, base) -> limits.put(kind, base.missing() || base.limitWon() == null ? base
                    : new NontaxLimit(base.limitWon(), false,
                            used(enterCd, t.empId(), kind, runId, month, limitPeriods.get(kind),
                                    annualAdjustments.getOrDefault(t.empId(), Map.of())))));
            Map<String, List<Ledger>> empLedger = ledger.getOrDefault(t.empId(), Map.of());
            List<Item> empItems = disabled.isEmpty() ? calcItems : calcItems.stream()
                    .filter(i -> !disabled.contains(i.code()) || empLedger.containsKey(i.code()) || adj.containsKey(i.code()))
                    .toList();
            EmpInput in = new EmpInput(t.empId(), wage, wageBasis, fixedAmounts, empLedger, pr, stdMinutes,
                    dailyStdMinutes, dailyWage, null);
            if (dailyWage == DailyWage.AVERAGE
                    && empLedger.containsKey(PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY.name())) {
                PayCalcStore.WageResultRow current = null;
                if (t.retireDate() != null && month.equals(YearMonth.from(t.retireDate()))) {
                    // 근로기준법 제2조 제1항 제6호: 연차수당을 보류한 채 퇴직월 산입 임금을 먼저 계산한다.
                    var preliminary = PayCalcEngine.calculate(empItems, in, rates.orElse(null), limits, false, bonuses, decisions);
                    long amount = preliminary.lines().stream()
                            .filter(line -> versions.stream().anyMatch(v -> v.averageWage()
                                    && v.itemCode().equals(line.code())))
                            .mapToLong(PayCalcEngine.Line::amount).sum();
                    current = new PayCalcStore.WageResultRow(runId, PayrollInputStore.month(month), run.runKind(),
                            run.calcMode(), run.payDate(), amount, 0);
                }
                in = new EmpInput(t.empId(), wage, wageBasis, fixedAmounts, empLedger, pr, stdMinutes,
                        dailyStdMinutes, dailyWage, averageDaily(enterCd, t, month, current, inputsByEmp.get(t.empId())));
            }
            PayCalcEngine.Result r = PayCalcEngine.calculate(empItems, in, rates.orElse(null), limits, carry, bonuses, decisions);
            if (!extra.isEmpty()) {
                List<PayCalcEngine.Warning> all = new ArrayList<>(extra);
                all.addAll(r.warnings());
                r = new PayCalcEngine.Result(r.empId(), r.lines(), all, r.gross(), r.taxable(), r.nontax());
            }
            if (empRetro != null && retroItems != null) {
                r = retroLines(r, retroItems.nontaxItem(), empRetro.nontax());
            }
            final PayCalcEngine.Result calc = r;
            Map<String, String> kinds = new HashMap<>();
            versions.forEach(v -> kinds.put(v.itemCode(), v.nontaxKind()));
            List<String> lineKinds = r.lines().stream().map(l -> l.nontax() > 0
                    && (empRetro == null || retroItems == null || !l.code().equals(retroItems.nontaxItem())
                            || l.nontax() > empRetro.nontax()) ? kinds.get(l.code()) : null)
                    .toList();
            List<PayCalcEngine.Warning> taxWarnings = new ArrayList<>();
            long retroTaxable = empRetro == null ? 0 : Math.min(empRetro.taxable(), calc.taxable());
            long monthTaxable = r.taxable() - retroTaxable;
            PayEmpInfoStore.ForeignFlat flat = flats.get(t.empId());
            // 조세특례제한법 제18조의2제3항: 비과세를 배제해 이 달 비과세(소급분 제외)를 과세표준에 더한다. 시행령 제16조의2제5항의
            // 비과세 유지분(소득세법 시행령 제17조의4제1호 사택 제공 이익)은 비과세 종류 사전에 없어 급여 줄에 나오지 않는다.
            // 사용자 부담 건강·고용보험료(소득세법 제12조제3호 비과세, 국세청 외국인 연말정산 문답 4)는 보험료 계산 뒤에 더한다.
            long retroNontax = empRetro == null || retroItems == null ? 0 : Math.min(empRetro.nontax(), r.nontax());
            long flatPay = flat == null ? 0 : monthTaxable + r.nontax() - retroNontax;
            IncomeTaxCalculator.Tax tax = null;
            boolean flatApplied = false;
            if (flat == null) {
                tax = finishTax(incomeTax(taxCtx, families.get(t.empId()), monthTaxable, taxWarnings), empRetro, adj, taxWarnings);
            } else if (dry) {
                // 소급 재산정은 과거 4대보험료를 다시 산정하지 않으므로 원 차수에 저장된 사용자 부담분을 더한다.
                Long base = flatBase(flatPay, pastInsurances.stream().filter(i -> i.empId() == t.empId()).toList(),
                        insuranceRows.getOrDefault(t.empId(), List.of()), month, pastMissingTier.contains(t.empId()), taxWarnings);
                var flatTax = base == null ? null : foreignFlatTax(taxCtx, flatCtx, flat, day, base, taxWarnings);
                flatApplied = flatTax != null;
                tax = finishTax(flatTax, empRetro, adj, taxWarnings);
            }
            if (dry) {
                // 소급 재산정은 지급 항목·세액만 비교한다. 과거 4대보험료는 다시 산정하지 않는다(설계 10.3, 공단 정산).
                sims.put(t.empId(), new Sim(r, tax, kinds, flatApplied));
                continue;
            }
            List<PayCalcStore.InsuranceRow> insRows;
            var periods = active.getOrDefault(t.empId(), List.of());
            boolean leaveCase = !periods.isEmpty() || leaves.containsKey(t.empId());
            List<LeaveSettlement.Movement> movements = List.of();
            var empNotices = notices.getOrDefault(t.empId(), Map.of());
            Set<String> appliedNotices = Set.of();
            if (noticeMode && !leaveCase) {
                insRows = noticeRows(t, month, empNotices, empLedger, taxWarnings);
                appliedNotices = NOTICE_KINDS.stream().filter(empNotices::containsKey).collect(Collectors.toSet());
            } else {
                insRows = insurances(t, month, insuranceRows.getOrDefault(t.empId(), List.of()), profiles.get(t.empId()),
                        empLedger, insRates, stabilityKey, monthTaxable, keyName, taxWarnings, leaveCase, payBased);
                String site = empSites.get(t.empId());
                PayCalcStore.InsuranceRow acc = accident(t, month, insuranceRows.getOrDefault(t.empId(), List.of()),
                        profiles.get(t.empId()), site == null ? null : accidentRates.get(site), empLedger, insRates,
                        monthTaxable, taxWarnings);
                if (acc != null) {
                    insRows = new ArrayList<>(insRows);
                    insRows.add(acc);
                }
            }
            if (leaveCase) {
                var result = LeaveSettlement.calculate(t, month, monthTaxable, periods,
                        balances.getOrDefault(t.empId(), List.of()), insuranceRows.getOrDefault(t.empId(), List.of()),
                        insRows, empNotices, installments == null ? 1 : installments,
                        (key, at) -> at.equals(day) ? legalOnly.apply(key)
                                : legalRates.findEffective(key, at).map(LegalRateRow::rateValue), taxWarnings);
                insRows = result.rows();
                movements = result.movements();
                appliedNotices = result.appliedNotices();
            }
            List<InsuranceAdjustment.Posting> postings = List.of();
            if (adjustments.containsKey(t.empId())) {
                insRows = new ArrayList<>(insRows);
                postings = InsuranceAdjustment.apply(adjustments.get(t.empId()), month,
                        t.retireDate() != null && !t.retireDate().isAfter(month.atEndOfMonth()),
                        appliedNotices, insRows, taxWarnings);
            }
            // 조세특례제한법 제18조의2제3항: 소급분은 지급월과 독립적으로 원 귀속월 특례분만 신고 시 과세로 옮긴다.
            long flatRetro = empRetro == null ? 0 : Math.min(empRetro.flatNontax(), retroNontax);
            Long reportTaxable = flatRetro == 0 ? null : r.taxable() + flatRetro;
            long reportNontax = r.nontax() - flatRetro;
            if (flat != null) {
                Long base = flatBase(flatPay, insRows, insuranceRows.getOrDefault(t.empId(), List.of()), month,
                        taxWarnings.stream().anyMatch(warning -> "STABILITY_TIER_MISSING".equals(warning.code())), taxWarnings);
                var flatTax = base == null ? null : foreignFlatTax(taxCtx, flatCtx, flat, day, base, taxWarnings);
                if (base == null) reportTaxable = null;
                // 세액 수기 조정만으로 보류된 특례를 적용하지 않는다.
                if (flatTax != null) {
                    reportTaxable = base + retroTaxable + flatRetro;
                    reportNontax = retroNontax - flatRetro;
                }
                tax = finishTax(flatTax, empRetro, adj, taxWarnings);
            }
            if (!usedOverrides.isEmpty()) {
                taxWarnings.add(new PayCalcEngine.Warning(null, "RATE_OVERRIDE_USED", "법령 데이터가 없어 회사 임시 기준값으로 계산했어요: "
                        + String.join(", ", usedOverrides.stream().map(keyName).toList())));
            }
            Map<String, Long> payAmounts = new HashMap<>();
            r.lines().forEach(l -> payAmounts.put(l.code(), l.amount()));
            List<PayCalcStore.DeductRow> deductRows = deductions(t.empId(), deductItems, empLedger,
                    carry ? Map.of() : fixedAmounts, payAmounts, taxWarnings, decisions);
            if (!adj.isEmpty()) {
                Set<String> applied = new HashSet<>();
                r.lines().forEach(l -> applied.add(l.code()));
                deductRows.forEach(d -> applied.add(d.itemCode()));
                adj.keySet().stream().filter(TAX_NAMES::containsKey).forEach(applied::add);
                adjustNotes(adj, applied, adjustNames, taxWarnings);
            }
            if (!taxWarnings.isEmpty()) {
                List<PayCalcEngine.Warning> all = new ArrayList<>(r.warnings());
                all.addAll(taxWarnings);
                r = new PayCalcEngine.Result(r.empId(), r.lines(), all, r.gross(), r.taxable(), r.nontax());
            }
            store.insert(enterCd, runId, r, lineKinds, tax, version, user.loginId());
            if (reportTaxable != null) {
                store.saveReportAmounts(enterCd, runId, r.empId(), reportTaxable, reportNontax);
            }
            store.insertInsurances(enterCd, runId, insRows);
            if (!postings.isEmpty()) store.insertAdjustments(enterCd, runId, postings);
            if (!movements.isEmpty()) store.insertMovements(enterCd, runId, movements);
            if (debts.containsKey(t.empId())) {
                long available = r.gross() - (tax == null ? 0 : tax.incomeTax() + tax.localTax())
                        - insRows.stream().mapToLong(PayCalcStore.InsuranceRow::employeeAmount).sum()
                        - deductRows.stream().mapToLong(PayCalcStore.DeductRow::amount).sum();
                var allowed = new HashMap<>(carryRules);
                decisions.forEach((code, decision) -> { if (decision.excluded()) allowed.remove(code); });
                // 조정한 공제는 최종 공제액이 조정액이 되도록 이월 회수분을 조정액 안에서 센다.
                Set<String> adjusted = adj.keySet().stream().filter(code -> !TAX_NAMES.containsKey(code))
                        .collect(Collectors.toSet());
                deductRows = DeductionCarry.recover(carry ? 0 : available, deductRows, debts.get(t.empId()), allowed,
                        adjusted, m -> store.recover(enterCd, runId, m));
            }
            store.insertDeductions(enterCd, runId, deductRows);
            PayRunJobs.progress(++processed, targets.size());
        }
        return sims;
    }

    /** 법인 설정의 '소급분(비과세)' 항목 줄은 귀속월별로 이미 판정한 비과세 합계라 이 달 한도로 다시 나누지 않는다(#511). */
    static PayCalcEngine.Result retroLines(PayCalcEngine.Result r, String nontaxItem, long retroNontax) {
        if (retroNontax == 0 || nontaxItem == null || r.lines().stream().noneMatch(l -> l.code().equals(nontaxItem))) {
            return r;
        }
        List<PayCalcEngine.Line> lines = r.lines().stream().map(l -> !l.code().equals(nontaxItem) ? l
                : new PayCalcEngine.Line(l.code(), l.name(), l.amount(), l.quantity(), l.basis(), l.inputIds(),
                        l.taxable() - retroNontax, l.nontax() + retroNontax)).toList();
        long taxable = lines.stream().mapToLong(PayCalcEngine.Line::taxable).sum();
        long nontax = lines.stream().mapToLong(PayCalcEngine.Line::nontax).sum();
        return new PayCalcEngine.Result(r.empId(), lines, r.warnings(), r.gross(), taxable, nontax);
    }

    @Transactional
    public void defer(AuthUser user, long runId, long empId, long version) {
        String enterCd = user.enterCd();
        Run run = lock(enterCd, runId);
        if (!PayRunService.REGULAR.equals(run.runKind()) || !"INTERNAL".equals(run.calcMode())
                || !CALCULABLE.contains(run.stage())) {
            throw PayrollInputException.conflict("확정 전 정기 내부 계산 결과에서만 이월할 수 있어요");
        }
        var before = view(enterCd, run);
        if (before.calcVersion() == null || before.calcVersion() != version) {
            throw PayrollInputException.conflict("계산 결과가 바뀌었어요. 다시 확인해 주세요");
        }
        var emp = before.results().stream().filter(e -> e.empId() == empId).findFirst()
                .orElseThrow(() -> PayrollInputException.notFound("사원 계산 결과를 찾을 수 없어요"));
        long shortage = (emp.incomeTax() == null ? 0 : emp.incomeTax()) + (emp.localTax() == null ? 0 : emp.localTax())
                + emp.insurances().stream().mapToLong(InsuranceView::employeeAmount).sum()
                + emp.deductions().stream().mapToLong(DeductView::amount).sum() - emp.gross();
        LocalDate day = run.payMonth().atEndOfMonth();
        var rules = items.list(enterCd).stream().filter(i -> i.use() && i.covers(day)
                && PayItemService.DEDUCT.equals(i.itemKind())).collect(Collectors.toMap(PayItemStore.Row::itemCode, i -> i));
        for (var reduction : DeductionCarry.defer(shortage, emp.deductions(), rules)) {
            store.defer(enterCd, runId, empId, day, reduction);
        }
    }

    /** 저장된 계산 결과(금액 포함). 컨트롤러가 대상자마다 개인정보 조회 로그를 남긴다. */
    @Transactional(readOnly = true)
    public ResultView results(AuthUser user, long runId) {
        String enterCd = user.enterCd();
        Run run = runs.find(enterCd, runId)
                .orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        return view(enterCd, run);
    }

    /**
     * 가산율(퍼센트)과 규모 적용 여부로 엔진 가산율을 만든다. 근로기준법 제56조 제1항(연장)·제2항 제1호·제2호(휴일 8시간
     * 이내·초과)·제3항(야간), 제11조·시행령 제7조 별표 1(규모: 미적용이면 가산 0 → 연장·휴일 100%, 야간 0).
     */
    static Rates rates(BigDecimal overtime, BigDecimal night, BigDecimal holiday, BigDecimal holidayExcess,
            boolean applies) {
        return new Rates(overtime, night, holiday, holidayExcess, applies);
    }

    // ---- 내부 ----

    private Run lock(String enterCd, long runId) {
        Run run = runs.find(enterCd, runId)
                .orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        if (PayRunService.REGULAR.equals(run.runKind())) {
            // 급여 월 단계 변경(진행·되돌리기)과 줄 세운다. 잠금 순서 work_period → pay_run(PayRunService 와 같음).
            guard.lockStage(enterCd, PAY, run.payMonth());
        }
        return runs.lock(enterCd, runId)
                .orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
    }

    private Optional<Rates> rates(String enterCd, LocalDate day) {
        try {
            boolean applies = scope.applies(LegalScopeKey.OVERTIME_PREMIUM, enterCd, day);
            return Optional.of(rates(pct(LegalRateItem.OVERTIME_PREMIUM_RATE, day),
                    pct(LegalRateItem.NIGHT_PREMIUM_RATE, day), pct(LegalRateItem.HOLIDAY_PREMIUM_RATE, day),
                    pct(LegalRateItem.HOLIDAY_EXCESS_PREMIUM_RATE, day), applies));
        } catch (LegalRateException | LegalScopeException | EnterSettingMissingException e) {
            return Optional.empty();
        }
    }

    /** 지급일의 간이세액표·legal_rate. 없으면 failure 에 경고 코드·문구(사원마다 같은 경고로 남긴다). */
    record TaxContext(IncomeTaxCalculator.Table table, IncomeTaxCalculator.Params params, String failureCode,
            String failure) {
    }

    private TaxContext taxContext(LocalDate payDate) {
        Optional<IncomeTaxCalculator.Table> table = incomeTaxes.table(payDate);
        if (table.isEmpty()) {
            return new TaxContext(null, null, "TAX_TABLE_MISSING", "지급일 " + payDate + "에 유효한 간이세액표가 없어요");
        }
        try {
            IncomeTaxCalculator.Params p = IncomeTaxCalculator.params(
                    key -> legalRates.findEffective(key, payDate).map(LegalRateRow::rateValue), incomeTaxes.ratioKeys());
            return new TaxContext(table.get(), p, null, null);
        } catch (IncomeTaxCalculator.TaxInputException e) {
            return new TaxContext(null, null, e.code(), e.getMessage());
        } catch (LegalRateException e) {
            return new TaxContext(null, null, "TAX_RATE_MISSING", "소득세 기준값을 읽지 못했어요");
        }
    }

    /** 소급분 세액 차액을 더하고 조정을 반영한다. */
    private static IncomeTaxCalculator.Tax finishTax(IncomeTaxCalculator.Tax tax, PayRetroStore.RunRetro empRetro,
            Map<String, PayRunAdjustStore.Row> adj, List<PayCalcEngine.Warning> warnings) {
        if (tax != null && empRetro != null) {
            tax = new IncomeTaxCalculator.Tax(tax.incomeTax() + empRetro.incomeTax(), tax.localTax() + empRetro.localTax(),
                    Objects.toString(tax.basis(), "") + String.format(
                            " · 소급분 %,d원은 귀속월별 재계산 세액 차액(소득세 %,d원·지방소득세 %,d원)",
                            empRetro.taxable(), empRetro.incomeTax(), empRetro.localTax()));
        }
        return adjustTax(tax, adj, warnings);
    }

    private static final String LEDGER_ONLY = "원장 정산 금액만";
    private static final List<String> FLAT_INSURANCES = List.of("HEALTH", "EMPLOYMENT");

    // 조세특례제한법 제18조의2제3항: 정산만 있는 행은 당월 사용자 부담분이 산정됐다는 근거가 아니다.
    private static Long flatBase(long pay, List<PayCalcStore.InsuranceRow> rows, List<Insurance> history,
            YearMonth month, boolean missingTier, List<PayCalcEngine.Warning> warnings) {
        for (String code : FLAT_INSURANCES) {
            var row = rows.stream().filter(i -> code.equals(i.insurance())).findFirst().orElse(null);
            if (row == null || LEDGER_ONLY.equals(row.basisText())
                    || InsuranceAdjustment.SETTLEMENT_ONLY.equals(row.basisText())) {
                var status = insuranceStatus(history.stream().filter(i -> code.equals(i.insurance())).toList(), month);
                if (status != null && (status.exempt()
                        || (status.loss() != null && status.loss().isBefore(month.atDay(1))))) continue;
            } else if (!"EMPLOYMENT".equals(code) || !missingTier
                    || Objects.toString(row.basisText(), "").contains("휴직 월별 부과 없음")
                    || "공단 고지 금액 우선".equals(row.basisText())) {
                continue;
            }
            warnings.add(new PayCalcEngine.Warning(null, "FOREIGN_FLAT_HELD", INSURANCE_NAMES.get(code)
                    + " 사용자 부담액이 확인되지 않아 외국인근로자 단일세율 세액과 신고금액 계산을 보류했어요"));
            return null;
        }
        return pay + flatEmployerPremium(rows);
    }

    /**
     * 단일세율 과세표준에 더할 사용자 부담 건강·고용보험료(조세특례제한법 제18조의2제3항이 배제하는 소득세법 제12조제3호 비과세,
     * 국세청 「외국인 근로자 연말정산」 문답 4 — docs/legal-rate-seed-sources.md #570 절). 장기요양보험료는 근거 문서에 없어 넣지 않는다.
     */
    static long flatEmployerPremium(List<PayCalcStore.InsuranceRow> rows) {
        return rows.stream().filter(i -> FLAT_INSURANCES.contains(i.insurance()))
                .mapToLong(PayCalcStore.InsuranceRow::employerAmount).sum();
    }

    /** 귀속월 말일의 외국인근로자 단일세율 기준값. 없으면 failure(사원마다 같은 경고). */
    record FlatContext(IncomeTaxCalculator.FlatRule rule, String failureCode, String failure) {
    }

    private FlatContext flatContext(LocalDate day) {
        try {
            return new FlatContext(IncomeTaxCalculator.flatRule(
                    key -> legalRates.findEffective(key, day).map(LegalRateRow::rateValue),
                    legalRates.firstEffectiveFrom(IncomeTaxCalculator.FLAT_MAX_YEARS_KEY).orElse(null)), null, null);
        } catch (IncomeTaxCalculator.TaxInputException e) {
            return new FlatContext(null, e.code(), e.getMessage());
        } catch (LegalRateException e) {
            return new FlatContext(null, "TAX_RATE_MISSING", "외국인근로자 단일세율 기준값을 읽지 못했어요");
        }
    }

    /**
     * 외국인근로자 단일세율 신청 사원의 정기 급여 소득세(조세특례제한법 제18조의2제2항~제4항, #570). 기준값이 없거나 요건(개시 시한·
     * 적용 기간)을 넘기면 간이세액표로 바꾸지 않고 null + 경고(FOREIGN_FLAT_HELD) — 요건을 넘긴 신청의 원천징수 방법은 국세청 해석
     * 확인 전까지 보류한다(2027-01-01 저장소 주인 답). 끝수·소액부징수·지방소득세 요율은 지급일 기준값(taxCtx)을 쓴다.
     */
    static IncomeTaxCalculator.Tax foreignFlatTax(TaxContext taxCtx, FlatContext flatCtx, PayEmpInfoStore.ForeignFlat flat,
            LocalDate incomeDay, long base, List<PayCalcEngine.Warning> warnings) {
        if (taxCtx.params() == null) {
            warnings.add(new PayCalcEngine.Warning(null, taxCtx.failureCode(), taxCtx.failure()));
            return null;
        }
        if (flatCtx.rule() == null) {
            warnings.add(new PayCalcEngine.Warning(null, flatCtx.failureCode(), flatCtx.failure()));
            return null;
        }
        String reason = IncomeTaxCalculator.flatIneligible(flatCtx.rule(), flat.firstWorkDate(), flat.reentryWorkDate(),
                incomeDay);
        if (reason != null) {
            warnings.add(new PayCalcEngine.Warning(null, "FOREIGN_FLAT_HELD", "외국인근로자 단일세율 신청이 있지만 " + reason
                    + ". 국세청 해석 확인 전이라 소득세를 계산하지 않았어요"));
            return null;
        }
        return IncomeTaxCalculator.foreignFlat(taxCtx.params(), flatCtx.rule(), base);
    }

    /**
     * 매월분 근로소득세·지방소득세(설계 4.1의 7·8). 과세 금액은 비과세를 뺀 월급여액(별표 2 제6호 "월급여액")이다.
     * 공제대상 가족 정보가 없거나 계산할 수 없으면 0 으로 두지 않고 null + 경고(조용히 0 원천징수 금지).
     */
    static IncomeTaxCalculator.Tax incomeTax(TaxContext ctx, TaxFamily family, long taxable,
            List<PayCalcEngine.Warning> warnings) {
        if (ctx.failure() != null) {
            warnings.add(new PayCalcEngine.Warning(null, ctx.failureCode(), ctx.failure()));
            return null;
        }
        if (family == null) {
            warnings.add(new PayCalcEngine.Warning(null, "TAX_FAMILY_MISSING",
                    "지급일에 유효한 공제대상 가족 수가 없어 소득세를 계산하지 않았어요"));
            return null;
        }
        try {
            return IncomeTaxCalculator.monthly(ctx.table(), ctx.params(), BigDecimal.valueOf(taxable),
                    family.familyCount(), family.childCount(), family.withholdingRatio());
        } catch (IncomeTaxCalculator.TaxInputException e) {
            warnings.add(new PayCalcEngine.Warning(null, e.code(), e.getMessage()));
            return null;
        }
    }

    /**
     * 연차 미사용 수당용 평균임금 1일분(#426, 제2조 제2항 비교 전). 사유 발생일: 귀속월 말까지 퇴직했으면 퇴직일 다음 날
     * (근로관계가 끝나 수당 지급 사유가 생긴 날), 아니면 귀속월 1일(그 달 지급하는 수당의 직전 3개월 — PR 에 확인 요청).
     * 제외 기간은 발령 휴직 제안(propose)을 그대로 쓰고, 상여 차수가 있어 지급대상기간을 확정해야 하는 등 '확인 필요'면
     * 수당을 보류한다(조용히 다른 값으로 계산하지 않는다). 통상임금 일급 비교는 엔진이 한다(ORDINARY_MISSING 은 무시).
     */
    private AverageDaily averageDaily(String enterCd, Target t, YearMonth month,
            PayCalcStore.WageResultRow current, AverageInput input) {
        LocalDate occurrence = t.retireDate() != null
                && !t.retireDate().isAfter(month.atEndOfMonth()) ? t.retireDate().plusDays(1) : month.atDay(1);
        try {
            AverageWageService.Proposal p = averageWages.propose(enterCd, t.empId(), occurrence);
            List<AverageWageCalculator.Exclusion> exclusions = p.exclusions().stream()
                    .map(AverageWageService.SuggestedExclusion::exclusion).toList();
            List<AverageWageCalculator.WageSegment> wages = null;
            if (input != null && input.manualWages() != null) {
                wages = new ArrayList<>();
                for (ManualWage w : input.manualWages()) {
                    if (w == null || w.from() == null || w.to() == null || w.from().isAfter(w.to())
                            || w.amount() == null || w.amount() < 0 || p.period() == null
                            || w.from().isBefore(p.period().from()) || w.to().isAfter(p.period().to())) {
                        return new AverageDaily(null, null, "산정 기간 안의 임금 기간과 금액을 확인해 주세요");
                    }
                    wages.add(new AverageWageCalculator.WageSegment(w.from(), w.to(), w.amount(),
                            AverageWageCalculator.Source.MANUAL, "급여 계산 직접 입력"));
                }
            }
            List<AverageWageCalculator.LeavePay> leavePays = new ArrayList<>();
            if (p.period() != null) {
                LocalDate start = p.period().occurrenceUsed().minusMonths(AverageWageCalculator.LOOKBACK_MONTHS);
                for (var pay : store.leavePayments(enterCd, t.empId(), start, p.period().to())) {
                    Boolean separation = input == null || input.fromSeparation() == null ? null
                            : input.fromSeparation().get(pay.runId());
                    if (separation == null) {
                        return new AverageDaily(null, null, "차수 " + pay.runId()
                                + " 연차수당이 퇴직으로 발생했는지 확인해 주세요");
                    }
                    leavePays.add(new AverageWageCalculator.LeavePay(pay.payDate(), pay.amount(), separation));
                }
            }
            AverageWageCalculator.Result r = averageWages.calculate(enterCd, t.empId(),
                    new AverageWageService.Request(occurrence, exclusions, wages, null, leavePays, null), current);
            List<String> problems = r.issues().stream().filter(i -> !"ORDINARY_MISSING".equals(i.code()))
                    .map(AverageWageCalculator.Issue::message).toList();
            if (!problems.isEmpty() || r.averageDaily() == null) {
                return new AverageDaily(null, null, problems.isEmpty() ? "평균임금이 없어요" : String.join(" ", problems));
            }
            return new AverageDaily(r.averageDaily(), "사유 발생일 " + occurrence + ", 임금 총액 ÷ " + r.totalDays()
                    + "일, 근로기준법 제2조 제1항 제6호", null);
        } catch (PayrollInputException e) {
            return new AverageDaily(null, null, e.getMessage());
        }
    }

    private BigDecimal pct(LegalRateItem item, LocalDate day) {
        return legalRates.getEffective(item, day).rateValue();
    }

    private Long setting(String enterCd, EnterSettingKey key, LocalDate day) {
        try {
            return (long) settings.value(enterCd, key, day);
        } catch (EnterSettingMissingException e) {
            return null;
        }
    }

    private static Item item(PayItemStore.Row r) {
        Premium premium = r.premiumKind() == null ? null : Arrays.stream(Premium.values())
                .filter(p -> p.input.name().equals(r.premiumKind())).findFirst().orElse(null);
        return new Item(r.itemCode(), r.itemName(), CalcMethod.valueOf(r.calcMethod()), r.formula(), premium,
                r.ordinaryWage(), r.taxType(), r.nontaxKind(), r.prorate(), r.payDuringLeave());
    }

    /**
     * 일할(설계 4.3, 방식은 법인 설정 PAY_PRORATION_METHOD — 1 = 달력 일수만 있음). 무급 휴직 일수는 그 달 재직 구간과 겹치는
     * 휴직 발령 기간(종료일이 없으면 복귀 예정일, 둘 다 없으면 월말까지)이다.
     */
    private static Proration proration(YearMonth month, Target t, List<LeavePeriodView> leaves,
            List<String> parentalCodes, Long method, List<PayLeaveRateStore.Rule> leaveRules,
            List<PayCalcEngine.Warning> warnings) {
        if (method == null || method != 1L) {
            warnings.add(new PayCalcEngine.Warning(null, "PRORATION_METHOD_UNKNOWN",
                    "일할 방식 설정이 없어 일할하지 않았어요"));
            return Proration.full(month.lengthOfMonth());
        }
        LocalDate first = month.atDay(1);
        LocalDate last = month.atEndOfMonth();
        LocalDate from = t.hireDate() != null && t.hireDate().isAfter(first) ? t.hireDate() : first;
        LocalDate to = t.retireDate() != null && t.retireDate().isBefore(last) ? t.retireDate() : last;
        // #494 육아휴직은 무급. 다른 처리방식은 유급 여부가 없어 기존 일할 대상만 종전대로 계산한다.
        BitSet off = new BitSet();
        BitSet unpaid = new BitSet();
        for (LeavePeriodView l : leaves) {
            LocalDate end = l.endDate() != null ? l.endDate() : l.plannedEndDate();
            LocalDate s = l.startDate().isAfter(from) ? l.startDate() : from;
            LocalDate e = end == null || end.isAfter(to) ? to : end;
            if (s.isAfter(e)) continue;
            off.set(s.getDayOfMonth(), e.getDayOfMonth() + 1);
            if (l.leaveTypeCode() != null && parentalCodes.contains(l.leaveTypeCode())) {
                unpaid.set(s.getDayOfMonth(), e.getDayOfMonth() + 1);
            }
        }
        if (off.cardinality() != unpaid.cardinality()) {
            warnings.add(new PayCalcEngine.Warning(null, "LEAVE_PAY_UNKNOWN",
                    "휴직 유형의 유급 여부 확인 필요. 미확인 기간은 일할 대상 항목에서만 제외했어요"));
        }
        if (unpaid.cardinality() == month.lengthOfMonth()) {
            warnings.add(new PayCalcEngine.Warning(null, "UNPAID_LEAVE_MONTH", "휴직(무급)"));
        }
        return Proration.calendarDays(month, t.hireDate(), t.retireDate(), unpaid.cardinality(),
                off.cardinality() - unpaid.cardinality())
                .withLeaveRates(leaveRates(leaves, from, to, unpaid, leaveRules));
    }

    /**
     * 휴직 종류별 지급률(#571, 설계 11.2 3단계). 휴직 날마다 그날 유효한 규칙(적용 시작일~종료일)을 찾아 (항목, 휴직 유형, 지급률)별
     * 일수를 센다. 기간이 겹친 휴직은 먼저 나온 발령의 유형으로 하루만 센다. 규칙이 없는 날은 #494 처리 그대로다.
     */
    static List<PayCalcEngine.LeaveRate> leaveRates(List<LeavePeriodView> leaves, LocalDate from, LocalDate to,
            BitSet unpaid, List<PayLeaveRateStore.Rule> rules) {
        if (rules.isEmpty()) return List.of();
        record Key(String item, String type, String typeName, BigDecimal pct, boolean unpaid) {}
        Map<Key, Integer> days = new LinkedHashMap<>();
        BitSet seen = new BitSet();
        for (LeavePeriodView l : leaves) {
            if (l.leaveTypeCode() == null) continue;
            LocalDate end = l.endDate() != null ? l.endDate() : l.plannedEndDate();
            LocalDate s = l.startDate().isAfter(from) ? l.startDate() : from;
            LocalDate e = end == null || end.isAfter(to) ? to : end;
            for (LocalDate d = s; !d.isAfter(e); d = d.plusDays(1)) {
                int dom = d.getDayOfMonth();
                if (seen.get(dom)) continue;
                seen.set(dom);
                for (PayLeaveRateStore.Rule r : rules) {
                    if (r.leaveTypeCode().equals(l.leaveTypeCode()) && r.covers(d)) {
                        days.merge(new Key(r.itemCode(), r.leaveTypeCode(), r.leaveTypeName(), r.ratePct(),
                                unpaid.get(dom)), 1, Integer::sum);
                    }
                }
            }
        }
        List<PayCalcEngine.LeaveRate> out = new ArrayList<>();
        days.forEach((k, n) -> out.add(new PayCalcEngine.LeaveRate(k.item(), k.type(), k.typeName(), k.pct(), n,
                k.unpaid())));
        return out;
    }

    private long used(String enterCd, long empId, String kind, long runId, YearMonth month, String period,
            Map<String, Long> adjustments) {
        if ("YEAR".equals(period)) {
            return store.usedNontax(enterCd, empId, kind, runId, YearMonth.of(month.getYear(), 1),
                    YearMonth.of(month.getYear(), 12)) + adjustments.getOrDefault(kind, 0L);
        }
        return store.usedNontax(enterCd, empId, kind, runId, month, month);
    }

    /** 귀속월 기준 자격 상태. exempt 면 적용 제외 신고(EXEMPT). */
    record InsuranceStatus(LocalDate acquire, LocalDate loss, Long base, boolean exempt) {
    }

    /** 설계 D3 ① 추천안: 연봉 ÷ 12, 원 미만 절사(법정 산식 없음 — 회사 임금 정함). 급여 계산과 연봉 구성·인상 시뮬레이션(#514)이 같이 쓴다. */
    static long annualToMonthly(long annual) {
        return BigDecimal.valueOf(annual).divide(MONTHS_PER_YEAR, 0, RoundingMode.DOWN).longValueExact();
    }

    /**
     * 신고 이력(pay_emp_insurance)에서 귀속월 말일까지의 자격 상태를 만든다. 이어진 ACQUIRED 의 첫 사건일이 취득일(뒤
     * ACQUIRED 는 기준 금액 변경), LOST 사건일이 상실일, 마지막 행이 EXEMPT 면 적용 제외. 취득 이력이 없으면 null.
     */
    static InsuranceStatus insuranceStatus(List<Insurance> rows, YearMonth month) {
        var periods = insurancePeriods(rows, month);
        return periods.isEmpty() ? null : periods.get(periods.size() - 1);
    }

    private static List<InsuranceStatus> insurancePeriods(List<Insurance> rows, YearMonth month) {
        List<InsuranceStatus> periods = new ArrayList<>();
        LocalDate day = month.atEndOfMonth();
        List<Insurance> sorted = rows.stream()
                .filter(i -> !i.eventDate().isAfter(day))
                .sorted(Comparator.comparing(Insurance::eventDate).thenComparing(Insurance::effectiveFrom)).toList();
        LocalDate acquire = null;
        LocalDate loss = null;
        Long base = null;
        List<Insurance> acquired = new ArrayList<>();
        String prev = null;
        for (Insurance i : sorted) {
            if ("ACQUIRED".equals(i.status())) {
                if (!"ACQUIRED".equals(prev)) {
                    if (acquire != null && loss != null && !loss.isBefore(month.atDay(1))) {
                        periods.add(new InsuranceStatus(acquire, loss, base, false));
                    }
                    acquire = i.eventDate();
                    loss = null;
                    base = null;
                    acquired.clear();
                }
                acquired.add(i);
            } else if ("LOST".equals(i.status())) {
                loss = i.eventDate();
                // 월중 상실은 마지막 가입일에 유효했던 금액만 쓴다. 이후 월에는 이월하지 않는다.
                base = loss.isAfter(month.atDay(1)) ? insuranceBase(acquired, loss.minusDays(1)) : null;
            }
            prev = i.status();
        }
        if ("EXEMPT".equals(prev)) {
            return List.of(new InsuranceStatus(null, null, null, true));
        }
        if (acquire != null) {
            if (loss == null) {
                base = insuranceBase(acquired, day);
            }
            periods.add(new InsuranceStatus(acquire, loss, base, false));
        }
        return periods;
    }

    private static Long insuranceBase(List<Insurance> acquired, LocalDate day) {
        return acquired.stream().filter(i -> i.covers(day))
                .max(Comparator.comparing(Insurance::effectiveFrom)).map(Insurance::baseAmount).orElse(null);
    }

    /**
     * 사원 한 명의 4대보험(#418). 보험료는 {@link SocialInsuranceCalculator}, 원장 정산 금액(*_SETTLE)은 근로자 부담에 더한다.
     * 자격 이력·기준 금액·그 달 기준값이 없으면 그 보험은 행을 만들지 않고 경고(0 원으로 저장하지 않는다). 금액은 경고에 쓰지 않는다.
     */
    static List<PayCalcStore.InsuranceRow> insurances(Target t, YearMonth month, List<Insurance> rows,
            InsuranceProfile profile, Map<String, List<Ledger>> ledger, Function<String, Optional<BigDecimal>> rates,
            String stabilityKey, List<PayCalcEngine.Warning> warnings) {
        return insurances(t, month, rows, profile, ledger, rates, stabilityKey, null, warnings);
    }

    /**
     * monthPay 는 그 달 과세 급여(비과세 제외 근로소득) 합계. 고용보험은 신고 기준 금액이 없으면 이 금액을 보수로 쓴다
     * (고용산재보험료징수법 제2조제3호 "보수" = 소득세법 근로소득 − 비과세, 제16조의3 월별보험료 = 월평균보수 × 보험료율).
     * 고용보험 신고 이력이 하나도 없으면 입사일 취득(퇴직자는 퇴직 다음 날 상실)으로 본다 — 사원마다 취득을 넣지 않아도 되게(2026-12-27).
     * 장기요양은 건강보험료로 계산하므로 장기요양 신고 행에 금액이 없으면 건강보험 신고 금액을 쓴다.
     */
    static List<PayCalcStore.InsuranceRow> insurances(Target t, YearMonth month, List<Insurance> rows,
            InsuranceProfile profile, Map<String, List<Ledger>> ledger, Function<String, Optional<BigDecimal>> rates,
            String stabilityKey, Long monthPay, List<PayCalcEngine.Warning> warnings) {
        return insurances(t, month, rows, profile, ledger, rates, stabilityKey, monthPay, key -> key, warnings);
    }

    /** keyName = 법령 기준값 코드 → 사용자에게 보일 이름(legal_rate_item.item_name, 2026-12-28). 경고에 코드를 그대로 보이지 않는다. */
    static List<PayCalcStore.InsuranceRow> insurances(Target t, YearMonth month, List<Insurance> rows,
            InsuranceProfile profile, Map<String, List<Ledger>> ledger, Function<String, Optional<BigDecimal>> rates,
            String stabilityKey, Long monthPay, Function<String, String> keyName, List<PayCalcEngine.Warning> warnings) {
        return insurances(t, month, rows, profile, ledger, rates, stabilityKey, monthPay, keyName, warnings, false);
    }

    static List<PayCalcStore.InsuranceRow> insurances(Target t, YearMonth month, List<Insurance> rows,
            InsuranceProfile profile, Map<String, List<Ledger>> ledger, Function<String, Optional<BigDecimal>> rates,
            String stabilityKey, Long monthPay, Function<String, String> keyName, List<PayCalcEngine.Warning> warnings,
            boolean leaveCase) {
        return insurances(t, month, rows, profile, ledger, rates, stabilityKey, monthPay, keyName, warnings, leaveCase, Set.of());
    }

    /** 회사 설정(PAY_INS_BASIS_*)이 '그 달 과세 급여'인 보험 코드. 장기요양은 건강보험 설정을 따른다. */
    private Set<String> payBasedInsurances(String enterCd, LocalDate day) {
        Set<String> out = new HashSet<>();
        if (Long.valueOf(2).equals(setting(enterCd, EnterSettingKey.PAY_INS_BASIS_PENSION, day))) {
            out.add(SocialInsuranceCalculator.Kind.NATIONAL_PENSION.name());
        }
        if (Long.valueOf(2).equals(setting(enterCd, EnterSettingKey.PAY_INS_BASIS_HEALTH, day))) {
            out.add(SocialInsuranceCalculator.Kind.HEALTH.name());
            out.add(SocialInsuranceCalculator.Kind.LONG_TERM_CARE.name());
        }
        if (Long.valueOf(2).equals(setting(enterCd, EnterSettingKey.PAY_INS_BASIS_EMPLOYMENT, day))) {
            out.add(SocialInsuranceCalculator.Kind.EMPLOYMENT.name());
        }
        return out;
    }

    /**
     * payBased 에 든 보험은 신고 기준 금액 대신 그 달 과세 급여(monthPay)로 보험료를 낸다(회사 설정, 요율 공제 방식).
     * 상·하한은 계산기가 법령 기준값으로 적용한다. 자격(취득·상실·적용 제외)은 신고 이력 그대로 본다.
     */
    static List<PayCalcStore.InsuranceRow> insurances(Target t, YearMonth month, List<Insurance> rows,
            InsuranceProfile profile, Map<String, List<Ledger>> ledger, Function<String, Optional<BigDecimal>> rates,
            String stabilityKey, Long monthPay, Function<String, String> keyName, List<PayCalcEngine.Warning> warnings,
            boolean leaveCase, Set<String> payBased) {
        var calculationRows = withDefaultEmployment(t, rows, monthPay);
        var healthRows = rows.stream().filter(i -> "HEALTH".equals(i.insurance())).toList();
        List<PayCalcStore.InsuranceRow> out = new ArrayList<>();
        List<String> noInfo = new ArrayList<>();
        for (SocialInsuranceCalculator.Kind kind : SocialInsuranceCalculator.Kind.values()) {
            String code = kind.name();
            long settle = ledger.getOrDefault(code + "_SETTLE", List.of()).stream().map(Ledger::amount)
                    .filter(Objects::nonNull).mapToLong(Long::longValue).sum();
            var periods = coveragePeriods(code, month, calculationRows, healthRows);
            if (periods.isEmpty()) {
                noInfo.add(kind.label());
                if (settle != 0) {
                    warnings.add(new PayCalcEngine.Warning(null, "INSURANCE_SETTLE_UNAPPLIED",
                            kind.label() + " 자격 이력이 없어 정산 금액을 공제에 넣지 않았어요"));
                }
                continue;
            }
            InsuranceStatus latest = periods.get(periods.size() - 1);
            if (latest.loss() != null && latest.loss().isBefore(month.atDay(1))) {
                // 상실 다음 달부터는 월 보험료 계산 없이 공단 고지 정산액만 반영한다.
                if (settle != 0) {
                    out.add(new PayCalcStore.InsuranceRow(t.empId(), code, 0, 0, settle, settle, 0, false,
                            "자격 상실 후 정산"));
                }
                continue;
            }
            if (latest.exempt()) {
                out.add(new PayCalcStore.InsuranceRow(t.empId(), code, 0, 0, settle, settle, 0, true,
                        "적용 제외 신고(사원 급여 정보)"));
                continue;
            }
            try {
                var p = monthlyPremium(kind, month, periods, profile, rates, stabilityKey, s -> {
                    String note = "";
                    Long base = s.base();
                    if (base == null && kind == SocialInsuranceCalculator.Kind.LONG_TERM_CARE) {
                        // 장기요양의 마지막 가입일에 유효한 건강보험 금액만 사용한다.
                        LocalDate day = s.loss() == null ? month.atEndOfMonth() : s.loss().minusDays(1);
                        base = insurancePeriods(healthRows, month).stream()
                                .filter(h -> !h.exempt() && !h.acquire().isAfter(day)
                                        && (h.loss() == null || day.isBefore(h.loss())))
                                .findFirst().map(InsuranceStatus::base).orElse(null);
                        note = base == null ? "" : " (건강보험 신고 금액)";
                    }
                    // 고용산재보험료징수법 제16조의9·제16조의10. 휴직 급여의 보수 기준 공제와 월별 고지를 구분한다.
                    if (leaveCase && kind == SocialInsuranceCalculator.Kind.EMPLOYMENT && monthPay != null) {
                        base = Math.max(0, monthPay);
                        note = " (휴직 당월 과세 급여)";
                    }
                    if (payBased.contains(code) && monthPay != null) {
                        // 회사 설정: 그 달 과세 급여 기준 공제(요율 공제). 장기요양은 건강보험과 같은 기준으로 건강보험료에서 낸다.
                        base = Math.max(0, monthPay);
                        note = " (회사 설정: 이번 달 과세 급여 기준)";
                    }
                    if (base == null && kind == SocialInsuranceCalculator.Kind.EMPLOYMENT && monthPay != null
                            && monthPay > 0) {
                        base = monthPay;
                        note = " (신고 금액 없어 이번 달 과세 급여)";
                    }
                    if (base == null) {
                        warnings.add(new PayCalcEngine.Warning(null, "INSURANCE_BASE_MISSING",
                                kind.label() + " 신고 기준 금액이 없어 계산하지 않았어요"));
                        return null;
                    }
                    return new InsuranceBase(base, note);
                });
                if (p == null) {
                    continue;
                }
                out.add(new PayCalcStore.InsuranceRow(t.empId(), code, p.baseApplied(), p.employee(), settle,
                        p.employee() + settle, p.employer(), p.exempt(), p.basis()));
                if (kind == SocialInsuranceCalculator.Kind.EMPLOYMENT && stabilityKey == null && !p.exempt()
                        && p.baseApplied() > 0) {
                    // 고용안정·직업능력개발 보험료는 사업주만 낸다: 구간이 없어도 근로자 공제는 맞으므로 경고가 아니라 확인 사항
                    warnings.add(new PayCalcEngine.Warning(null, "STABILITY_TIER_MISSING", "고용보험 회사 부담에 고용안정·"
                            + "직업능력개발 보험료가 빠졌어요(회사 설정 › 급여 › 고용안정·직업능력개발 보험료 구간을 고르면 더해져요)"));
                }
            } catch (SocialInsuranceCalculator.MissingRateException e) {
                warnings.add(new PayCalcEngine.Warning(null, "INSURANCE_RATE_MISSING", kind.label() + ": " + month
                        + " 법령 기준값이 없어 계산하지 않았어요(" + keyName.apply(e.key()) + ")"));
            }
        }
        if (!noInfo.isEmpty()) {
            warnings.add(new PayCalcEngine.Warning(null, "INSURANCE_INFO_MISSING",
                    String.join("·", noInfo) + " 자격 이력이 없어 계산하지 않았어요(사원 급여 정보에서 취득을 넣어 주세요)"));
        }
        if (t.retireDate() != null && !t.retireDate().isAfter(month.atEndOfMonth())
                && rows.stream().noneMatch(i -> "LOST".equals(i.status()))) {
            warnings.add(new PayCalcEngine.Warning(null, "INSURANCE_LOSS_MISSING",
                    "퇴직자인데 4대보험 상실 이력이 없어요. 상실을 넣은 뒤 다시 계산해 주세요"));
        }
        return out;
    }

    /**
     * 고용보험 신고 이력이 없으면 입사일 취득(금액 없음 — 그 달 과세 급여를 쓴다)으로 채운 이력. 퇴직자는 퇴직 다음 날 상실.
     * 적용 제외·상실을 포함해 고용보험 행이 하나라도 있으면 그대로 둔다. 연령·소정근로시간 적용 제외는 계산기가 판단한다.
     */
    static List<Insurance> withDefaultEmployment(Target t, List<Insurance> rows, Long monthPay) {
        if (monthPay == null || monthPay <= 0 || t.hireDate() == null || rows.stream().anyMatch(i -> "EMPLOYMENT".equals(i.insurance()))) {
            return rows;
        }
        List<Insurance> out = new ArrayList<>(rows);
        out.add(new Insurance(0L, t.empId(), "EMPLOYMENT", "ACQUIRED", null, t.hireDate(), t.hireDate(), null,
                "신고 이력 없음 — 입사일 취득으로 계산"));
        if (t.retireDate() != null) {
            LocalDate loss = t.retireDate().plusDays(1);
            out.add(new Insurance(0L, t.empId(), "EMPLOYMENT", "LOST", null, loss, loss, null, "퇴직 다음 날 상실"));
        }
        return out;
    }

    /** 고지 금액으로 공제할 때의 보험 순서(결과 행 순서). */
    static final List<String> NOTICE_KINDS = List.of("NATIONAL_PENSION", "HEALTH", "LONG_TERM_CARE", "EMPLOYMENT",
            "INDUSTRIAL_ACCIDENT");

    /**
     * 공단 고지 금액 공제(회사 설정 PAY_INSURANCE_NOTICE_MODE = 1, 2026-12-27). 귀속월에 올린 보험별 고지 금액을 그대로 근로자 공제·
     * 사업주 부담으로 쓴다(기준 금액·요율 계산 없음). 원장 정산 금액(*_SETTLE)은 따로 더한다. 그 사원의 고지 금액이 하나도 없으면
     * 공제하지 않고 경고한다(0 원으로 계산했다고 보이지 않게).
     */
    static List<PayCalcStore.InsuranceRow> noticeRows(Target t, YearMonth month, Map<String, long[]> notice,
            Map<String, List<Ledger>> ledger, List<PayCalcEngine.Warning> warnings) {
        List<PayCalcStore.InsuranceRow> out = new ArrayList<>();
        for (String code : NOTICE_KINDS) {
            long settle = ledger.getOrDefault(code + "_SETTLE", List.of()).stream().map(Ledger::amount)
                    .filter(Objects::nonNull).mapToLong(Long::longValue).sum();
            long[] n = notice.get(code);
            if (n == null) {
                if (settle != 0) {
                    out.add(new PayCalcStore.InsuranceRow(t.empId(), code, 0, 0, settle, settle, 0, false, LEDGER_ONLY));
                }
                continue;
            }
            out.add(new PayCalcStore.InsuranceRow(t.empId(), code, 0, n[0], settle, n[0] + settle, n[1], false,
                    "공단 고지 금액(" + month + ")"));
        }
        if (notice.isEmpty()) {
            warnings.add(new PayCalcEngine.Warning(null, "INSURANCE_NOTICE_MISSING", month
                    + " 공단 고지 금액이 없어 4대보험을 공제하지 않았어요(4대보험 관리 › 고지 금액에서 올려 주세요)"));
        }
        return out;
    }

    /**
     * 산재보험 결과 행(사업주 부담만). 자격은 산재보험 신고 이력, 없으면 고용보험 취득·상실 이력(같은 근로복지공단 신고·같은 월평균보수)을
     * 쓴다 — 고용보험 적용 제외는 산재에 옮기지 않는다. 자격 이력이 없으면 행·경고 없음(다른 보험 경고가 이미 알린다).
     */
    static PayCalcStore.InsuranceRow accident(Target t, YearMonth month, List<Insurance> rows, InsuranceProfile profile,
            AccidentRateStore.Row rate, Map<String, List<Ledger>> ledger, Function<String, Optional<BigDecimal>> rates,
            List<PayCalcEngine.Warning> warnings) {
        return accident(t, month, rows, profile, rate, ledger, rates, null, warnings);
    }

    /**
     * 산재보험은 사업주만 부담해 사원 지급액에 영향이 없으므로 사업장 요율·기준값·보수가 없으면 경고 없이 행을 만들지 않는다
     * (2026-12-27). 신고 금액이 없으면 그 달 과세 급여(monthPay)를 보수로 쓴다.
     */
    static PayCalcStore.InsuranceRow accident(Target t, YearMonth month, List<Insurance> rows, InsuranceProfile profile,
            AccidentRateStore.Row rate, Map<String, List<Ledger>> ledger, Function<String, Optional<BigDecimal>> rates,
            Long monthPay, List<PayCalcEngine.Warning> warnings) {
        rows = withDefaultEmployment(t, rows, monthPay);
        final String code = "INDUSTRIAL_ACCIDENT";
        long settle = ledger.getOrDefault(code + "_SETTLE", List.of()).stream().map(Ledger::amount)
                .filter(Objects::nonNull).mapToLong(Long::longValue).sum();
        List<Insurance> own = rows.stream().filter(i -> code.equals(i.insurance())).toList();
        if (own.stream().noneMatch(i -> !i.eventDate().isAfter(month.atEndOfMonth()))) {
            own = rows.stream().filter(i -> "EMPLOYMENT".equals(i.insurance()) && !"EXEMPT".equals(i.status())).toList();
        }
        var periods = insurancePeriods(own, month);
        if (periods.isEmpty()) {
            return null;
        }
        InsuranceStatus latest = periods.get(periods.size() - 1);
        if (latest.exempt()) {
            return new PayCalcStore.InsuranceRow(t.empId(), code, 0, 0, settle, settle, 0, true, "적용 제외 신고(사원 급여 정보)");
        }
        if (latest.loss() != null && latest.loss().isBefore(month.atDay(1))) {
            return settle == 0 ? null
                    : new PayCalcStore.InsuranceRow(t.empId(), code, 0, 0, settle, settle, 0, false, "자격 상실 후 정산");
        }
        if (rate == null) {
            return null;
        }
        try {
            // 같은 달 재취득해도 첫 부과 대상 기간의 보수를 쓰고 월 정산은 한 번만 반영한다.
            for (InsuranceStatus period : periods) {
                Long base = period.base() != null ? period.base() : monthPay != null && monthPay > 0 ? monthPay : null;
                if (base == null) {
                    continue;
                }
                var person = new SocialInsuranceCalculator.Person(base, period.acquire(), period.loss(),
                        profile == null ? null : profile.birthDate(), null,
                        profile == null ? null : profile.weeklyContractMinutes());
                var p = SocialInsuranceCalculator.accident(month, person, rate.totalRate(),
                        rate.siteName() + " " + rate.industryName(), rates);
                if (p.charged() || (period == latest && settle != 0)) {
                    return new PayCalcStore.InsuranceRow(t.empId(), code, p.baseApplied(), 0, settle, settle,
                            p.employer(), false, p.basis());
                }
            }
            return null;
        } catch (SocialInsuranceCalculator.MissingRateException e) {
            return null;
        }
    }

    /**
     * 사원 한 명의 공제 항목. 금액 = 그 달 원장 금액 합(수기·업로드·소급 조정, 음수 가능) + 사원 고정 공제(귀속월 말일 유효분, 일할 없음).
     * 지난달 이전 퇴직자 정산(carry)에는 고정 공제를 넣지 않는다. 0원이면 줄을 만들지 않는다.
     */
    static List<PayCalcStore.DeductRow> deductions(long empId, List<PayItemStore.Row> deductItems,
            Map<String, List<Ledger>> ledger, Map<String, Long> fixedAmounts) {
        return deductions(empId, deductItems, ledger, fixedAmounts, Map.of(), new ArrayList<>());
    }

    /**
     * 계산식 공제(2026-12-28, 비율 공제 등): 계산 방식이 계산식인 공제 항목은 식 값이 금액이다. 식은 지급 항목 금액(ITEM_코드, 이번 계산의
     * 실제 지급액)과 그 달 원장 값(INPUT_코드)을 읽는다. 원 단위 처리는 식에 floor·round 로 적는다(지급 식과 같은 규칙). 식을 계산하지
     * 못하거나 음수면 그 항목만 빼고 경고한다. 지급 항목이 없어 ITEM_ 값이 없으면 0으로 본다(그 달 지급하지 않은 항목).
     */
    static List<PayCalcStore.DeductRow> deductions(long empId, List<PayItemStore.Row> deductItems,
            Map<String, List<Ledger>> ledger, Map<String, Long> fixedAmounts, Map<String, Long> payAmounts,
            List<PayCalcEngine.Warning> warnings) {
        return deductions(empId, deductItems, ledger, fixedAmounts, payAmounts, warnings, Map.of());
    }

    static List<PayCalcStore.DeductRow> deductions(long empId, List<PayItemStore.Row> deductItems,
            Map<String, List<Ledger>> ledger, Map<String, Long> fixedAmounts, Map<String, Long> payAmounts,
            List<PayCalcEngine.Warning> warnings, Map<String, PayItemRules.Decision> decisions) {
        List<PayCalcStore.DeductRow> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (PayItemStore.Row item : deductItems) {
            if (!seen.add(item.itemCode())) {
                continue;
            }
            var decision = decisions.get(item.itemCode());
            if (decision != null) {
                if (decision.excluded()) {
                    warnings.add(new PayCalcEngine.Warning(item.itemCode(), "ITEM_EXCLUDED", item.itemName() + " · " + decision.basis()));
                } else {
                    out.add(new PayCalcStore.DeductRow(empId, item.itemCode(), item.itemName(), decision.amount(),
                            decision.basis(), List.of()));
                }
                continue;
            }
            if (PayCalcEngine.CalcMethod.FORMULA.name().equals(item.calcMethod())) {
                formulaDeduction(empId, item, ledger, payAmounts, warnings, decisions).ifPresent(out::add);
                continue;
            }
            List<Ledger> rows = ledger.getOrDefault(item.itemCode(), List.of());
            long fromLedger = rows.stream().map(Ledger::amount).filter(Objects::nonNull).mapToLong(Long::longValue).sum();
            Long fixed = fixedAmounts.get(item.itemCode());
            long amount = fromLedger + (fixed == null ? 0 : fixed);
            if (amount == 0) {
                continue;
            }
            List<String> basis = new ArrayList<>();
            if (!rows.isEmpty()) {
                basis.add("원장 " + rows.size() + "건 합계 " + fromLedger + "원");
            }
            if (fixed != null) {
                basis.add("사원 고정 공제 " + fixed + "원");
            }
            out.add(new PayCalcStore.DeductRow(empId, item.itemCode(), item.itemName(), amount, String.join(" + ", basis),
                    rows.stream().map(Ledger::inputId).toList()));
        }
        return out;
    }

    private static Optional<PayCalcStore.DeductRow> formulaDeduction(long empId, PayItemStore.Row item,
            Map<String, List<Ledger>> ledger, Map<String, Long> payAmounts, List<PayCalcEngine.Warning> warnings,
            Map<String, PayItemRules.Decision> decisions) {
        try {
            Formula f = Formula.compile(item.formula(), FormulaVariable.Unit.WON);
            PayCalcEngine.warnExcluded(item.itemCode(), f, decisions, warnings);
            FormulaVariableProvider pay = new FormulaVariableProvider() {
                @Override
                public FormulaVariable.Source source() {
                    return FormulaVariable.Source.PAYROLL_ITEM;
                }

                @Override
                public Optional<BigDecimal> value(String name) {
                    if (!name.startsWith(FormulaVariable.ITEM_PREFIX)) {
                        return Optional.empty();
                    }
                    Long v = payAmounts.get(name.substring(FormulaVariable.ITEM_PREFIX.length()));
                    return Optional.of(v == null ? BigDecimal.ZERO : BigDecimal.valueOf(v));
                }
            };
            FormulaVariableProvider input = new FormulaVariableProvider() {
                @Override
                public FormulaVariable.Source source() {
                    return FormulaVariable.Source.PAYROLL_INPUT;
                }

                @Override
                public Optional<BigDecimal> value(String name) {
                    if (!name.startsWith(FormulaVariable.INPUT_PREFIX)) {
                        return Optional.empty();
                    }
                    String ref = name.substring(FormulaVariable.INPUT_PREFIX.length());
                    if (PayCalcEngine.excluded(decisions, ref)) return Optional.of(BigDecimal.ZERO);
                    List<Ledger> rows = ledger.getOrDefault(ref, List.of());
                    if (rows.isEmpty()) {
                        return Optional.empty();
                    }
                    BigDecimal sum = BigDecimal.ZERO;
                    for (Ledger r : rows) {
                        if (r.amount() != null) {
                            sum = sum.add(BigDecimal.valueOf(r.amount()));
                        } else if (r.quantity() != null) {
                            sum = sum.add(r.quantityDen() <= 1 ? BigDecimal.valueOf(r.quantity())
                                    : BigDecimal.valueOf(r.quantity()).divide(BigDecimal.valueOf(r.quantityDen()), 12,
                                            RoundingMode.HALF_UP));
                        }
                    }
                    return Optional.of(sum);
                }
            };
            FormulaResult r = f.evaluate(FormulaVariables.of(List.of(pay, input)));
            BigDecimal value = r.value();
            if (value.stripTrailingZeros().scale() > 0) {
                warnings.add(new PayCalcEngine.Warning(item.itemCode(), "DEDUCT_FORMULA_FAILED", "공제 '" + item.itemName()
                        + "' 식 결과가 원 단위가 아니에요. 식에 floor(값, 0) 처럼 원 단위 처리를 적어 주세요"));
                return Optional.empty();
            }
            long amount = value.longValueExact();
            if (amount < 0) {
                warnings.add(new PayCalcEngine.Warning(item.itemCode(), "DEDUCT_FORMULA_FAILED",
                        "공제 '" + item.itemName() + "' 식 결과가 음수라 넣지 않았어요"));
                return Optional.empty();
            }
            if (amount == 0) {
                return Optional.empty();
            }
            StringBuilder basis = new StringBuilder(f.source());
            if (!r.variables().isEmpty()) {
                basis.append(" (");
                r.variables().forEach((k, v) -> basis.append(k).append('=').append(v.stripTrailingZeros().toPlainString())
                        .append(", "));
                basis.setLength(basis.length() - 2);
                basis.append(')');
            }
            return Optional.of(new PayCalcStore.DeductRow(empId, item.itemCode(), item.itemName(), amount, basis.toString(),
                    List.of()));
        } catch (FormulaException | ArithmeticException e) {
            warnings.add(new PayCalcEngine.Warning(item.itemCode(), "DEDUCT_FORMULA_FAILED",
                    "공제 '" + item.itemName() + "' 계산식을 계산하지 못했어요: " + e.getMessage()));
            return Optional.empty();
        }
    }

    private ResultView view(String enterCd, Run run) {
        List<ResultRow> rows = store.results(enterCd, run.runId());
        // 경고에 항목 코드 대신 이름을 보이려고(2026-12-28). 같은 코드의 버전이 여럿이면 적용 시작일이 가장 늦은 이름.
        Map<String, String> itemNames = new HashMap<>();
        items.list(enterCd).stream().sorted(Comparator.comparing(PayItemStore.Row::effectiveFrom))
                .forEach(v -> itemNames.put(v.itemCode(), v.itemName()));
        Map<Long, List<LineView>> lines = new LinkedHashMap<>();
        for (ItemRow i : store.items(enterCd, run.runId())) {
            lines.computeIfAbsent(i.empId(), k -> new ArrayList<>()).add(new LineView(i.itemCode(), i.itemName(),
                    i.amount(), i.quantity(), i.taxable(), i.nontax(), i.nontaxKind(), i.basisText()));
        }
        Map<Long, List<WarningView>> warns = new LinkedHashMap<>();
        for (WarningRow w : store.warnings(enterCd, run.runId())) {
            warns.computeIfAbsent(w.empId(), k -> new ArrayList<>())
                    .add(new WarningView(w.itemCode(), w.warnCode(), w.message(), PayCalcEngine.isNote(w.warnCode()),
                            w.itemCode() == null ? null : itemNames.get(w.itemCode())));
        }
        Map<Long, List<InsuranceView>> ins = new LinkedHashMap<>();
        for (PayCalcStore.InsuranceRow i : store.insurances(enterCd, run.runId())) {
            ins.computeIfAbsent(i.empId(), k -> new ArrayList<>()).add(new InsuranceView(i.insurance(),
                    i.baseApplied(), i.premium(), i.settleAmount(), i.employeeAmount(), i.employerAmount(), i.exempt(),
                    i.basisText()));
        }
        Map<Long, List<DeductView>> deducts = new LinkedHashMap<>();
        for (PayCalcStore.DeductRow d : store.deductions(enterCd, run.runId())) {
            deducts.computeIfAbsent(d.empId(), k -> new ArrayList<>())
                    .add(new DeductView(d.itemCode(), d.itemName(), d.amount(), d.basisText()));
        }
        var carryBalances = store.carryBalances(enterCd, run.runId());
        List<EmpResult> out = new ArrayList<>();
        int warnCount = 0;
        int noteCount = (int) warns.values().stream().flatMap(List::stream).filter(WarningView::note).count();
        for (ResultRow r : rows) {
            warnCount += r.warningCount();
            out.add(new EmpResult(r.empId(), r.gross(), r.taxable(), r.nontax(), r.incomeTax(), r.localTax(),
                    r.taxBasis(), lines.getOrDefault(r.empId(), List.of()), warns.getOrDefault(r.empId(), List.of()),
                    ins.getOrDefault(r.empId(), List.of()), deducts.getOrDefault(r.empId(), List.of()),
                    carryBalances.getOrDefault(r.empId(), 0L)));
        }
        ResultRow head = rows.isEmpty() ? null : rows.get(0);
        return new ResultView(run.runId(), run.stage(), head == null ? null : head.calcVersion(),
                head == null ? null : head.calculatedAt(), head == null ? null : head.calculatedBy(), rows.size(),
                warnCount, out, noteCount);
    }
}
