package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.appointment.LeaveAttendancePeriods;
import com.glassehr.attendance.AnnualLeaveRules.DateRange;
import com.glassehr.attendance.DailyAttendanceService.Day;
import com.glassehr.attendance.DailyAttendanceService.DayStatus;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 일별 판정·휴직 기간 → 연차 출근율 자료 변환. */
class AnnualLeaveAttendanceSourceTest {

    private static final LocalDate D1 = LocalDate.of(2025, 3, 3);
    private static final LocalDate D2 = D1.plusDays(1);
    private static final LocalDate D3 = D1.plusDays(2);

    private static LeaveAttendancePeriods.Period period(String process, LeaveAttendancePeriods.Treatment t) {
        return new LeaveAttendancePeriods.Period(1L, "APPOINTMENT_LEAVE", 9L, process, "유형", process, t, "근거", D2, D3);
    }

    @Test
    void 출근_결근은_소정근로일이고_휴일_휴무일은_아니다() {
        AnnualLeaveAttendanceSource.Input in = AnnualLeaveAttendanceSource.build(List.of(
                new Day(D1, DayStatus.PRESENT, null), new Day(D2, DayStatus.ABSENT, null),
                new Day(D3, DayStatus.HOLIDAY, null), new Day(D3.plusDays(1), DayStatus.OFF_DAY, null)), List.of());

        assertThat(in.unresolved()).isEmpty();
        assertThat(in.attendance().scheduledWorkDays()).containsExactlyInAnyOrder(D1, D2);
        assertThat(in.attendance().absentDays()).containsExactly(D2);
        assertThat(in.inputNotes()).isEmpty(); // 출산전후휴가 기간 공급(#36)이 연결되어 표시가 없다.
    }

    @Test
    void 승인된_법정휴가_기간은_출근_간주이고_무급일도_보류하지_않는다() {
        // tests/legal-fixtures/annual-leave.csv 출산전후휴가_출근간주·생리휴가_사용월_개근·가족돌봄휴가_사용월_개근
        AnnualLeaveAttendanceSource.Input in = AnnualLeaveAttendanceSource.build(List.of(
                new Day(D1, DayStatus.UNPAID_LEAVE, null), new Day(D2, DayStatus.PAID_LEAVE, null),
                new Day(D3, DayStatus.UNPAID_LEAVE, null)), List.of(), List.of(new DateRange(D1, D2)));

        assertThat(in.unresolved()).hasSize(1);
        assertThat(in.unresolved().get(0)).contains(D3.toString());
        assertThat(in.attendance().scheduledWorkDays()).containsExactlyInAnyOrder(D1, D2);
        assertThat(in.attendance().deemedAttendance()).containsExactly(new DateRange(D1, D2));
        assertThat(in.attendance().absentIn(new DateRange(D1, D2))).isZero();
    }

    @Test
    void 출근_간주_휴직의_결근은_출근으로_센다() {
        AnnualLeaveAttendanceSource.Input in = AnnualLeaveAttendanceSource.build(
                List.of(new Day(D2, DayStatus.ABSENT, null)),
                List.of(period("WORK_INJURY", LeaveAttendancePeriods.Treatment.DEEMED_ATTENDANCE)));

        assertThat(in.unresolved()).isEmpty();
        assertThat(in.attendance().deemedAttendance()).containsExactly(new DateRange(D2, D3));
        assertThat(in.attendance().absentIn(new DateRange(D1, D3))).isZero();
    }

    @Test
    void 승인된_유급휴가는_소정근로일이지만_결근일은_아니다() {
        AnnualLeaveAttendanceSource.Input in = AnnualLeaveAttendanceSource.build(
                List.of(new Day(D1, DayStatus.PAID_LEAVE, null)), List.of());

        assertThat(in.unresolved()).isEmpty();
        assertThat(in.attendance().scheduledWorkDays()).containsExactly(D1);
        assertThat(in.attendance().absentDays()).isEmpty();
    }

    @Test
    void 처리_기준이_없는_날과_제외_휴직은_보류_사유로_남긴다() {
        AnnualLeaveAttendanceSource.Input in = AnnualLeaveAttendanceSource.build(List.of(
                new Day(D1, DayStatus.HALF_DAY_ABSENT, null), new Day(D2, DayStatus.PAID_LEAVE, null),
                new Day(D3, DayStatus.UNPAID_LEAVE, null), new Day(D3.plusDays(1), DayStatus.NOT_SCHEDULED, null)),
                List.of(period("PERSONAL", LeaveAttendancePeriods.Treatment.EXCLUDED)));

        assertThat(in.unresolved()).hasSize(4);
        assertThat(in.unresolved().get(0)).contains("HALF_DAY_ABSENT");
        assertThat(in.unresolved().get(3)).contains("소정근로일 제외 휴직").contains("PERSONAL");
    }
}
