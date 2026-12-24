package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class MonthlyAttendanceDaysTest {

    private static DailyWorkSummaryRow row(String date, String dayKind, String leaveKind, Integer leaveMinutes,
            boolean punched, String issues) {
        LocalDate d = LocalDate.parse(date);
        return new DailyWorkSummaryRow(1L, d, dayKind, 1L, 480, leaveKind, leaveMinutes,
                punched ? d.atTime(9, 0) : null, punched ? d.atTime(18, 0) : null, 60, 0, 0, 0, 0, 0, 0, 0, 0,
                null, null, null, null, issues, "T", (LocalDateTime) null);
    }

    @Test
    void 일별_판정과_표시로_결근_지각_조퇴_휴가_일수를_센다() {
        MonthlyAttendanceDays d = MonthlyAttendanceDays.count(List.of(
                row("2026-11-02", "WORKDAY", null, null, true, "LATE"),
                row("2026-11-03", "WORKDAY", null, null, true, "LATE,EARLY_LEAVE"),
                row("2026-11-04", "WORKDAY", null, null, false, null), // 결근
                row("2026-11-05", "WORKDAY", "FULL_DAY", 480, false, null), // 종일 휴가
                row("2026-11-06", "WORKDAY", "HALF_DAY_AM", 240, false, null), // 반차 + 출근 없음 = 반일 결근
                row("2026-11-09", "WORKDAY", "HALF_DAY_PM", 240, true, null), // 반차 + 출근
                row("2026-11-07", "OFFDAY", null, null, false, null),
                row("2026-11-08", "HOLIDAY", null, null, false, null)));
        assertThat(d).isEqualTo(new MonthlyAttendanceDays(1, 1, 2, 1, 1, 2));
    }
}
