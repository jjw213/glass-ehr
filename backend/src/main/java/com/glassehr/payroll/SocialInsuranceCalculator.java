package com.glassehr.payroll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Optional;
import java.util.function.Function;

/**
 * 4대보험 월 보험료(근로자 부담·사업주 부담, #418, 설계 4.1의 6단계). DB 를 모르는 순수 계산이다.
 * 요율·상하한·끝수 단위·적용 제외 기준·취득/상실월 규칙은 모두 legal_rate(seed/legal_rate_social_insurance.sql)에서
 * 귀속월 기준으로 읽는다. 필요한 키가 그 달에 없으면 {@link MissingRateException} — 지난 값으로 대신하지 않는다.
 * 키별 근거와 해석은 docs/legal-rate-seed-sources.md '#418 직장 사회보험'.
 */
public final class SocialInsuranceCalculator {

    private SocialInsuranceCalculator() {
    }

    /** 계산하는 보험(산재는 사업장 업종 요율이 필요해 여기 없다). */
    public enum Kind {
        NATIONAL_PENSION("국민연금"), HEALTH("건강보험"), LONG_TERM_CARE("장기요양보험"), EMPLOYMENT("고용보험");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * 사원 한 명·보험 하나의 입력. baseAmount 는 신고 기준 금액(국민연금 신고 소득월액, 건강·장기요양 보수월액,
     * 고용 월평균보수). 소정근로시간은 모르면 null(그 기준으로는 적용 제외를 판단하지 않는다).
     */
    public record Person(long baseAmount, LocalDate acquireDate, LocalDate lossDate, LocalDate birthDate,
            Integer monthlyContractMinutes, Integer weeklyContractMinutes) {
    }

    /** baseApplied 는 상하한·끝수 처리 뒤 적용 기준 금액, 그 달 부과하지 않으면 0. exempt 는 보험 전체 적용 제외일 때만. */
    public record Premium(Kind kind, long baseApplied, long employee, long employer, boolean exempt, String basis) {
    }

    /** 그 귀속월에 유효한 legal_rate 값이 없다. */
    /**
     * 법령 데이터(legal_rate_item)에 아직 항목이 없는 기준값의 화면 이름(2026-12-28: 경고에 코드 대신). 값이 아니라 이름만이다 —
     * 값은 근거를 확인한 법령 데이터 작업으로만 넣는다.
     */
    private static final java.util.Map<String, String> LABELS = java.util.Map.of(
            "EMPLOYMENT_PREMIUM_TRUNC_UNIT", "고용보험료 끝수 처리 단위",
            "EMPLOYMENT_LOSS_LOOKBACK_DAYS", "고용보험 상실월 부과 기준",
            "INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT", "산재보험료 끝수 처리 단위");

    static java.util.Set<String> supplementaryRateCodes() {
        return LABELS.keySet();
    }

    public static String label(String key) {
        return LABELS.getOrDefault(key, "법령 기준값");
    }

    public static final class MissingRateException extends RuntimeException {
        private final String key;

        public MissingRateException(String key) {
            super("4대보험 기준값이 없어요: " + key);
            this.key = key;
        }

        public String key() {
            return key;
        }
    }

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final int SCALE = 10;

    /**
     * @param rates 귀속월 기준 legal_rate 조회(키 → 값)
     * @param stabilityKey 고용안정·직업능력개발 사업주 요율 키(상시근로자 규모 구간, 고용보험만 사용)
     */
    public static Premium calculate(Kind kind, YearMonth month, Person p, Function<String, Optional<BigDecimal>> rates,
            String stabilityKey) {
        Rates r = new Rates(rates);
        LocalDate start = month.atDay(1);
        String exempt = exemptReason(kind, start, p, r);
        if (exempt != null) {
            return new Premium(kind, 0, 0, 0, true, exempt);
        }
        String notCharged = notChargedReason(kind, month, p, r);
        if (notCharged != null) {
            return new Premium(kind, 0, 0, 0, false, notCharged);
        }
        return switch (kind) {
            case NATIONAL_PENSION -> pension(p, r);
            case HEALTH -> health(p, r);
            case LONG_TERM_CARE -> longTermCare(p, r);
            case EMPLOYMENT -> employment(p, r, stabilityKey);
        };
    }

