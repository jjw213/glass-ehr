package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayCalcService.InsuranceStatus;
import com.glassehr.payroll.PayEmpInfoStore.ContractWage;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import com.glassehr.payroll.PayEmpInfoStore.FixedItem;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import com.glassehr.payroll.PayEmpInfoStore.InsuranceProfile;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingMissingException;
import com.glassehr.tenant.EnterSettingService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.LongUnaryOperator;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연봉 구성·계약 이력과 인상 시뮬레이션(#514). 급여표 따름 이력은 구간별 급여표 금액을 쓴다.
 * <ul>
 *   <li>연봉 구성: 임금 이력과 사원별 고정 수당 이력이 바뀐 날마다 기본연봉·고정수당(월)·연 환산 합계를 보여 준다. 월 환산은 설계 D3 ①
 *       (연봉 ÷ 12, 원 미만 절사, {@link PayCalcService#annualToMonthly}) — 급여 계산과 같은 식.</li>
 *   <li>근로계약은 연결만: 계약 임금은 참고로 읽어 보여 주고(PayEmpInfoStore.contractWages) 급여 쪽에 따로 저장하지 않는다.</li>
 *   <li>시뮬레이션은 저장하지 않는다. 대상·인상률·금액으로 적용일 전날 임금 대비 인상액과 인건비(회사 부담 4대보험 포함) 증감을 계산한다.
 *       승인(apply)하면 같은 요청을 다시 계산해 미리보기의 사원별 결과와 합계가 같을 때만 사원 임금 이력에 새 행으로 넣는다(앞 이력 자동 닫기는
 *       PayEmpInfoService 규칙 그대로).</li>
 *   <li>회사 부담 보험료는 추정치다: 인상 전후 월 환산 임금(기본 + 고정수당)을 기준 금액으로, 적용일이 속한 달의 법령 기준값(legal_rate)과
 *       사원의 자격 이력으로 {@link SocialInsuranceCalculator}가 계산한다. 산재보험(사업장별 요율)과 퇴직급여는 넣지 않는다.</li>
 * </ul>
 * 인상률·맺음은 회사 임금 정함이라 법정 수치·산식이 없다(급여표 일괄 인상과 같은 {@link PaySalaryTableService#raiser}).
 */
@Service
public class PaySalaryRaiseService {

    private static final long MONTHS = 12;
    private static final int REASON_MAX = 200;
    private static final Set<String> RAISABLE = Set.of("ANNUAL", "MONTHLY");
    /** 고용안정·직업능력개발 사업주 요율 키(법인 설정 PAY_EI_STABILITY_TIER 1~4). PayCalcService 와 같은 순서. */
    private static final List<String> STABILITY_KEYS = List.of("EMPLOYMENT_STABILITY_EMPLOYER_RATE_LT150",
            "EMPLOYMENT_STABILITY_EMPLOYER_RATE_PRIORITY_GE150", "EMPLOYMENT_STABILITY_EMPLOYER_RATE_150_999",
            "EMPLOYMENT_STABILITY_EMPLOYER_RATE_GE1000_PUBLIC");
    static final String SOURCE_REF = "RAISE_SIM";

    /** 사원별 인상(율·금액을 비우면 요청 기본값). */
    public record Target(long empId, String mode, BigDecimal value) {
    }

    /** 승인 때 미리보기의 인상 후 합계와 사원별 결과 토큰을 함께 확인한다. */
    public record SimRequest(LocalDate effectiveFrom, List<Target> targets, String mode, BigDecimal value, Long unit,
            String rounding, String reason, Long expectedAfterTotal, String previewToken) {
    }

    /** 금액은 모두 원. *Annual 은 연 환산(기본 + 고정수당×12), employer*·labor* 는 연 환산 회사 부담·인건비. */
    public record Row(long empId, String empNo, String empName, String wageType, long beforeAmount, long afterAmount,
            long fixedMonthly, long beforeAnnual, long afterAnnual, long annualIncrease, BigDecimal increaseRate,
            long employerBefore, long employerAfter, long laborBefore, long laborAfter) {
    }

    public record Totals(int count, long beforeAnnual, long afterAnnual, long annualIncrease, long employerBefore,
            long employerAfter, long laborBefore, long laborAfter, long laborIncrease) {
    }

    public record Skipped(long empId, String empNo, String empName, String reason) {
    }

    public record Simulation(LocalDate effectiveFrom, List<Row> rows, Totals totals, List<Skipped> skipped,
            List<String> warnings, String previewToken) {
    }

    public record Applied(int count, List<Long> wageIds) {
    }

    public record FixedPart(String itemCode, long amount) {
    }

    /** 연봉 구성 한 구간. 임금 이력이 없으면 wageType·wageAmount 는 null, baseAnnual 0. */
    public record CompositionPoint(LocalDate from, LocalDate to, String wageType, Long wageAmount, long baseAnnual,
            long baseMonthly, long fixedMonthly, long annualTotal, long monthlyTotal, List<FixedPart> fixed,
            String reason, String sourceRef) {
    }

    public record Composition(long empId, String empNo, String empName, List<CompositionPoint> history,
            List<ContractWage> contracts) {
    }

    private final PayEmpInfoStore store;
    private final PayItemStore items;
    private final PaySalaryTableStore salaryTables;
    private final PayEmpInfoService empInfo;
    private final LegalRateService legalRates;
    private final EnterSettingService settings;

    public PaySalaryRaiseService(PayEmpInfoStore store, PayEmpInfoService empInfo, LegalRateService legalRates,
            EnterSettingService settings, PayItemStore items, PaySalaryTableStore salaryTables) {
        this.items = items;
        this.salaryTables = salaryTables;
        this.store = store;
        this.empInfo = empInfo;
        this.legalRates = legalRates;
        this.settings = settings;
    }

    // ---- 연봉 구성 ----

    public Composition composition(AuthUser user, long empId) {
        String enterCd = user.enterCd();
        Emp emp = store.employee(enterCd, empId).orElseThrow(() -> PayrollInputException.notFound("사원이 없어요"));
        List<Wage> wages = store.wages(enterCd, empId);
        List<FixedItem> fixed = fixedPayments(enterCd, empId);
        return new Composition(empId, emp.empNo(), emp.empName(), history(enterCd, wages, fixed),
                store.contractWages(enterCd, empId));
    }

    /** 고정 등록과 사용 중인 FIXED 지급 항목 버전의 공통 기간만 남긴다. 공제는 구성 구간도 나누지 않는다. */
    private List<FixedItem> fixedPayments(String enterCd, Long empId) {
        var payments = items.list(enterCd).stream()
                .filter(r -> r.use() && PayItemService.PAY.equals(r.itemKind())
                        && PayCalcEngine.CalcMethod.FIXED.name().equals(r.calcMethod()))
                .collect(Collectors.groupingBy(PayItemStore.Row::itemCode));
        List<FixedItem> result = new ArrayList<>();
        for (FixedItem f : store.fixedItems(enterCd, empId)) {
            for (var item : payments.getOrDefault(f.itemCode(), List.of())) {
                LocalDate start = f.effectiveFrom().isAfter(item.effectiveFrom()) ? f.effectiveFrom() : item.effectiveFrom();
                LocalDate end = f.effectiveTo();
                if (end == null || (item.effectiveTo() != null && item.effectiveTo().isBefore(end))) end = item.effectiveTo();
                if (end == null || !end.isBefore(start)) {
                    result.add(new FixedItem(f.id(), f.empId(), f.itemCode(), f.amount(), start, end));
                }
            }
        }
        return result;
    }

    /** 임금·급여표·고정 수당 시작일과 끝 다음 날마다 나눈 구간(최근이 앞). 아무 이력도 없는 구간은 뺀다. */
    private List<CompositionPoint> history(String enterCd, List<Wage> wages, List<FixedItem> fixed) {
        TreeSet<LocalDate> cuts = new TreeSet<>();
        for (Wage w : wages) {
            cuts.add(w.effectiveFrom());
            if (w.effectiveTo() != null) cuts.add(w.effectiveTo().plusDays(1));
        }
        List<Wage> followers = wages.stream().filter(Wage::followTable).toList();
        if (!followers.isEmpty()) {
            for (var version : salaryTables.versions(enterCd)) {
                if (followers.stream().anyMatch(w -> w.covers(version.effectiveFrom()))) cuts.add(version.effectiveFrom());
                if (version.effectiveTo() != null && followers.stream().anyMatch(w -> w.covers(version.effectiveTo()))) {
                    cuts.add(version.effectiveTo().plusDays(1));
                }
            }
        }
        for (FixedItem f : fixed) {
            cuts.add(f.effectiveFrom());
            if (f.effectiveTo() != null) cuts.add(f.effectiveTo().plusDays(1));
        }
        List<CompositionPoint> out = new ArrayList<>();
        List<LocalDate> days = new ArrayList<>(cuts);
        for (int i = 0; i < days.size(); i++) {
            LocalDate from = days.get(i);
            LocalDate to = i + 1 < days.size() ? days.get(i + 1).minusDays(1) : null;
            Optional<Wage> w = wages.stream().filter(x -> x.covers(from)).findFirst();
            w = PayCalcService.applySalaryTable(w, from,
                    (x, day) -> salaryTables.amountOn(enterCd, x.jobGradeCode(), x.step(), day), new ArrayList<>());
            List<FixedPart> parts = fixed.stream().filter(x -> x.covers(from))
                    .sorted(Comparator.comparing(FixedItem::itemCode))
                    .map(x -> new FixedPart(x.itemCode(), x.amount())).toList();
            if (w.isEmpty() && parts.isEmpty()) continue;
            long fixedMonthly = parts.stream().mapToLong(FixedPart::amount).reduce(0L, Math::addExact);
            long baseAnnual = w.map(PaySalaryRaiseService::annualOf).orElse(0L);
            long baseMonthly = w.map(PaySalaryRaiseService::monthlyOf).orElse(0L);
            out.add(new CompositionPoint(from, to, w.map(Wage::wageType).orElse(null), w.map(Wage::amount).orElse(null),
                    baseAnnual, baseMonthly, fixedMonthly, Math.addExact(baseAnnual, Math.multiplyExact(fixedMonthly, MONTHS)),
                    Math.addExact(baseMonthly, fixedMonthly), parts, w.map(Wage::reason).orElse(null),
                    w.map(Wage::sourceRef).orElse(null)));
        }
        java.util.Collections.reverse(out);
        return out;
    }

    /** 연 환산 기본 임금: 연봉은 그대로, 월급은 ×12. 일급·시급은 근로일·시간을 알아야 해 0(환산하지 않음). */
    static long annualOf(Wage w) {
        return switch (w.wageType()) {
            case "ANNUAL" -> w.amount();
            case "MONTHLY" -> Math.multiplyExact(w.amount(), MONTHS);
            default -> 0L;
        };
    }

    /** 월 기본 임금: 월급은 그대로, 연봉은 설계 D3 ①(÷12, 원 미만 절사). */
    static long monthlyOf(Wage w) {
        return switch (w.wageType()) {
            case "ANNUAL" -> PayCalcService.annualToMonthly(w.amount());
            case "MONTHLY" -> w.amount();
            default -> 0L;
        };
    }

    // ---- 시뮬레이션 ----

    public Simulation simulate(AuthUser user, SimRequest req) {
        return plan(user.enterCd(), req, false);
    }

    /** 승인한 안만 임금 이력에 넣는다. 사원별 결과나 합계가 바뀌면 409. */
    @Transactional
    public Applied apply(AuthUser user, SimRequest req) {
        String reason = reason(req.reason());
        if (req.expectedAfterTotal() == null) {
            throw PayrollInputException.badRequest("미리보기를 먼저 확인해 주세요");
        }
        Simulation plan = plan(user.enterCd(), req, true);
        if (plan.totals().afterAnnual() != req.expectedAfterTotal() || !plan.previewToken().equals(req.previewToken())) {
            throw PayrollInputException.conflict("미리보기 뒤에 임금 이력이 바뀌었어요. 다시 미리보기 해 주세요");
        }
        if (plan.rows().isEmpty()) {
            throw PayrollInputException.badRequest("반영할 대상 사원이 없어요");
        }
        List<Long> ids = new ArrayList<>();
        for (Row r : plan.rows()) {
            var wr = new PayEmpInfoService.WageRequest(r.wageType(), r.afterAmount(), req.effectiveFrom(), null, reason,
                    SOURCE_REF);
            ids.add(empInfo.createWage(user.enterCd(), user.loginId(), r.empId(), wr).id());
        }
        return new Applied(ids.size(), ids);
    }

    private static String reason(String raw) {
        String r = raw == null ? "" : raw.strip();
        if (r.isEmpty()) {
            return "연봉 인상";
        }
        if (r.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("변경 사유는 " + REASON_MAX + "자 이내로 넣어 주세요");
        }
        return r;
    }

    private Simulation plan(String enterCd, SimRequest req, boolean forApproval) {
        if (req == null || req.effectiveFrom() == null) {
            throw PayrollInputException.badRequest("적용 시작일을 넣어 주세요");
        }
        LocalDate from = req.effectiveFrom();
        LocalDate prev = from.minusDays(1);
        Map<Long, Emp> emps = new LinkedHashMap<>();
        if (req.targets() == null || req.targets().isEmpty()) {
            for (Emp e : store.employeesOn(enterCd, from)) emps.put(e.empId(), e);
        } else {
            for (Target t : req.targets()) {
                if (t == null) throw PayrollInputException.badRequest("대상 사원을 확인해 주세요");
                if (emps.containsKey(t.empId())) throw PayrollInputException.badRequest("같은 사원이 두 번 있어요");
                emps.put(t.empId(), store.employee(enterCd, t.empId())
                        .orElseThrow(() -> PayrollInputException.notFound("사원이 없어요")));
            }
        }
        Map<Long, Target> overrides = req.targets() == null ? Map.of()
                : req.targets().stream().collect(Collectors.toMap(Target::empId, t -> t));
        // 요청 기본 방식: 사원별 값이 모두 있으면 기본값이 없어도 된다.
        LongUnaryOperator base = req.value() == null ? null
                : PaySalaryTableService.raiser(req.mode(), req.value(), req.unit(), req.rounding());

        if (forApproval) {
            // 법인 → 사원 ID 순으로 모두 잠근 뒤 기준 임금을 읽고, 승인 트랜잭션이 끝날 때까지 유지한다.
            emps.keySet().stream().sorted().forEach(id -> empInfo.lockForCreate(enterCd, id));
        }
        Map<Long, List<Wage>> wages = store.wages(enterCd, null).stream().collect(Collectors.groupingBy(Wage::empId));
        Map<Long, List<FixedItem>> fixed = fixedPayments(enterCd, null).stream()
                .collect(Collectors.groupingBy(FixedItem::empId));
        Employer employer = new Employer(enterCd, from);

        List<Row> rows = new ArrayList<>();
        List<Skipped> skipped = new ArrayList<>();
        StringBuilder preview = new StringBuilder(enterCd).append('|').append(from);
        for (Emp e : emps.values()) {
            List<Wage> own = wages.getOrDefault(e.empId(), List.of());
            Optional<Wage> cur = own.stream().filter(w -> w.covers(prev)).findFirst();
            String skip = null;
            if (own.stream().anyMatch(w -> !w.effectiveFrom().isBefore(from))) {
                skip = "적용 시작일 이후 임금 이력이 이미 있어요";
            } else if (cur.isEmpty()) {
                skip = "적용 시작일 전날 임금 이력이 없어요";
            } else if (cur.get().followTable()) {
                skip = "급여표 따름 사원이에요 — 급여표 일괄 인상으로 바꿔 주세요";
            } else if (!RAISABLE.contains(cur.get().wageType())) {
                skip = "일급·시급은 연 환산할 수 없어 시뮬레이션 대상이 아니에요";
            }
            if (skip != null) {
                if (overrides.containsKey(e.empId()) || cur.isPresent()) {
                    skipped.add(new Skipped(e.empId(), e.empNo(), e.empName(), skip));
                }
                continue;
            }
            Target t = overrides.get(e.empId());
            LongUnaryOperator f = t != null && t.value() != null
                    ? PaySalaryTableService.raiser(t.mode() == null ? req.mode() : t.mode(), t.value(), req.unit(),
                            req.rounding())
                    : base;
            if (f == null) {
                throw PayrollInputException.badRequest("인상률이나 인상 금액을 넣어 주세요");
            }
            Wage before = cur.get();
            Wage after = before.withAmount(f.applyAsLong(before.amount()));
            long fixedMonthly = fixed.getOrDefault(e.empId(), List.of()).stream().filter(x -> x.covers(from))
                    .mapToLong(FixedItem::amount).reduce(0L, Math::addExact);
            long beforeAnnual = Math.addExact(annualOf(before), Math.multiplyExact(fixedMonthly, MONTHS));
            long afterAnnual = Math.addExact(annualOf(after), Math.multiplyExact(fixedMonthly, MONTHS));
            long erBefore = Math.multiplyExact(employer.monthly(e.empId(), Math.addExact(monthlyOf(before), fixedMonthly)), MONTHS);
            long erAfter = Math.multiplyExact(employer.monthly(e.empId(), Math.addExact(monthlyOf(after), fixedMonthly)), MONTHS);
            long increase = afterAnnual - beforeAnnual;
            BigDecimal rate = beforeAnnual == 0 ? null
                    : BigDecimal.valueOf(increase).multiply(BigDecimal.valueOf(100))
                            .divide(BigDecimal.valueOf(beforeAnnual), 2, RoundingMode.HALF_UP);
            // 사원별 원본 이력과 결과를 함께 비교한다. 합계가 같은 인상안도 구분한다.
            preview.append('|').append(e.empId()).append(':').append(before.id()).append(':').append(before.wageType())
                    .append(':').append(before.amount()).append(':').append(after.amount()).append(':').append(fixedMonthly)
                    .append(':').append(erBefore).append(':').append(erAfter);
            rows.add(new Row(e.empId(), e.empNo(), e.empName(), before.wageType(), before.amount(), after.amount(),
                    fixedMonthly, beforeAnnual, afterAnnual, increase, rate, erBefore, erAfter,
                    Math.addExact(beforeAnnual, erBefore), Math.addExact(afterAnnual, erAfter)));
        }
        for (Skipped s : skipped) preview.append("|skip:").append(s.empId()).append(':').append(s.reason());
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(preview.toString().getBytes(StandardCharsets.UTF_8));
            return new Simulation(from, rows, totals(rows), skipped, new ArrayList<>(employer.warnings),
                    HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static Totals totals(List<Row> rows) {
        long b = 0, a = 0, eb = 0, ea = 0, lb = 0, la = 0;
        for (Row r : rows) {
            b = Math.addExact(b, r.beforeAnnual());
            a = Math.addExact(a, r.afterAnnual());
            eb = Math.addExact(eb, r.employerBefore());
            ea = Math.addExact(ea, r.employerAfter());
            lb = Math.addExact(lb, r.laborBefore());
            la = Math.addExact(la, r.laborAfter());
        }
        return new Totals(rows.size(), b, a, a - b, eb, ea, lb, la, la - lb);
    }

    /** 적용일이 속한 달 기준 회사 부담 4대보험료(월) 추정. 자격 이력이 없거나 적용 제외·상실이면 0. */
    private final class Employer {
        private final YearMonth month;
        private final Map<Long, List<Insurance>> rows;
        private final Map<Long, InsuranceProfile> profiles;
        private final Function<String, Optional<BigDecimal>> rates;
        private final String stabilityKey;
        private final Set<String> warnings = new LinkedHashSet<>();

        Employer(String enterCd, LocalDate day) {
            this.month = YearMonth.from(day);
            this.rows = store.insurances(enterCd, null).stream().collect(Collectors.groupingBy(Insurance::empId));
            this.profiles = store.insuranceProfiles(enterCd).stream()
                    .collect(Collectors.toMap(InsuranceProfile::empId, p -> p, (x, y) -> x));
            Map<String, Optional<BigDecimal>> cache = new HashMap<>();
            this.rates = key -> cache.computeIfAbsent(key,
                    k -> legalRates.findEffective(k, day).map(LegalRateRow::rateValue));
            Long tier;
            try {
                tier = (long) settings.value(enterCd, EnterSettingKey.PAY_EI_STABILITY_TIER, day);
            } catch (EnterSettingMissingException e) {
                tier = null;
            }
            this.stabilityKey = tier == null || tier < 1 || tier > STABILITY_KEYS.size() ? null
                    : STABILITY_KEYS.get(tier.intValue() - 1);
            if (stabilityKey == null) {
                warnings.add("고용안정·직업능력개발 보험료 구간이 없어 회사 부담에서 빠졌어요(회사 설정 › 급여)");
            }
        }

        long monthly(long empId, long monthlyPay) {
            List<Insurance> own = rows.getOrDefault(empId, List.of());
            List<Insurance> health = own.stream().filter(i -> "HEALTH".equals(i.insurance())).toList();
            InsuranceProfile profile = profiles.get(empId);
            long sum = 0;
            for (SocialInsuranceCalculator.Kind kind : SocialInsuranceCalculator.Kind.values()) {
                List<InsuranceStatus> periods = PayCalcService.coveragePeriods(kind.name(), month, own, health);
                if (periods.isEmpty()) continue;
                InsuranceStatus latest = periods.get(periods.size() - 1);
                if (latest.exempt() || (latest.loss() != null && latest.loss().isBefore(month.atDay(1)))) continue;
                try {
                    var premium = PayCalcService.monthlyPremium(kind, month, periods, profile, rates, stabilityKey,
                            period -> new PayCalcService.InsuranceBase(monthlyPay, ""));
                    sum = Math.addExact(sum, premium.employer());
                } catch (SocialInsuranceCalculator.MissingRateException e) {
                    warnings.add(kind.label() + " 법령 기준값(" + e.key() + ")이 없어 회사 부담에서 빠졌어요");
                }
            }
            return sum;
        }
    }
}
