package com.glassehr.attendance;

import java.util.List;

/**
 * 한 사원의 월 근태 확정 합계(#39, V083 attendance_month_close_emp). 일별 집계(#29)의 시간 분류를 그대로 더한다 — 새 분류·
 * 법령 수치 계산은 없다. 근로기준법 제48조 제1항·같은 법 시행령 제27조(임금대장 기재사항: 근로일수, 근로시간수,
 * 연장·야간·휴일근로 시간수)를 급여 모듈이 이 값으로 적는다. 시간은 분 단위 정수.
 *
 * @param scheduledDays 소정근로일(day_kind WORKDAY) 수
 * @param workedDays 근로일수: 인정 근로시간이 있는 날(휴일근로일 포함)
 * @param recognizedMinutes 근로시간수 = regular + extra + overtime + holiday + holidayExcess
 */
public record MonthlyAttendanceTotals(long empId, int scheduledDays, int workedDays, int leaveMinutes,
        int recognizedMinutes, int regularMinutes, int extraMinutes, int overtimeMinutes, int nightMinutes,
        int holidayMinutes, int holidayExcessMinutes) {

    static final String WORKDAY = "WORKDAY";

    /** 한 사원의 그 월 일별 집계 행을 더한다. 다른 사원 행이 섞이면 IllegalArgumentException. */
    public static MonthlyAttendanceTotals sum(long empId, List<DailyWorkSummaryRow> rows) {
        int scheduled = 0;
        int worked = 0;
        int leave = 0;
        int regular = 0;
        int extra = 0;
        int overtime = 0;
        int night = 0;
        int holiday = 0;
        int holidayExcess = 0;
        for (DailyWorkSummaryRow r : rows) {
            if (r.empId() == null || r.empId() != empId) {
                throw new IllegalArgumentException("다른 사원의 집계 행이에요: " + r.empId());
            }
            if (r.patternId() != null && WORKDAY.equals(r.dayKind())) {
                scheduled++;
            }
            int dayRegular = n(r.regularMinutes());
            int dayExtra = n(r.extraMinutes());
            int dayOvertime = n(r.overtimeMinutes());
            int dayHoliday = n(r.holidayMinutes());
            int dayHolidayExcess = n(r.holidayExcessMinutes());
            if (dayRegular + dayExtra + dayOvertime + dayHoliday + dayHolidayExcess > 0) {
                worked++;
            }
            leave += n(r.leaveMinutes());
            regular += dayRegular;
            extra += dayExtra;
            overtime += dayOvertime;
            night += n(r.nightMinutes());
            holiday += dayHoliday;
            holidayExcess += dayHolidayExcess;
        }
        return new MonthlyAttendanceTotals(empId, scheduled, worked, leave,
                regular + extra + overtime + holiday + holidayExcess, regular, extra, overtime, night, holiday,
                holidayExcess);
    }

    private static int n(Integer v) {
        return v == null ? 0 : v;
    }
}