    // ---- 적용 제외 ----

    private static String exemptReason(Kind kind, LocalDate start, Person p, Rates r) {
        switch (kind) {
            case NATIONAL_PENSION -> {
                // 국민연금법 제8조제1항·제12조: 사업장가입자는 60세가 된 날의 다음 날 자격을 잃는다(NATIONAL_PENSION_MAX_AGE).
                // 그 날이 귀속월 1일 이전이면 그 달 전체가 적용 밖이다.
                if (p.birthDate() != null) {
                    long age = r.get("NATIONAL_PENSION_MAX_AGE").longValueExact();
                    if (!p.birthDate().plusYears(age).plusDays(1).isAfter(start)) {
                        return age + "세 도달 다음 날 자격 상실(국민연금법 제8조제1항)";
                    }
                }
                // 국민연금법 시행령 제2조제4호: 1개월 소정근로시간 60시간 미만 근로자 제외.
                if (below(p.monthlyContractMinutes(), r, "NATIONAL_PENSION_MONTHLY_MIN_MINUTES")) {
                    return "월 소정근로시간 기준 미만(국민연금법 시행령 제2조제4호)";
                }
            }
            case HEALTH, LONG_TERM_CARE -> {
                // 국민건강보험법 제6조제2항제4호·시행령 제9조: 1개월 소정근로시간 60시간 미만 근로자는 직장가입자 제외.
                // 장기요양보험 가입자는 건강보험 가입자다(노인장기요양보험법 제7조제3항).
                if (below(p.monthlyContractMinutes(), r, "HEALTH_MONTHLY_MIN_MINUTES")) {
                    return "월 소정근로시간 기준 미만(국민건강보험법 시행령 제9조)";
                }
            }
            case EMPLOYMENT -> {
                // 고용보험법 제10조제1항제2호·시행령 제3조제1항: 1개월 60시간 미만 또는 1주 15시간 미만 근로자 제외.
                // 시행령 제3조제2항제1호: 3개월 이상 계속 근로하면 적용한다. 상실일이 없으면 계속 근로로 본다.
                boolean shortTime = below(p.monthlyContractMinutes(), r, "EMPLOYMENT_MONTHLY_MIN_MINUTES")
                        || below(p.weeklyContractMinutes(), r, "EMPLOYMENT_WEEKLY_MIN_MINUTES");
                if (shortTime) {
                    long months = r.get("EMPLOYMENT_CONTINUOUS_MONTHS").longValueExact();
                    boolean continuous = p.lossDate() == null || p.acquireDate() == null
                            || !p.acquireDate().plusMonths(months).isAfter(p.lossDate());
                    if (!continuous) {
                        return "소정근로시간 기준 미만이고 " + months + "개월 미만 근로(고용보험법 시행령 제3조)";
                    }
                }
            }
            default -> throw new IllegalArgumentException(kind.name());
        }
        return null;
    }

    /**
     * 소정근로시간 기준 미만인지. 기준 키가 그 달에 없으면 시간 기준이 없는 달로 보고 적용하지 않는다 — 시드가 기준이 있는
     * 기간만 수록한다(국민연금 2026-01-01부터, 고용보험은 법률 제21473호 부칙으로 2027년부터 시간 기준 없음).
     */
    private static boolean below(Integer minutes, Rates r, String key) {
        if (minutes == null) {
            return false;
        }
        Optional<BigDecimal> min = r.lookup().apply(key);
        return min.isPresent() && BigDecimal.valueOf(minutes).compareTo(min.get()) < 0;
    }

    // ---- 취득월·상실월 ----

