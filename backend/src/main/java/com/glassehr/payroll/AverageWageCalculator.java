package com.glassehr.payroll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 평균임금 계산 부품(#463). DB 를 읽지 않는 순수 계산이다 — 출처 모으기는 {@link AverageWageService}.
 * 정답은 tests/legal-fixtures/average-wage.csv 와 같은 폴더 README.md '평균임금 CSV 비교 계약'이다.
 *
 * <ul>
 *   <li>근로기준법 제2조제1항제6호: 평균임금 = 산정 사유 발생일 이전 3개월 동안 지급된 임금 총액 ÷ 그 기간의 총일수.
 *       근로기간이 3개월 미만이면 그 기간. 3개월은 legal_rate {@code AVG_WAGE_PERIOD_MONTHS}.</li>
 *   <li>민법 제157조(초일 불산입)·제160조제1항(역에 의한 계산): 사유 발생일 당일은 빼고 직전 N개월을 달력으로 센다.</li>
 *   <li>근로기준법 시행령 제2조제1항제1~5호: 수습·사용자 귀책 휴업·출산전후휴가·업무상 부상·질병 요양·육아휴직 기간은
 *       일수와 그 기간 임금을 모두 뺀다.</li>
 *   <li>평균임금산정 특례 고시 제1조제1항: 산정 기간 전부가 제외 기간이면 그 최초일을 사유 발생일로 본다.</li>
 *   <li>고용노동부예규 제96호·퇴직금 계산 예제: 지급의무가 확정된 연간 상여금은 직전 12개월 지급액 × 3/12.
 *       고용노동부 답변(1350): 퇴직 전 지급사유가 생긴 연차 미사용 수당 × 3/12, 퇴직으로 처음 생긴 연차수당은 넣지 않음.
 *       3/12 의 3 은 산정 기간 개월 수, 12 는 '직전 12개월' 계약이다(별도 법정 요율 아님 — README).</li>
 *   <li>근로기준법 제2조제2항: 평균임금이 통상임금보다 적으면 통상임금을 평균임금으로 한다.</li>
 * </ul>
 * 원 미만 처리 근거는 미확인이다(fixture '원미만처리=미확인'). 그래서 일액은 원 단위로 자르지 않고 소수 그대로 돌려준다
 * (나누어떨어지지 않으면 소수 {@value #SCALE}자리에서 버림). 퇴직금·연차수당 등 호출자가 자기 근거에 따라 처리한다.
 * 계약 밖 상황(달 중간에 걸친 임금 행, 제외 기간이 임금 행 일부만 덮음, 1년 넘는 상여 주기 등)은 지어내지 않고
 * '확인 필요'({@link Result#needsReview()})로 돌려준다.
 */
public final class AverageWageCalculator {

    /** 나누어떨어지지 않는 일액의 소수 자릿수(원 미만 처리 근거 미확인 — 비교용으로 충분히 길게, 버림). */
    static final int SCALE = 10;
    /** 상여금·연차수당을 보는 '직전 12개월'(고용노동부예규 제96호, README 평균임금 계약). */
    static final int LOOKBACK_MONTHS = 12;
    /** 특례 고시 제1조제1항 소급을 반복하는 최대 횟수(제외 기간이 이어진 덩어리 단위로 넘어가므로 실제로는 1~2회). */
    private static final int MAX_SHIFTS = 12;

    private AverageWageCalculator() {
    }

    /** 임금 출처. CALC·EXTERNAL 은 확정(CONFIRMED·PAID) 급여 차수, OPENING 은 중간 구독 최근 임금(#422), MANUAL 은 호출자 입력. */
    public enum Source { CALC, EXTERNAL, OPENING, MANUAL }

    /** 근로기준법 시행령 제2조제1항 각 호(README 계약으로 확인한 1~5호만). */
    public enum ExclusionReason {
        /** 제1호 수습 기간(수습 시작 후 3개월 이내). */
        PROBATION,
        /** 제2호 사용자 귀책사유로 휴업한 기간. */
        EMPLOYER_SHUTDOWN,
        /** 제3호 출산전후휴가 기간. */
        MATERNITY,
        /** 제4호 업무상 부상·질병으로 요양하기 위해 휴업한 기간. */
        OCCUPATIONAL_INJURY,
        /** 제5호 육아휴직 기간. */
        CHILDCARE_LEAVE
    }

    /** 기간별 임금 한 행(양끝 포함, 원 정수). ref 는 출처 식별(차수 번호·기초 데이터 등, 화면 근거용). */
    public record WageSegment(LocalDate from, LocalDate to, long amount, Source source, String ref) {
    }

    /** 산정 기간 밖 상여금. 지급대상기간을 모르면 target 을 null 로 둔다(확인 필요). */
    public record Bonus(LocalDate payDate, long amount, LocalDate targetFrom, LocalDate targetTo) {
    }

    /** 연차 미사용 수당. fromSeparation=퇴직으로 지급사유가 처음 생긴 수당(넣지 않음). */
    public record LeavePay(LocalDate payDate, long amount, boolean fromSeparation) {
    }

    /** 호출자가 확정한 제외 기간(양끝 포함). */
    public record Exclusion(LocalDate from, LocalDate to, ExclusionReason reason) {
    }

    public record Input(LocalDate occurrenceDate, LocalDate hireDate, int periodMonths, List<WageSegment> wages,
            List<Bonus> bonuses, List<LeavePay> leavePays, List<Exclusion> exclusions, BigDecimal ordinaryDaily) {
    }

    /** 확인 필요 사유. code 는 화면·테스트가 구분하는 값. */
    public record Issue(String code, String message) {
    }

    /** 산정 기간. occurrenceUsed 는 특례 고시로 소급했으면 바뀐 사유 발생일. */
    public record Period(LocalDate occurrenceUsed, LocalDate from, LocalDate to, boolean shifted) {
    }

    /** 임금 행 처리 결과: COUNTED(합산), EXCLUDED(제외 기간이라 뺌), OUTSIDE(기간 밖), REVIEW(확인 필요라 뺌). */
    public enum LineState { COUNTED, EXCLUDED, OUTSIDE, REVIEW }

    public record WageLine(WageSegment segment, LineState state) {
    }

    /** 가산 한 건(상여금·연차수당). included=false 면 amountAdded 는 0. */
    public record AdditionLine(LocalDate payDate, long amount, boolean included, BigDecimal amountAdded, String note) {
    }

    public record Result(boolean needsReview, List<Issue> issues, Period period, long calendarDays, long excludedDays,
            long totalDays, long periodWage, BigDecimal bonusAddition, BigDecimal leaveAddition, BigDecimal wageTotal,
            BigDecimal averageDaily, BigDecimal ordinaryDaily, Boolean ordinaryApplied, BigDecimal finalDaily,
            List<WageLine> wages, List<AdditionLine> bonuses, List<AdditionLine> leavePays,
            List<Exclusion> exclusions) {

        static Result unavailable(Period period, List<Issue> issues, List<Exclusion> exclusions) {
            return new Result(true, List.copyOf(issues), period, 0, 0, 0, 0, BigDecimal.ZERO, BigDecimal.ZERO,
                    BigDecimal.ZERO, null, null, null, null, List.of(), List.of(), List.of(), List.copyOf(exclusions));
        }
    }

    /**
     * 산정 기간: [사유 발생일 − N개월, 사유 발생일 − 1일], 입사일이 더 늦으면 입사일부터(제2조제1항제6호 단서).
     * N개월 전 날짜에 대응일이 없으면 그 달 말일(민법 제160조제3항 — {@link LocalDate#minusMonths} 동작과 같다).
     * 기간 전부가 제외 기간이면 그 제외 기간 덩어리의 최초일을 사유 발생일로 보아 다시 센다(특례 고시 제1조제1항).
     * 근로기간이 없으면(입사일 ≥ 사유 발생일) null.
     */
    public static Period period(LocalDate occurrence, LocalDate hire, int months, List<Exclusion> exclusions) {
        LocalDate occ = occurrence;
        boolean shifted = false;
        for (int i = 0; i <= MAX_SHIFTS; i++) {
            LocalDate to = occ.minusDays(1);
            LocalDate from = occ.minusMonths(months);
            if (hire != null && hire.isAfter(from)) {
                from = hire;
            }
            if (from.isAfter(to)) {
                return null;
            }
            if (excludedDays(from, to, exclusions) < days(from, to)) {
                return new Period(occ, from, to, shifted);
            }
            occ = chainStart(to, exclusions);
            shifted = true;
        }
        return null;
    }

    public static Result calculate(Input in) {
        List<Exclusion> exclusions = in.exclusions() == null ? List.of() : List.copyOf(in.exclusions());
        List<Issue> issues = new ArrayList<>();
        Period p = period(in.occurrenceDate(), in.hireDate(), in.periodMonths(), exclusions);
        if (p == null) {
            issues.add(new Issue("NO_PERIOD", "사유 발생일 전에 산정할 근로 기간이 없습니다(입사일·제외 기간 확인)."));
            return Result.unavailable(null, issues, exclusions);
        }
        long calendar = days(p.from(), p.to());
        long excluded = excludedDays(p.from(), p.to(), exclusions);
        long totalDays = calendar - excluded;

        // 기간별 임금: 제외 기간 임금은 일수와 함께 뺀다(시행령 제2조제1항 각 호). 행을 나누는 규칙은 계약에 없어 확인 필요로 돌린다.
        List<WageLine> lines = new ArrayList<>();
        long periodWage = 0;
        boolean anyCounted = false;
        List<WageSegment> counted = new ArrayList<>();
        List<WageSegment> wages = in.wages() == null ? List.of() : in.wages();
        for (WageSegment s : wages.stream().sorted(Comparator.comparing(WageSegment::from)).toList()) {
            LineState state;
            if (s.to().isBefore(p.from()) || s.from().isAfter(p.to())) {
                state = LineState.OUTSIDE;
            } else if (s.from().isBefore(p.from()) || s.to().isAfter(p.to())) {
                state = LineState.REVIEW;
                issues.add(new Issue("PARTIAL_SEGMENT", s.from() + "~" + s.to() + " 임금이 산정 기간(" + p.from() + "~"
                        + p.to() + ")에 일부만 듭니다. 기간 안 몫을 나눠 입력해 주세요."));
            } else {
                long ex = excludedDays(s.from(), s.to(), exclusions);
                if (ex == days(s.from(), s.to())) {
                    state = LineState.EXCLUDED;
                } else if (ex > 0) {
                    state = LineState.REVIEW;
                    issues.add(new Issue("PARTIAL_EXCLUSION", s.from() + "~" + s.to()
                            + " 임금 기간의 일부만 제외 기간입니다. 제외 기간과 나머지로 나눠 입력해 주세요."));
                } else {
                    state = LineState.COUNTED;
                    for (WageSegment c : counted) {
                        if (!c.to().isBefore(s.from()) && !s.to().isBefore(c.from())) {
                            issues.add(new Issue("OVERLAP", s.from() + "~" + s.to() + " 임금이 " + c.source() + " 출처("
                                    + c.from() + "~" + c.to() + ")와 겹칩니다. 한쪽만 남겨 주세요."));
                        }
                    }
                    counted.add(s);
                    periodWage += s.amount();
                    anyCounted = true;
                }
            }
            lines.add(new WageLine(s, state));
        }
        LocalDate gap = firstUncovered(p, exclusions, wages);
        if (gap != null) {
            issues.add(new Issue("MISSING_WAGE", gap + " 부터 산정 기간 임금이 없습니다(급여 확정본·기초 데이터·직접 입력 확인)."));
        }

        LocalDate windowFrom = p.occurrenceUsed().minusMonths(LOOKBACK_MONTHS);
        LocalDate windowTo = p.to();
        BigDecimal ratio = BigDecimal.valueOf(in.periodMonths());
        BigDecimal twelve = BigDecimal.valueOf(LOOKBACK_MONTHS);

        // 상여금·연차수당 3/12: 직전 12개월을 모두 근무하고 그 12개월에 제외 기간이 없을 때만 계약(README)이 있다.
        boolean additionContract = (in.hireDate() == null || !in.hireDate().isAfter(windowFrom))
                && excludedDays(windowFrom, windowTo, exclusions) == 0;
        List<AdditionLine> bonusLines = new ArrayList<>();
        BigDecimal bonusSum = BigDecimal.ZERO;
        for (Bonus b : in.bonuses() == null ? List.<Bonus>of() : in.bonuses()) {
            if (b.payDate().isBefore(windowFrom) || b.payDate().isAfter(windowTo)) {
                bonusLines.add(new AdditionLine(b.payDate(), b.amount(), false, BigDecimal.ZERO, "직전 12개월 밖 지급"));
                continue;
            }
            String why = null;
            if (b.targetFrom() == null || b.targetTo() == null) {
                why = "지급대상기간 미입력";
            } else if (b.targetTo().isAfter(b.targetFrom().plusMonths(LOOKBACK_MONTHS).minusDays(1))) {
                why = "1년 넘는 주기 상여(넣는 방법 미확인)";
            } else if (!additionContract) {
                why = "직전 12개월 중 미근무·제외 기간이 있음(넣는 방법 미확인)";
            }
            if (why != null) {
                issues.add(new Issue("BONUS_REVIEW", b.payDate() + " 지급 상여금: " + why + "."));
                bonusLines.add(new AdditionLine(b.payDate(), b.amount(), false, BigDecimal.ZERO, why));
                continue;
            }
            // 고용노동부예규 제96호: 직전 12개월 지급액 × 3/12
            BigDecimal add = div(BigDecimal.valueOf(b.amount()).multiply(ratio), twelve);
            bonusSum = bonusSum.add(add);
            bonusLines.add(new AdditionLine(b.payDate(), b.amount(), true, add, "× " + in.periodMonths() + "/12"));
        }

        // 연차 미사용 수당: 퇴직 전 지급사유가 생긴 것만 × 3/12, 퇴직으로 생긴 것은 0(고용노동부 답변 1350).
        List<AdditionLine> leaveLines = new ArrayList<>();
        BigDecimal leaveSum = BigDecimal.ZERO;
        for (LeavePay l : in.leavePays() == null ? List.<LeavePay>of() : in.leavePays()) {
            if (l.fromSeparation()) {
                leaveLines.add(new AdditionLine(l.payDate(), l.amount(), false, BigDecimal.ZERO, "퇴직으로 생긴 연차수당(넣지 않음)"));
                continue;
            }
            if (l.payDate().isBefore(windowFrom) || l.payDate().isAfter(windowTo)) {
                issues.add(new Issue("LEAVE_PAY_REVIEW", l.payDate() + " 지급 연차수당이 직전 12개월 밖입니다(넣는 방법 미확인)."));
                leaveLines.add(new AdditionLine(l.payDate(), l.amount(), false, BigDecimal.ZERO, "직전 12개월 밖 지급"));
                continue;
            }
            if (!additionContract) {
                String why = "직전 12개월 중 미근무·제외 기간이 있음(넣는 방법 미확인)";
                issues.add(new Issue("LEAVE_PAY_REVIEW", l.payDate() + " 지급 연차수당: " + why + "."));
                leaveLines.add(new AdditionLine(l.payDate(), l.amount(), false, BigDecimal.ZERO, why));
                continue;
            }
            // 고용노동부 답변(1350): 퇴직 전 지급사유가 생긴 연차수당 × 3/12
            BigDecimal add = div(BigDecimal.valueOf(l.amount()).multiply(ratio), twelve);
            leaveSum = leaveSum.add(add);
            leaveLines.add(new AdditionLine(l.payDate(), l.amount(), true, add, "× " + in.periodMonths() + "/12"));
        }

        BigDecimal total = BigDecimal.valueOf(periodWage).add(bonusSum).add(leaveSum);
        BigDecimal average = null;
        if (!anyCounted) {
            issues.add(new Issue("NO_WAGE", "산정 기간 임금이 없어 평균임금을 계산할 수 없습니다."));
        } else {
            // 근로기준법 제2조제1항제6호: 임금 총액 ÷ 총일수(제외 기간 일수를 뺀 일수)
            average = div(total, BigDecimal.valueOf(totalDays));
        }

        BigDecimal ordinary = in.ordinaryDaily();
        Boolean applied = null;
        BigDecimal fin = average;
        if (ordinary == null) {
            issues.add(new Issue("ORDINARY_MISSING", "통상임금 일급이 없어 제2조제2항 비교를 하지 못했습니다."));
        } else if (average != null) {
            // 근로기준법 제2조제2항: 평균임금 < 통상임금이면 통상임금을 평균임금으로
            applied = average.compareTo(ordinary) < 0;
            fin = applied ? ordinary : average;
        }
        return new Result(!issues.isEmpty(), List.copyOf(issues), p, calendar, excluded, totalDays, periodWage,
                bonusSum, leaveSum, total, average, ordinary, applied, fin, List.copyOf(lines),
                List.copyOf(bonusLines), List.copyOf(leaveLines), exclusions);
    }

    private static BigDecimal div(BigDecimal a, BigDecimal b) {
        BigDecimal q = a.divide(b, SCALE, RoundingMode.DOWN).stripTrailingZeros();
        return q.scale() < 0 ? q.setScale(0) : q;
    }

    static long days(LocalDate from, LocalDate to) {
        return ChronoUnit.DAYS.between(from, to) + 1;
    }

    /** [from, to] 중 제외 기간(겹치는 것 합집합)에 드는 일수. */
    static long excludedDays(LocalDate from, LocalDate to, List<Exclusion> exclusions) {
        long n = 0;
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            if (isExcluded(d, exclusions)) {
                n++;
            }
        }
        return n;
    }

    private static boolean isExcluded(LocalDate d, List<Exclusion> exclusions) {
        for (Exclusion e : exclusions) {
            if (!d.isBefore(e.from()) && !d.isAfter(e.to())) {
                return true;
            }
        }
        return false;
    }

    /** day 를 포함해 앞으로 이어진 제외 기간 덩어리의 최초일. */
    private static LocalDate chainStart(LocalDate day, List<Exclusion> exclusions) {
        LocalDate d = day;
        while (isExcluded(d.minusDays(1), exclusions)) {
            d = d.minusDays(1);
        }
        return d;
    }

    /** 제외되지 않은 날 중 합산되는 임금 행이 덮지 않는 첫날. 다 덮이면 null. */
    private static LocalDate firstUncovered(Period p, List<Exclusion> exclusions, List<WageSegment> wages) {
        for (LocalDate d = p.from(); !d.isAfter(p.to()); d = d.plusDays(1)) {
            if (isExcluded(d, exclusions)) {
                continue;
            }
            LocalDate day = d;
            boolean covered = wages.stream().anyMatch(s -> !day.isBefore(s.from()) && !day.isAfter(s.to()));
            if (!covered) {
                return d;
            }
        }
        return null;
    }
}
