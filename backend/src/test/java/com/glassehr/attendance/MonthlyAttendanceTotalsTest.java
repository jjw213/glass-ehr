package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 월 근태 확정 합계(#39): 일별 집계 시간 분류를 그대로 더한다(법령 수치 계산 없음). */
class MonthlyAttendanceTotalsTest {

    static DailyWorkSummaryRow row(long empId, String date, String dayKind, Integer leave, int regular, int extra,
            int overtime, int night, int holiday, int holidayExcess) {
        return row(empId, date, dayKind, 1L, leave, regular, extra, overtime, night, holiday, holidayExcess);
    }

    private static DailyWorkSummaryRow row(long empId, String date, String dayKind, Long patternId, Integer leave,
            int regular, int extra, int overtime, int night, int holiday, int holidayExcess) {
        return new DailyWorkSummaryRow(empId, LocalDate.parse(date), dayKind, patternId, 480, null, leave, null, null, 0,
                regular + extra + overtime + holiday + holidayExcess, regular, extra, overtime, night, holiday,
                holidayExcess, null, null, null, null, null, "T", null);
    }

    @Test
    void 시간_분류와_일수를_더한다() {
        List<DailyWorkSummaryRow> rows = List.of(
                row(7, "2026-11-02", "WORKDAY", 0, 480, 0, 120, 60, 0, 0),
                row(7, "2026-11-03", "WORKDAY", 480, 0, 0, 0, 0, 0, 0), // 종일 휴가: 소정근로일이지만 근로일 아님
                row(7, "2026-11-04", "WORKDAY", 240, 240, 30, 0, 0, 0, 0),
                row(7, "2026-11-08", "HOLIDAY", 0, 0, 0, 0, 0, 480, 60),
                row(7, "2026-11-07", "OFFDAY", 0, 0, 0, 0, 0, 0, 0));
        MonthlyAttendanceTotals t = MonthlyAttendanceTotals.sum(7, rows);
        assertThat(t).isEqualTo(new MonthlyAttendanceTotals(7, 3, 3, 720, 480 + 120 + 240 + 30 + 480 + 60, 720, 30,
                120, 60, 480, 60));
    }

    @Test
    void 행이_없으면_모두_0이고_null은_0으로_본다() {
        assertThat(MonthlyAttendanceTotals.sum(7, List.of()))
                .isEqualTo(new MonthlyAttendanceTotals(7, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0));
        assertThat(MonthlyAttendanceTotals.sum(7, List.of(row(7, "2026-11-02", "WORKDAY", null, 0, 0, 0, 0, 0, 0)))
                .leaveMinutes()).isZero();
    }

    @Test
    void 근무유형_미배정일은_소정근로일수에서_제외한다() {
        DailyWorkSummaryRow unassigned = row(7, "2026-11-02", "WORKDAY", null, 0, 0, 0, 0, 0, 0, 0);

        assertThat(MonthlyAttendanceTotals.sum(7, List.of(unassigned)).scheduledDays()).isZero();
    }

    @Test
    void 다른_사원_행이_섞이면_거부한다() {
        assertThatThrownBy(() -> MonthlyAttendanceTotals.sum(7, List.of(row(8, "2026-11-02", "WORKDAY", 0, 480, 0,
                0, 0, 0, 0)))).isInstanceOf(IllegalArgumentException.class);
    }
}