    /** 그 달 부과하지 않는 사유. null 이면 부과한다. */
    private static String notChargedReason(Kind kind, YearMonth month, Person p, Rates r) {
        LocalDate start = month.atDay(1);
        LocalDate next = month.plusMonths(1).atDay(1);
        LocalDate loss = p.lossDate();
        if (kind == Kind.NATIONAL_PENSION && p.birthDate() != null) {
            // 60세 도달 다음 날이 상실일(국민연금법 제12조제1항제4호) — 신고 상실일보다 빠르면 그 날을 쓴다.
            LocalDate ageLoss = p.birthDate().plusYears(r.get("NATIONAL_PENSION_MAX_AGE").longValueExact()).plusDays(1);
            if (loss == null || ageLoss.isBefore(loss)) {
                loss = ageLoss;
            }
        }
        if (p.acquireDate() == null || p.acquireDate().isAfter(month.atEndOfMonth())) {
            return "자격 취득 전";
        }
        if (loss != null && loss.isBefore(start)) {
            return "자격 상실 후";
        }
        if (!p.acquireDate().isBefore(start)) {
            // 취득월은 ACQUIRE_MONTH_DAY(매월 1일) 취득일 때만 부과: 국민연금법 제17조제1항 단서, 국민건강보험법 제69조제2항,
            // 고용산재보험료징수법 제16조의4제1호.
            long day = r.get(kind.name() + "_ACQUIRE_MONTH_DAY").longValueExact();
            if (p.acquireDate().getDayOfMonth() > day) {
                return "취득월 미부과(" + p.acquireDate().getDayOfMonth() + "일 취득)";
            }
            // 국민연금법 제17조제1항 단서 괄호: 취득한 달에 자격을 잃으면 초일 취득이어도 그 달을 넣지 않는다.
            if (kind == Kind.NATIONAL_PENSION && loss != null && loss.isBefore(next)) {
                return "취득한 달에 상실";
            }
        }
        if (loss != null && !loss.isAfter(next)) {
            // 상실일에서 LOSS_LOOKBACK_DAYS(1일) 뺀 날이 속한 달까지 부과: 국민연금법 제17조제1항, 국민건강보험법 제69조제2항.
            long back = r.get(kind.name() + "_LOSS_LOOKBACK_DAYS").longValueExact();
            if (loss.minusDays(back).isBefore(start)) {
                return "상실월 미부과(" + loss + " 상실)";
            }
        }
        return null;
    }

    // ---- 보험별 ----

    private static Premium pension(Person p, Rates r) {
        // 국민연금법 시행령 제5조제1항: 신고 소득월액의 천원 미만 버림 후 고시 하한·상한으로 제한한다.
        BigDecimal unit = r.get("NATIONAL_PENSION_BASE_TRUNC_UNIT");
        BigDecimal base = trunc(BigDecimal.valueOf(p.baseAmount()), unit);
        base = base.max(r.get("NATIONAL_PENSION_BASE_MIN")).min(r.get("NATIONAL_PENSION_BASE_MAX"));
        BigDecimal emp = r.get("NATIONAL_PENSION_EMPLOYEE_RATE");
        BigDecimal er = r.get("NATIONAL_PENSION_EMPLOYER_RATE");
        BigDecimal premUnit = r.get("NATIONAL_PENSION_PREMIUM_TRUNC_UNIT");
        // 국민연금법 제88조: 연금보험료 = 기준소득월액 × 보험료율(근로자 + 사용자), 10원 미만(PREMIUM_TRUNC_UNIT) 절사
        // (사용자 확인 2026-12-27, #418 보류 해소). 근로자 부담 = 기준소득월액 × 근로자 요율 절사, 사용자 부담 = 합계 − 근로자 부담 —
        // 개별 절사 합이 합계보다 작아지는 끝수(예: 4.75% 에서 5원 단위)는 사용자 부담에 넣어 합계가 고지 금액과 같게 한다.
        long total = trunc(base.multiply(emp.add(er)).divide(HUNDRED), premUnit).longValueExact();
        long employee = trunc(base.multiply(emp).divide(HUNDRED), premUnit).longValueExact();
        long employer = total - employee;
        return new Premium(Kind.NATIONAL_PENSION, base.longValueExact(), employee, employer, false,
                "기준소득월액 " + base.toPlainString() + "원 × " + emp.stripTrailingZeros().toPlainString() + "%");
    }

