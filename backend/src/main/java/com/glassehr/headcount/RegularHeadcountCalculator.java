package com.glassehr.headcount;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Map;
import java.util.Objects;

/**
 * 상시 사용하는 근로자 수 산정(#173). 계산만 하고 DB·법인 설정을 보지 않는다.
 * 산정 기간 개월 수와 미달 일수 비율은 legal_rate({@code REGULAR_HEADCOUNT_CALC_PERIOD_MONTHS}·
 * {@code REGULAR_HEADCOUNT_UNDER_DAYS_RATIO}, seed/legal_rate_scope.sql)에서 호출자가 읽어 넘긴다.
 * 정답: tests/legal-fixtures/regular-headcount-calc.csv (법령 데이터 PR #194).
 */
public final class RegularHeadcountCalculator {

    /** 판정 근거. fixture 의 '적용근거' 열과 같은 구분. */
    public enum Basis {
        /** 시행령 제7조의2 제1항 산식(연인원 ÷ 가동 일수)대로 판정. */
        BODY,
        /** 제2항: 평균은 기준 미만이지만 미달 일수가 가동 일수의 2분의 1 미만이라 적용. */
        EXCEPTION_UNDER_HALF,
        /** 제2항: 평균은 기준 이상이지만 미달 일수가 가동 일수의 2분의 1 이상이라 미적용. */
        EXCEPTION_HALF_OR_MORE
    }

    /** 산정 기간(양 끝 포함). */
    public record Period(LocalDate start, LocalDate end) {
    }

    /**
     * 한 기준(판정기준인원)에 대한 판정. average 는 화면 표시용(소수 둘째 자리 내림)이고 판정은 나눗셈 없이 곱셈으로 비교한다.
     */
    public record Judgement(int threshold, int operatingDays, long personDays, BigDecimal average, int underDays,
            boolean applies, Basis basis) {
    }

    private RegularHeadcountCalculator() {
    }

    /**
     * 근로기준법 시행령 제7조의2 제1항: 산정 사유 발생일 전 1개월(개월 수는 legal_rate). 사유 발생일은 넣지 않고
     * 직전 달의 같은 날부터 사유 발생일 전날까지. 대응일이 없는 월말은 그 달 말일(민법 제160조 제3항) — LocalDate.minusMonths 와 같다.
     */
    public static Period period(LocalDate reasonDate, int months) {
        Objects.requireNonNull(reasonDate, "reasonDate");
        if (months < 1) {
            throw new IllegalArgumentException("산정 기간은 1개월 이상이어야 해요: " + months);
        }
        return new Period(reasonDate.minusMonths(months), reasonDate.minusDays(1));
    }

    /** 가동일별 근로자 수로 판정한다. 가동 일수 = 일별 행 수, 연인원 = 합, 미달 일수 = 기준 미만인 날 수. */
    public static Judgement judgeDaily(Map<LocalDate, Integer> dailyCounts, int threshold, boolean underDaysRule,
            BigDecimal underDaysRatio) {
        long personDays = 0;
        int underDays = 0;
        for (int n : dailyCounts.values()) {
            if (n < 0) {
                throw new IllegalArgumentException("일별 근로자 수는 0 이상이어야 해요");
            }
            personDays += n;
            if (n < threshold) {
                underDays++;
            }
        }
        return judge(dailyCounts.size(), personDays, underDays, threshold, underDaysRule, underDaysRatio);
    }

    /**
     * 근로기준법 시행령 제7조의2 제1항: 상시근로자 수 = 연인원 ÷ 가동 일수(절사·반올림 규정 없음 → 곱셈으로 비교).
     * 제2항(underDaysRule 이 true 일 때만, 법 적용 기준 5명·10명): 일별로 기준에 미달한 일수가
     * 가동 일수의 2분의 1 미만이면 적용(제1호·제2호), 2분의 1 이상이면 미적용 — 평균과 결과가 다를 때만 예외로 표시한다.
     */
    public static Judgement judge(int operatingDays, long personDays, int underDays, int threshold,
            boolean underDaysRule, BigDecimal underDaysRatio) {
        if (operatingDays < 1) {
            throw new IllegalArgumentException("가동 일수가 없어 산정할 수 없어요");
        }
        if (threshold < 1 || personDays < 0 || underDays < 0 || underDays > operatingDays) {
            throw new IllegalArgumentException("산정 입력이 올바르지 않아요");
        }
        boolean bodyApplies = personDays >= (long) threshold * operatingDays;
        boolean applies = bodyApplies;
        Basis basis = Basis.BODY;
        if (underDaysRule) {
            Objects.requireNonNull(underDaysRatio, "underDaysRatio");
            boolean underLessThanHalf = BigDecimal.valueOf(underDays)
                    .compareTo(underDaysRatio.multiply(BigDecimal.valueOf(operatingDays))) < 0;
            if (underLessThanHalf != bodyApplies) {
                applies = underLessThanHalf;
                basis = underLessThanHalf ? Basis.EXCEPTION_UNDER_HALF : Basis.EXCEPTION_HALF_OR_MORE;
            }
        }
        BigDecimal average = BigDecimal.valueOf(personDays).divide(BigDecimal.valueOf(operatingDays), 2,
                RoundingMode.DOWN);
        return new Judgement(threshold, operatingDays, personDays, average, underDays, applies, basis);
    }

    /**
     * 법인 설정(정수 명)에 넣을 제안값. 평균의 정수 부분은 정수 기준과의 비교 결과를 그대로 지킨다(평균 ≥ b ⇔ 내림 ≥ b).
     * 제2항 예외로 결과가 뒤집힌 기준 b 가 있으면 그 결과가 법인 설정 비교(LegalScope)에서도 나오도록 b 또는 b-1 로 맞춘다.
     */
    public static int suggestedValue(long personDays, int operatingDays, Judgement exceptionBaseline) {
        int value = (int) Math.min(Integer.MAX_VALUE, personDays / operatingDays);
        if (exceptionBaseline != null && exceptionBaseline.basis() != Basis.BODY) {
            int b = exceptionBaseline.threshold();
            value = exceptionBaseline.applies() ? Math.max(value, b) : Math.min(value, b - 1);
        }
        return value;
    }
}
