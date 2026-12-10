package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.MonthDay;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.IntFunction;

/**
 * 회사 휴가 발생 규칙 계산(#160, V084 leave_grant_rule). 순수 함수: DB·시계를 쓰지 않는다.
 * <p>법령 계산이 아니다. 법정 연차는 {@link AnnualLeaveRules}·{@link AnnualLeaveLedgerService}(근로기준법 제60조)가 하고,
 * 여기서는 회사가 약정으로 더 주는 휴가(리프레시·여름휴가·가산 연차 등)의 발생일·일수·유효기간만 정한다.
 */
final class LeaveGrantRules {

    private LeaveGrantRules() {
    }

    /** 발생 주기. */
    enum Cycle {
        /** 매년 입사일(입사 n주년, 2월 29일 입사자는 평년 2월 28일). 근속월수 = 12n */
        HIRE_ANNIVERSARY,
        /** 매년 회계연도 시작일(연차 산정 설정의 시작 월일, 없으면 1월 1일) */
        FISCAL_YEAR,
        /** 매월 입사 해당일(입사 n개월, 해당일이 없는 달은 그 달 말일). 근속월수 = n */
        MONTHLY,
        /** 매년 기간 시작일(기간 한정 휴가, 예 7월 1일 ~ 8월 31일) */
        PERIOD
    }

    /** 유효기간. */
    enum Validity {
        /** 발생일부터 N개월(발생일 + N개월 − 1일까지) */
        MONTHS,
        /** 발생한 해 12월 31일까지 */
        YEAR_END,
        /** 기간 끝까지(PERIOD 주기만) */
        PERIOD_END
    }

    /** 근속월수 구간: 근속월수 ≥ minServiceMonths 인 가장 큰 구간의 일수. */
    record Step(int minServiceMonths, LeaveDays days) {
    }

    /** 규칙. periodStart·periodEnd 는 PERIOD 만, validityMonths 는 MONTHS 만. validTo null = 계속. */
    record Rule(long ruleId, Cycle cycle, MonthDay periodStart, MonthDay periodEnd, Validity validity,
            Integer validityMonths, List<Step> steps, LocalDate validFrom, LocalDate validTo) {
    }

    /** 발생 한 건. key 는 원장 grant_key(사원마다 한 번만 넣는다). */
    record Grant(LocalDate grantDate, int serviceMonths, LeaveDays days, LocalDate validTo, String key) {
    }

    /** 원장 grant_key: 규칙 ID + 발생일. */
    static String key(long ruleId, LocalDate grantDate) {
        return "R" + ruleId + "-" + grantDate;
    }

    /** 근속월수: 입사일부터 d 까지 꽉 찬 달 수. */
    static int serviceMonths(LocalDate hireDate, LocalDate d) {
        return (int) ChronoUnit.MONTHS.between(hireDate, d);
    }

    /** 구간표에서 근속월수에 맞는 일수(맞는 구간이 없으면 0). */
    static LeaveDays daysFor(List<Step> steps, int serviceMonths) {
        return steps.stream()
                .filter(s -> s.minServiceMonths() <= serviceMonths)
                .max(Comparator.comparingInt(Step::minServiceMonths))
                .map(Step::days)
                .orElse(LeaveDays.ZERO);
    }

    /** 유효기간 마지막 날. */
    static LocalDate validTo(Rule r, LocalDate grantDate) {
        return switch (r.validity()) {
            case MONTHS -> grantDate.plusMonths(r.validityMonths()).minusDays(1);
            case YEAR_END -> LocalDate.of(grantDate.getYear(), 12, 31);
            case PERIOD_END -> {
                LocalDate end = r.periodEnd().atYear(grantDate.getYear());
                yield end.isBefore(grantDate) ? r.periodEnd().atYear(grantDate.getYear() + 1) : end;
            }
        };
    }

    /**
     * 오늘까지 생겨야 하는 발생 목록(발생일 순). 발생일은 규칙 유효기간 [validFrom, validTo] 안, 입사일 이후, 퇴직일 이하.
     * 일수 0 인 구간은 빠진다. 대상자 조건은 부르는 쪽이 발생일 기준으로 따로 본다.
     *
     * @param fiscalStart FISCAL_YEAR 주기의 회계연도 시작 월일
     * @param retireDate  퇴직일(재직 중이면 null)
     */
    static List<Grant> due(Rule r, LocalDate hireDate, LocalDate retireDate, MonthDay fiscalStart, LocalDate today) {
        return due(r, hireDate, retireDate, ignored -> fiscalStart, today);
    }

    /**
     * 회계연도 시작일 이력이 있는 경우 연도별 설정으로 발생 목록을 계산한다.
     *
     * @param fiscalStartByYear 발생 연도의 첫날에 유효한 회계연도 시작 월일
     */
    static List<Grant> due(Rule r, LocalDate hireDate, LocalDate retireDate,
            IntFunction<MonthDay> fiscalStartByYear, LocalDate today) {
        LocalDate last = today;
        if (r.validTo() != null && r.validTo().isBefore(last)) {
            last = r.validTo();
        }
        if (retireDate != null && retireDate.isBefore(last)) {
            last = retireDate;
        }
        LocalDate first = r.validFrom().isAfter(hireDate) ? r.validFrom() : hireDate;
        List<Grant> out = new ArrayList<>();
        if (last.isBefore(first)) {
            return out;
        }
        switch (r.cycle()) {
            case HIRE_ANNIVERSARY -> {
                for (int n = 1; !hireDate.plusYears(n).isAfter(last); n++) {
                    add(out, r, hireDate.plusYears(n), 12 * n, first);
                }
            }
            case MONTHLY -> {
                for (int n = 1; !hireDate.plusMonths(n).isAfter(last); n++) {
                    add(out, r, hireDate.plusMonths(n), n, first);
                }
            }
            case FISCAL_YEAR, PERIOD -> {
                for (int y = first.getYear(); y <= last.getYear(); y++) {
                    MonthDay md = r.cycle() == Cycle.PERIOD ? r.periodStart() : fiscalStartByYear.apply(y);
                    LocalDate d = md.atYear(y);
                    if (!d.isAfter(last)) {
                        add(out, r, d, serviceMonths(hireDate, d), first);
                    }
                }
            }
            default -> throw new IllegalStateException("주기: " + r.cycle());
        }
        return out;
    }

    private static void add(List<Grant> out, Rule r, LocalDate d, int months, LocalDate first) {
        if (d.isBefore(first)) {
            return;
        }
        LeaveDays days = daysFor(r.steps(), months);
        if (days.signum() > 0) {
            out.add(new Grant(d, months, days, validTo(r, d), key(r.ruleId(), d)));
        }
    }

    /** 0.5일 단위 소수 → 분수. 0.5일 단위가 아니면 IllegalArgumentException. */
    static LeaveDays halfDays(BigDecimal days) {
        BigDecimal twice = days.multiply(BigDecimal.valueOf(2));
        if (twice.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("일수는 0.5일 단위로 넣어 주세요");
        }
        return new LeaveDays(twice.longValueExact(), 2);
    }
}