    /** 건강보험 분담 전 월 보험료(상하한·끝수 처리 후). 장기요양도 이 금액으로 계산한다. */
    private static BigDecimal healthTotal(Person p, Rates r) {
        BigDecimal total = BigDecimal.valueOf(p.baseAmount()).multiply(healthRate(r)).divide(HUNDRED);
        // 보험료 상한·하한 고시 제2조제1호·제3조제1호: 분담 전 월별 보험료액에 적용(HEALTH_PREMIUM_MIN/MAX).
        total = total.max(r.get("HEALTH_PREMIUM_MIN")).min(r.get("HEALTH_PREMIUM_MAX"));
        return trunc(total, r.get("HEALTH_PREMIUM_TRUNC_UNIT"));
    }

    // 국민건강보험법 제70조제2항, 시행규칙 제46조제5호, 보험료 경감고시 제8조.
    // 휴직 전월 보수에 유예 귀속월 요율을 적용하고 경감한 뒤 부담별로 나눈다.
    static Premium deferred(Kind kind, long before, long leavePay, boolean parental, LocalDate start,
            LocalDate end, Function<String, Optional<BigDecimal>> lookup) {
        Rates r = new Rates(lookup);
        Person p = new Person(before, null, null, null, null, null);
        BigDecimal total = healthTotal(p, r);
        if (end == null || !end.plusDays(1).isBefore(start.plusMonths(r.get("NHI_LEAVE_REDUCTION_MIN_MONTHS").longValueExact()))) {
            if (parental) {
                total = r.get("HEALTH_PREMIUM_MIN");
            } else {
                BigDecimal paid = leavePay == 0 ? BigDecimal.ZERO
                        : healthTotal(new Person(leavePay, null, null, null, null, null), r);
                BigDecimal reduction = total.subtract(paid).max(BigDecimal.ZERO)
                        .multiply(r.get("NHI_GENERAL_LEAVE_REDUCTION_RATE")).divide(HUNDRED);
                total = total.subtract(reduction);
            }
        }
        return kind == Kind.HEALTH ? health(p, r, total) : longTermCare(p, r, total);
    }

    private static BigDecimal healthRate(Rates r) {
        return r.get("HEALTH_EMPLOYEE_RATE").add(r.get("HEALTH_EMPLOYER_RATE"));
    }

    private static Premium health(Person p, Rates r) {
        // 국민건강보험법 제69조제4항·제73조: 보수월액 × 보험료율, 제76조제1항제1호: 근로자·사업주가 부담률대로 나눈다.
        return health(p, r, healthTotal(p, r));
    }

    private static Premium health(Person p, Rates r, BigDecimal total) {
        BigDecimal unit = r.get("HEALTH_PREMIUM_TRUNC_UNIT");
        BigDecimal rate = healthRate(r);
        long employee = share(total, r.get("HEALTH_EMPLOYEE_RATE"), rate, unit);
        long employer = share(total, r.get("HEALTH_EMPLOYER_RATE"), rate, unit);
        return new Premium(Kind.HEALTH, p.baseAmount(), employee, employer, false,
                "보수월액 " + p.baseAmount() + "원 × " + rate.stripTrailingZeros().toPlainString() + "%, 보험료 "
                        + total.toPlainString() + "원");
    }

    private static Premium longTermCare(Person p, Rates r) {
        // 노인장기요양보험법 제9조제1항: 건강보험료 × 장기요양보험료율 ÷ 건강보험료율.
        return longTermCare(p, r, healthTotal(p, r));
    }

