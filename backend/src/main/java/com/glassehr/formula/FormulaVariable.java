package com.glassehr.formula;

import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 계산식에서 쓸 수 있는 변수 등록부(설계 docs/common-parts-design.md 2.2).
 * 고정 변수는 이 enum 상수, 급여 입력 원장 값은 {@code INPUT_<항목코드>}, 먼저 계산된 항목은 {@code ITEM_<항목코드>}.
 * 법정 수치(최저임금·가산율 등)는 변수로 노출하지 않는다.
 */
public enum FormulaVariable {
    ORDINARY_MONTHLY_WAGE(Unit.WON, Source.PAYROLL),
    ORDINARY_HOURLY_WAGE(Unit.WON, Source.PAYROLL),
    WEEKLY_CONTRACT_MIN(Unit.MINUTE, Source.EMPLOYMENT_CONTRACT),
    DAILY_CONTRACT_MIN(Unit.MINUTE, Source.WORK_PATTERN),
    WORKED_MIN(Unit.MINUTE, Source.ATTENDANCE_SUMMARY),
    OVERTIME_MIN(Unit.MINUTE, Source.ATTENDANCE_SUMMARY),
    NIGHT_MIN(Unit.MINUTE, Source.ATTENDANCE_SUMMARY),
    HOLIDAY_MIN(Unit.MINUTE, Source.ATTENDANCE_SUMMARY),
    WORK_DAYS(Unit.DAY, Source.ATTENDANCE_SUMMARY),
    ABSENT_DAYS(Unit.DAY, Source.ATTENDANCE_SUMMARY),
    TENURE_MONTHS(Unit.MONTH, Source.TENURE),
    TENURE_YEARS(Unit.YEAR, Source.TENURE),
    COMP_LEAVE_EXPIRED_MIN(Unit.MINUTE, Source.COMP_LEAVE);

    public static final String INPUT_PREFIX = "INPUT_";
    public static final String ITEM_PREFIX = "ITEM_";
    /** 신청서 양식 급여 연계(#298) 계산식에서만 쓰는 양식 숫자·금액 칸 값. {@code FORM_<칸 키 대문자>}. */
    public static final String FORM_PREFIX = "FORM_";
    private static final Pattern FORM_KEY = Pattern.compile("[A-Z][A-Z0-9_]{0,29}");
    private static final Pattern ITEM_CODE = Pattern.compile("[A-Z0-9][A-Z0-9_]{0,49}");

    public enum Unit {
        WON("원"), MINUTE("분"), DAY("일"), MONTH("개월"), YEAR("년"), ITEM("항목 단위");

        private final String label;

        Unit(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 변수 값을 주는 곳. 출처마다 {@link FormulaVariableProvider} 하나가 값을 준다. */
    public enum Source {
        PAYROLL, EMPLOYMENT_CONTRACT, WORK_PATTERN, ATTENDANCE_SUMMARY, TENURE, COMP_LEAVE, PAYROLL_INPUT, PAYROLL_ITEM,
        FORM_FIELD
    }

    /** 등록된 변수 하나(동적 변수 포함)의 단위·출처. */
    public record Definition(String name, Unit unit, Source source) {}

    private final Unit unit;
    private final Source source;

    FormulaVariable(Unit unit, Source source) {
        this.unit = unit;
        this.source = source;
    }

    public Unit unit() {
        return unit;
    }

    public Source source() {
        return source;
    }

    /** 이름이 등록된 변수면 정의를, 아니면 빈 값을 돌려준다. */
    public static Optional<Definition> lookup(String name) {
        for (FormulaVariable v : values()) {
            if (v.name().equals(name)) {
                return Optional.of(new Definition(name, v.unit, v.source));
            }
        }
        if (name.startsWith(INPUT_PREFIX) && ITEM_CODE.matcher(name.substring(INPUT_PREFIX.length())).matches()) {
            return Optional.of(new Definition(name, Unit.ITEM, Source.PAYROLL_INPUT));
        }
        if (name.startsWith(ITEM_PREFIX) && ITEM_CODE.matcher(name.substring(ITEM_PREFIX.length())).matches()) {
            return Optional.of(new Definition(name, Unit.WON, Source.PAYROLL_ITEM));
        }
        if (name.startsWith(FORM_PREFIX) && FORM_KEY.matcher(name.substring(FORM_PREFIX.length())).matches()) {
            return Optional.of(new Definition(name, Unit.ITEM, Source.FORM_FIELD));
        }
        return Optional.empty();
    }
}
