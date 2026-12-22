package com.glassehr.attendance;

import java.util.Locale;
import java.util.function.Function;

/**
 * 담당자가 고칠 수 있는 일별 근무 집계 항목(#315, V109 work_summary_override.item). attendance_daily_summary 의
 * 분 단위 열과 하나씩 대응한다. 인정 근로시간(recognized)은 시간 분류(소정·법내 초과·연장·휴일·휴일 초과)의 합이라
 * 따로 고치지 않고 유효 값으로 다시 더한다.
 */
public enum WorkSummaryOverrideItem {
    WORKED("실근로", DailyWorkSummaryRow::workedMinutes),
    REGULAR("소정", DailyWorkSummaryRow::regularMinutes),
    EXTRA("법내 초과", DailyWorkSummaryRow::extraMinutes),
    OVERTIME("연장", DailyWorkSummaryRow::overtimeMinutes),
    NIGHT("야간", DailyWorkSummaryRow::nightMinutes),
    HOLIDAY("휴일", DailyWorkSummaryRow::holidayMinutes),
    HOLIDAY_EXCESS("휴일 초과", DailyWorkSummaryRow::holidayExcessMinutes);

    private final String label;
    private final Function<DailyWorkSummaryRow, Integer> calc;

    WorkSummaryOverrideItem(String label, Function<DailyWorkSummaryRow, Integer> calc) {
        this.label = label;
        this.calc = calc;
    }

    public String label() {
        return label;
    }

    /** 계산값(분). 행에 값이 없으면 0. */
    public int calcOf(DailyWorkSummaryRow row) {
        Integer v = calc.apply(row);
        return v == null ? 0 : v;
    }

    /** 코드(OVERTIME) 또는 화면 이름(연장). 모르면 null. */
    public static WorkSummaryOverrideItem parse(String s) {
        if (s == null) {
            return null;
        }
        String t = s.strip();
        for (WorkSummaryOverrideItem i : values()) {
            if (i.name().equals(t.toUpperCase(Locale.ROOT)) || i.label.equals(t)) {
                return i;
            }
        }
        return null;
    }
}