    private static Premium longTermCare(Person p, Rates r, BigDecimal healthTotal) {
        BigDecimal unit = r.get("LONG_TERM_CARE_PREMIUM_TRUNC_UNIT");
        // 노인장기요양보험법 제9조제1항·법률 제21690호 부칙 제3조. 시행월부터 비율을 먼저 반올림한다.
        BigDecimal incomeRate = r.get("LONG_TERM_CARE_INCOME_RATE");
        BigDecimal premium = r.lookup().apply("LONG_TERM_CARE_RATIO_SCALE")
                .map(scale -> healthTotal.multiply(incomeRate.divide(healthRate(r), scale.intValueExact(), RoundingMode.HALF_UP)))
                .orElseGet(() -> healthTotal.multiply(incomeRate).divide(healthRate(r), SCALE, RoundingMode.DOWN));
        BigDecimal total = trunc(premium, unit);
        // 제11조 → 국민건강보험법 제76조제1항제1호 준용: 근로자 부담 비율(LONG_TERM_CARE_EMPLOYEE_SHARE), 나머지 사업주.
        BigDecimal share = r.get("LONG_TERM_CARE_EMPLOYEE_SHARE");
        long employee = share(total, share, HUNDRED, unit);
        long employer = share(total, HUNDRED.subtract(share), HUNDRED, unit);
        return new Premium(Kind.LONG_TERM_CARE, p.baseAmount(), employee, employer, false,
                "건강보험료 " + healthTotal.toPlainString() + "원 × "
                        + r.get("LONG_TERM_CARE_INCOME_RATE").stripTrailingZeros().toPlainString() + "% ÷ "
                        + healthRate(r).stripTrailingZeros().toPlainString() + "%");
    }

    private static Premium employment(Person p, Rates r, String stabilityKey) {
        BigDecimal base = BigDecimal.valueOf(p.baseAmount());
        BigDecimal empRate = r.get("EMPLOYMENT_UNEMPLOYMENT_EMPLOYEE_RATE");
        BigDecimal erRate = r.get("EMPLOYMENT_UNEMPLOYMENT_EMPLOYER_RATE");
        String note = "";
        // 고용보험법 제10조제2항: 65세 이후 새로 고용된 사람은 실업급여(근로자·사업주 실업급여 보험료)만 제외한다.
        // 고용안정·직업능력개발 보험료는 남는다. 65세 전부터 계속 피보험자면 제외하지 않는다(취득일 나이로 판단).
        if (p.birthDate() != null && p.acquireDate() != null) {
            long age = r.get("EMPLOYMENT_UNEMPLOYMENT_EXEMPT_AGE").longValueExact();
            if (!p.birthDate().plusYears(age).isAfter(p.acquireDate())) {
                empRate = BigDecimal.ZERO;
                erRate = BigDecimal.ZERO;
                note = ", " + age + "세 이후 고용 — 실업급여 제외";
            }
        }
        // 고용안정·직업능력개발 보험료는 사업주만 낸다(고용산재보험료징수법 제13조제4항제1호). 규모 구간(회사 설정)이 없어도
        // 근로자 공제·사업주 실업급여분은 계산하고, 고용안정분만 빼 둔다(2026-12-28 사용자 지적 — 사원 지급액에 영향 없음).
        BigDecimal stability = stabilityKey == null ? BigDecimal.ZERO : r.get(stabilityKey);
        if (stabilityKey == null) {
            note += ", 고용안정·직업능력개발 미포함(규모 구간 미설정)";
        }
        // 고용산재보험료징수법 제13조·제14조·시행령 제12조: 월평균보수 × (근로자 실업급여 / 사업주 실업급여 + 고용안정).
        BigDecimal unit = r.get("EMPLOYMENT_PREMIUM_TRUNC_UNIT");
        long employee = trunc(base.multiply(empRate).divide(HUNDRED), unit).longValueExact();
        // 근로복지공단 「2020 보험료 신고 및 납부 안내」 실무: 각 사업별로 원단위 이하 절사한 후 합산.
        boolean separate = r.lookup().apply("EMPLOYMENT_TRUNC_BY_COMPONENT")
                .map(value -> value.compareTo(BigDecimal.ONE) == 0).orElse(false);
        if (!separate) {
            BigDecimal combined = erRate.add(stability);
            long employer = trunc(base.multiply(combined).divide(HUNDRED), unit).longValueExact();
            return new Premium(Kind.EMPLOYMENT, p.baseAmount(), employee, employer, false,
                    "월평균보수 " + p.baseAmount() + "원 × 근로자 " + empRate.stripTrailingZeros().toPlainString()
                            + "%·사업주 " + combined.stripTrailingZeros().toPlainString() + "%" + note);
        }
        long unemployment = trunc(base.multiply(erRate).divide(HUNDRED), unit).longValueExact();
        long development = trunc(base.multiply(stability).divide(HUNDRED), unit).longValueExact();
        long employer = Math.addExact(unemployment, development);
        return new Premium(Kind.EMPLOYMENT, p.baseAmount(), employee, employer, false,
                "월평균보수 " + p.baseAmount() + "원 × 근로자 " + empRate.stripTrailingZeros().toPlainString()
                        + "%·사업주 실업급여 " + erRate.stripTrailingZeros().toPlainString() + "% " + unemployment + "원"
                        + (stabilityKey == null ? "" : " + 고용안정·직업능력개발 "
                                + stability.stripTrailingZeros().toPlainString() + "% " + development + "원")
                        + " (각각 " + unit.stripTrailingZeros().toPlainString() + "원 미만 절사)" + note);
    }

