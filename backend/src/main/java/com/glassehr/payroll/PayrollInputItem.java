package com.glassehr.payroll;

import java.util.Optional;

/**
 * 급여 입력 원장 항목(#216, docs/common-parts-design.md 3.1). 코드는 계산식 변수 이름(formula.FormulaVariable)과 맞춰
 * 급여 계산이 같은 이름으로 읽는다. 급여 항목 관리(고객사 설정 항목)가 생기면 그 목록으로 넓힌다.
 * 단위가 없는(null) 항목은 금액(원 정수), 있으면 수량(분·일·건 정수)이다.
 */
public enum PayrollInputItem {
    /** 연장근로 분(근로기준법 제56조 제1항 가산 대상) — 근태 월 마감 확정본 */
    OVERTIME_MIN("연장근로", "MINUTE"),
    /** 야간근로 분(근로기준법 제56조 제3항) — 근태 월 마감 확정본 */
    NIGHT_MIN("야간근로", "MINUTE"),
    /** 휴일근로 8시간 이내 분(근로기준법 제56조 제2항 제1호) — 근태 월 마감 확정본 */
    HOLIDAY_MIN("휴일근로(8시간 이내)", "MINUTE"),
    /** 휴일근로 8시간 초과 분(근로기준법 제56조 제2항 제2호) — 근태 월 마감 확정본 */
    HOLIDAY_EXCESS_MIN("휴일근로(8시간 초과)", "MINUTE"),
    /** 사용기한이 지난 미사용 보상휴가 분(근로기준법 제57조: 임금 지급을 갈음한 휴가라 미사용분은 임금으로 지급) */
    COMP_LEAVE_EXPIRED_MIN("보상휴가 기한 경과 미사용", "MINUTE"),
    /**
     * 연차 미사용 일수(#426): 사용 기간이 지나 소멸한 연차(근로기준법 제60조 제7항, 제61조 촉진 완료분 제외)와 퇴직으로
     * 쓰지 못한 연차. 분수 일수라 quantity / quantity_den 으로 넣는다(V141).
     */
    ANNUAL_LEAVE_UNUSED_DAY("연차 미사용", "DAY"),
    /**
     * 4대보험 정산 금액(#418, 원): 건강보험 연말·퇴직 정산 등 공단이 고지한 근로자 부담 정산액을 담당자가 넣는다. 급여 계산이
     * 그 보험의 근로자 공제에 더한다(자동 정산은 범위 밖). 환급은 음수로 넣는다.
     */
    NATIONAL_PENSION_SETTLE("국민연금 정산", null),
    HEALTH_SETTLE("건강보험 정산", null),
    LONG_TERM_CARE_SETTLE("장기요양보험 정산", null),
    EMPLOYMENT_SETTLE("고용보험 정산", null);

    private final String label;
    private final String unit;

    PayrollInputItem(String label, String unit) {
        this.label = label;
        this.unit = unit;
    }

    public String label() {
        return label;
    }

    /** 수량 단위 코드(MINUTE·DAY·COUNT). 금액 항목이면 null. */
    public String unit() {
        return unit;
    }

    public boolean isAmount() {
        return unit == null;
    }

    /** 4대보험 정산 항목이면 그 보험 코드(pay_emp_insurance.insurance), 아니면 null. */
    public String settledInsurance() {
        return name().endsWith("_SETTLE") ? name().substring(0, name().length() - "_SETTLE".length()) : null;
    }

    public static Optional<PayrollInputItem> of(String code) {
        for (PayrollInputItem i : values()) {
            if (i.name().equals(code)) {
                return Optional.of(i);
            }
        }
        return Optional.empty();
    }
}
