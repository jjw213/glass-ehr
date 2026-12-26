package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.AverageWageCalculator.Bonus;
import com.glassehr.payroll.AverageWageCalculator.Exclusion;
import com.glassehr.payroll.AverageWageCalculator.ExclusionReason;
import com.glassehr.payroll.AverageWageCalculator.Input;
import com.glassehr.payroll.AverageWageCalculator.Issue;
import com.glassehr.payroll.AverageWageCalculator.LeavePay;
import com.glassehr.payroll.AverageWageCalculator.LineState;
import com.glassehr.payroll.AverageWageCalculator.Result;
import com.glassehr.payroll.AverageWageCalculator.Source;
import com.glassehr.payroll.AverageWageCalculator.WageSegment;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 평균임금 부품의 '확인 필요' 경로(#463). 계산 정답 자체는 AverageWageFixtureTest(legal-fixtures)가 본다.
 * 여기 금액은 법정 값이 아닌 가상 입력이고, 개월 수 3 은 legal_rate 시드 값과 같은 입력값이다.
 */
class AverageWageCalculatorTest {

    private static final LocalDate OCC = LocalDate.of(2025, 10, 1);
    private static final LocalDate HIRE = LocalDate.of(2020, 1, 1);
    private static final BigDecimal ORDINARY = BigDecimal.valueOf(95000);

    private static WageSegment seg(String from, String to, long amount, Source s) {
        return new WageSegment(LocalDate.parse(from), LocalDate.parse(to), amount, s, null);
    }

    private static List<WageSegment> threeMonths(Source july, Source aug, Source sep) {
        return List.of(seg("2025-07-01", "2025-07-31", 3100000, july), seg("2025-08-01", "2025-08-31", 3100000, aug),
                seg("2025-09-01", "2025-09-30", 3000000, sep));
    }

    private static Result calc(List<WageSegment> wages, List<Bonus> bonuses, List<LeavePay> leaves,
            List<Exclusion> ex, BigDecimal ordinary) {
        return AverageWageCalculator.calculate(new Input(OCC, HIRE, 3, wages, bonuses, leaves, ex, ordinary));
    }

    private static List<String> codes(Result r) {
        return r.issues().stream().map(Issue::code).toList();
    }

    @Test
    void mixedSourcesAreSummedWithSourceKept() {
        Result r = calc(threeMonths(Source.OPENING, Source.EXTERNAL, Source.CALC), null, null, null, ORDINARY);

        assertThat(r.needsReview()).isFalse();
        assertThat(r.periodWage()).isEqualTo(9200000);
        assertThat(r.averageDaily()).isEqualByComparingTo("100000");
        assertThat(r.wages()).extracting(l -> l.segment().source())
                .containsExactly(Source.OPENING, Source.EXTERNAL, Source.CALC);
        assertThat(r.wages()).allMatch(l -> l.state() == LineState.COUNTED);
    }

    @Test
    void noWageInPeriodIsReviewNotError() {
        Result r = calc(List.of(), null, null, null, ORDINARY);

        assertThat(r.needsReview()).isTrue();
        assertThat(codes(r)).contains("MISSING_WAGE", "NO_WAGE");
        assertThat(r.averageDaily()).isNull();
        assertThat(r.finalDaily()).isNull();
        assertThat(r.period().from()).isEqualTo(LocalDate.of(2025, 7, 1));
        assertThat(r.totalDays()).isEqualTo(92);
    }

    @Test
    void missingMonthIsReviewWithProvisionalValue() {
        Result r = calc(threeMonths(Source.CALC, Source.CALC, Source.CALC).subList(0, 2), null, null, null, ORDINARY);

        assertThat(codes(r)).containsExactly("MISSING_WAGE");
        assertThat(r.issues().get(0).message()).startsWith("2025-09-01");
        assertThat(r.averageDaily()).isNotNull();
    }

    @Test
    void overlappingSourcesAreReview() {
        List<WageSegment> wages = new java.util.ArrayList<>(threeMonths(Source.CALC, Source.CALC, Source.CALC));
        wages.add(seg("2025-09-01", "2025-09-30", 3000000, Source.OPENING));

        assertThat(codes(calc(wages, null, null, null, ORDINARY))).containsExactly("OVERLAP");
    }

    @Test
    void monthPartlyOutsidePeriodIsReview() {
        // 퇴직일이 달 중간(사유 발생일 10-16)이면 7월 한 달 행은 기간(07-16~10-15)에 일부만 든다 — 나누는 규칙은 계약에 없음
        Result r = AverageWageCalculator.calculate(new Input(LocalDate.of(2025, 10, 16), HIRE, 3,
                List.of(seg("2025-07-01", "2025-07-31", 3100000, Source.CALC)), null, null, null, ORDINARY));

        assertThat(codes(r)).contains("PARTIAL_SEGMENT", "MISSING_WAGE");
        assertThat(r.wages().get(0).state()).isEqualTo(LineState.REVIEW);
    }

    @Test
    void exclusionCoveringPartOfWageRowIsReview() {
        Exclusion half = new Exclusion(LocalDate.of(2025, 7, 1), LocalDate.of(2025, 7, 15),
                ExclusionReason.CHILDCARE_LEAVE);
        Result r = calc(threeMonths(Source.CALC, Source.CALC, Source.CALC), null, null, List.of(half), ORDINARY);

        assertThat(codes(r)).containsExactly("PARTIAL_EXCLUSION");
        assertThat(r.excludedDays()).isEqualTo(15);
        assertThat(r.totalDays()).isEqualTo(77);
    }

    @Test
    void fullExclusionChainShiftsOccurrenceToFirstDay() {
        // 육아휴직(08-01~09-30)과 업무상 요양(06-01~07-31)이 이어져 기간 전부를 덮으면 그 최초일(06-01)을 사유 발생일로 본다
        List<Exclusion> ex = List.of(
                new Exclusion(LocalDate.of(2025, 8, 1), LocalDate.of(2025, 9, 30), ExclusionReason.CHILDCARE_LEAVE),
                new Exclusion(LocalDate.of(2025, 6, 1), LocalDate.of(2025, 7, 31), ExclusionReason.OCCUPATIONAL_INJURY));
        Result r = calc(List.of(seg("2025-03-01", "2025-03-31", 3100000, Source.CALC),
                seg("2025-04-01", "2025-04-30", 3000000, Source.CALC),
                seg("2025-05-01", "2025-05-31", 3100000, Source.CALC)), null, null, ex, ORDINARY);

        assertThat(r.needsReview()).isFalse();
        assertThat(r.period().shifted()).isTrue();
        assertThat(r.period().occurrenceUsed()).isEqualTo(LocalDate.of(2025, 6, 1));
        assertThat(r.period().from()).isEqualTo(LocalDate.of(2025, 3, 1));
        assertThat(r.totalDays()).isEqualTo(92);
        assertThat(r.averageDaily()).isEqualByComparingTo("100000");
    }

    @Test
    void hireOnOccurrenceDateHasNoPeriod() {
        Result r = AverageWageCalculator.calculate(new Input(OCC, OCC, 3, List.of(), null, null, null, ORDINARY));

        assertThat(codes(r)).containsExactly("NO_PERIOD");
        assertThat(r.period()).isNull();
    }

    @Test
    void bonusOutsideContractIsReviewAndNotAdded() {
        List<Bonus> bonuses = List.of(
                new Bonus(LocalDate.of(2025, 1, 10), 3680000, null, null),
                new Bonus(LocalDate.of(2025, 2, 10), 1000000, LocalDate.of(2023, 1, 1), LocalDate.of(2024, 12, 31)),
                new Bonus(LocalDate.of(2024, 9, 30), 500000, LocalDate.of(2023, 10, 1), LocalDate.of(2024, 9, 30)));
        Result r = calc(threeMonths(Source.CALC, Source.CALC, Source.CALC), bonuses, null, null, ORDINARY);

        assertThat(codes(r)).containsExactly("BONUS_REVIEW", "BONUS_REVIEW");
        assertThat(r.bonusAddition()).isEqualByComparingTo("0");
        assertThat(r.bonuses()).extracting(b -> b.included()).containsExactly(false, false, false);
    }

    @Test
    void bonusWithExclusionInLookbackIsReview() {
        Exclusion ex = new Exclusion(LocalDate.of(2025, 3, 1), LocalDate.of(2025, 3, 31),
                ExclusionReason.MATERNITY);
        Result r = calc(threeMonths(Source.CALC, Source.CALC, Source.CALC), List.of(new Bonus(LocalDate.of(2025, 1, 10),
                3680000, LocalDate.of(2024, 1, 1), LocalDate.of(2024, 12, 31))), null, List.of(ex), ORDINARY);

        assertThat(codes(r)).containsExactly("BONUS_REVIEW");
    }

    @Test
    void leavePayOutsideLookbackIsReview() {
        Result r = calc(threeMonths(Source.CALC, Source.CALC, Source.CALC), null,
                List.of(new LeavePay(LocalDate.of(2024, 9, 1), 368000, false)), null, ORDINARY);

        assertThat(codes(r)).containsExactly("LEAVE_PAY_REVIEW");
        assertThat(r.leaveAddition()).isEqualByComparingTo("0");
    }

    @Test
    void leavePayWithExclusionInLookbackIsReview() {
        Exclusion ex = new Exclusion(LocalDate.of(2025, 3, 1), LocalDate.of(2025, 3, 31),
                ExclusionReason.MATERNITY);
        Result r = calc(threeMonths(Source.CALC, Source.CALC, Source.CALC), null,
                List.of(new LeavePay(LocalDate.of(2025, 1, 10), 368000, false)), List.of(ex), ORDINARY);

        assertThat(codes(r)).containsExactly("LEAVE_PAY_REVIEW");
        assertThat(r.needsReview()).isTrue();
        assertThat(r.leaveAddition()).isEqualByComparingTo("0");
        assertThat(r.leavePays()).extracting(l -> l.included()).containsExactly(false);
    }

    @Test
    void missingOrdinaryWageKeepsAverageButNeedsReview() {
        Result r = calc(threeMonths(Source.CALC, Source.CALC, Source.CALC), null, null, null, null);

        assertThat(codes(r)).containsExactly("ORDINARY_MISSING");
        assertThat(r.ordinaryApplied()).isNull();
        assertThat(r.finalDaily()).isEqualByComparingTo("100000");
    }

    @Test
    void nonTerminatingDivisionKeepsDecimalWithoutWonRounding() {
        Result r = calc(List.of(seg("2025-07-01", "2025-07-31", 3100000, Source.CALC),
                seg("2025-08-01", "2025-08-31", 3100000, Source.CALC),
                seg("2025-09-01", "2025-09-30", 3000001, Source.CALC)), null, null, null, ORDINARY);

        // 9,200,001 ÷ 92 = 100000.0108695652…: 원 미만 처리 근거 미확인 — 소수 10자리 버림
        assertThat(r.averageDaily()).isEqualByComparingTo("100000.0108695652");
    }
}