    // ---- 산재보험(2026-12-27) ----

    /** 산재보험 월 보험료(사업주만 부담). charged=false 면 그 달 부과하지 않음(사유는 basis). */
    public record AccidentPremium(long baseApplied, long employer, boolean charged, String basis) {
    }

    /**
     * 산재보험 월별보험료 = 월평균보수 × 산재보험료율(사업종류 + 출퇴근재해, 천분율). 사업주만 낸다(고용산재보험료징수법 제13조제1항제2호·
     * 제14조제3항). 요율은 사업장마다 달라(사업종류별 고시 요율, 개별실적 증감 등) 회사가 넣은 pay_accident_rate 값을 받는다.
     * 취득월·상실월 부과는 고용보험과 같은 조문(같은 법 제16조의4)이라 EMPLOYMENT_ 키를 쓰고, 끝수 단위는
     * INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT(없으면 {@link MissingRateException}).
     */
    public static AccidentPremium accident(YearMonth month, Person p, BigDecimal ratePermille, String rateBasis,
            Function<String, Optional<BigDecimal>> rates) {
        Rates r = new Rates(rates);
        String notCharged = notChargedReason(Kind.EMPLOYMENT, month, p, r);
        if (notCharged != null) {
            return new AccidentPremium(0, 0, false, notCharged);
        }
        BigDecimal unit = r.get("INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT");
        long employer = trunc(BigDecimal.valueOf(p.baseAmount()).multiply(ratePermille)
                .divide(BigDecimal.valueOf(1000), SCALE, RoundingMode.DOWN), unit).longValueExact();
        return new AccidentPremium(p.baseAmount(), employer, true, "월평균보수 " + p.baseAmount() + "원 × 산재보험료율 "
                + ratePermille.stripTrailingZeros().toPlainString() + "‰(" + rateBasis + ")");
    }

    // ---- 공통 ----

    /** total × part ÷ whole 를 unit 미만 버림. */
    private static long share(BigDecimal total, BigDecimal part, BigDecimal whole, BigDecimal unit) {
        return trunc(total.multiply(part).divide(whole, SCALE, RoundingMode.DOWN), unit).longValueExact();
    }

    /** unit 미만 버림(음수 없음). */
    static BigDecimal trunc(BigDecimal v, BigDecimal unit) {
        return v.divide(unit, 0, RoundingMode.DOWN).multiply(unit).setScale(0, RoundingMode.DOWN);
    }

    private record Rates(Function<String, Optional<BigDecimal>> lookup) {
        BigDecimal get(String key) {
            return lookup.apply(key).orElseThrow(() -> new MissingRateException(key));
        }
    }
}
