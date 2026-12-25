package com.glassehr.attendance;

import com.glassehr.attendance.DailyAttendanceService.DayStatus;
import com.glassehr.attendance.WorkHoursCalculator.Leave;
import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import java.util.List;

/**
 * 한 사원의 월 근태 확정 일수(#427, V128). 급여 연계 자료 내보내기가 마감 확정본으로 쓴다. 새 판정 규칙은 없다:
 * 결근·반일 결근은 일별 출근·결근 판정(#114 {@link DailyAttendanceService#classify}), 지각·조퇴는 일별 집계 표시
 * (LATE·EARLY_LEAVE), 휴가는 일별 집계의 휴가 종류를 센다. 법정 수치 없음.
 *
 * @param leaveDays 종일 휴가 날 수(유급·무급 모두)
 * @param partialLeaveDays 반차·시간 단위 휴가가 있는 날 수
 */
public record MonthlyAttendanceDays(int absentDays, int halfAbsentDays, int lateDays, int earlyLeaveDays,
        int leaveDays, int partialLeaveDays) {

    /** 마감 때 쓰는 담당자 수정 반영(유효 값) 일별 집계 행을 센다. 한 사원의 행만 넘긴다. */
    public static MonthlyAttendanceDays count(List<DailyWorkSummaryRow> rows) {
        int absent = 0;
        int halfAbsent = 0;
        int late = 0;
        int early = 0;
        int leave = 0;
        int partial = 0;
        for (DailyWorkSummaryRow r : rows) {
            Leave l = null;
            if (r.leaveKind() != null) {
                LeaveKind kind = LeaveKind.valueOf(r.leaveKind());
                // 판정에는 종일·반일 구분만 쓰인다(유급 여부는 결근 수에 영향 없음).
                l = new Leave(kind, r.leaveMinutes() == null ? 0 : r.leaveMinutes(), true);
            }
            DayStatus status = DailyAttendanceService.classify(r, l);
            if (status == DayStatus.ABSENT) {
                absent++;
            } else if (status == DayStatus.HALF_DAY_ABSENT) {
                halfAbsent++;
            }
            if (status.scheduled() && l != null) {
                if (l.kind() == LeaveKind.FULL_DAY) {
                    leave++;
                } else {
                    partial++;
                }
            }
            if (hasIssue(r, WorkHoursService.ISSUE_LATE)) {
                late++;
            }
            if (hasIssue(r, WorkHoursService.ISSUE_EARLY_LEAVE)) {
                early++;
            }
        }
        return new MonthlyAttendanceDays(absent, halfAbsent, late, early, leave, partial);
    }

    private static boolean hasIssue(DailyWorkSummaryRow r, String issue) {
        return r.issues() != null && List.of(r.issues().split(",")).contains(issue);
    }
}
