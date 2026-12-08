package com.glassehr.appointment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentLeavePeriodSource.Rule;
import com.glassehr.appointment.AppointmentLeavePeriodSource.Rules;
import com.glassehr.appointment.LeaveAttendancePeriods.Period;
import com.glassehr.appointment.LeaveAttendancePeriods.Treatment;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** #115 연차 출근율용 유형별 기간 조회. 근로기준법 제60조 제6항. */
class LeaveAttendancePeriodsTest {

    private static final String ENTER = "C001";
    private static final LocalDate Y2025_FROM = LocalDate.of(2025, 1, 1);
    private static final LocalDate Y2025_TO = LocalDate.of(2025, 12, 31);

    // 규칙 값은 V077 hr_leave_attendance_rule 기본 행과 같은 모양의 테스트 데이터(테스트 대상은 규칙 연결이지 규칙 값이 아니다)
    private static final Map<String, Rule> RULES = Map.of(
            "WORK_INJURY", new Rule("업무상 재해 휴업", "WORK_INJURY", Treatment.DEEMED_ATTENDANCE, "제1호"),
            "PARENTAL_LEAVE", new Rule("육아휴직", "PARENTAL_LEAVE", Treatment.DEEMED_ATTENDANCE, "제3호"),
            "PERSONAL", new Rule("개인 사유 휴직", "PERSONAL", Treatment.EXCLUDED, "행정해석"),
            "STUDY", new Rule("학업 휴직", "PERSONAL", Treatment.EXCLUDED, "행정해석"));

    private final AppointmentService appointments = mock(AppointmentService.class);
    private final Rules rules = enterCd -> RULES;
    private final AppointmentLeavePeriodSource source = new AppointmentLeavePeriodSource(appointments, rules);

    private static LeavePeriodView leave(long apptId, String start, String planned, String end, Long endedBy,
            String type) {
        return new LeavePeriodView(7L, apptId, LocalDate.parse(start), LocalDate.parse(planned), LocalDate.parse(end),
                endedBy, "사유", type);
    }

    @Test
    void 휴직_유형마다_규칙의_출근율_처리를_붙인다() {
        when(appointments.leavePeriods(ENTER, 7L, Y2025_FROM, Y2025_TO)).thenReturn(List.of(
                leave(1, "2025-03-01", "2025-05-31", "2025-05-31", null, "WORK_INJURY"),
                leave(2, "2025-07-01", "2025-08-31", "2025-08-31", null, "STUDY")));

        List<Period> got = new LeaveAttendancePeriods(List.of(source)).periods(ENTER, 7L, Y2025_FROM, Y2025_TO);

        assertThat(got).extracting(Period::typeCode, Period::processType, Period::treatment, Period::startDate,
                Period::endDate).containsExactly(
                        org.assertj.core.groups.Tuple.tuple("WORK_INJURY", "WORK_INJURY", Treatment.DEEMED_ATTENDANCE,
                                LocalDate.of(2025, 3, 1), LocalDate.of(2025, 5, 31)),
                        // 관리자가 만든 코드는 같은 처리방식의 규칙을 따른다
                        org.assertj.core.groups.Tuple.tuple("STUDY", "PERSONAL", Treatment.EXCLUDED,
                                LocalDate.of(2025, 7, 1), LocalDate.of(2025, 8, 31)));
        assertThat(got).allMatch(p -> p.source().equals(AppointmentLeavePeriodSource.SOURCE));
    }

    @Test
    void 연도_경계에_걸친_휴직은_조회_기간으로_자른다() {
        when(appointments.leavePeriods(ENTER, 7L, Y2025_FROM, Y2025_TO)).thenReturn(List.of(
                leave(1, "2024-11-01", "2026-02-28", "2026-02-28", null, "PARENTAL_LEAVE")));

        List<Period> got = new LeaveAttendancePeriods(List.of(source)).periods(ENTER, 7L, Y2025_FROM, Y2025_TO);

        assertThat(got).singleElement().satisfies(p -> {
            assertThat(p.startDate()).isEqualTo(Y2025_FROM);
            assertThat(p.endDate()).isEqualTo(Y2025_TO);
            assertThat(p.treatment()).isEqualTo(Treatment.DEEMED_ATTENDANCE);
        });
    }

    @Test
    void 휴직_중_퇴직하면_퇴직_발령_전날까지만_센다() {
        // 휴직 기간 종료일은 AppointmentHistory 가 퇴직 발령일 전날로 앞당겨 돌려준다
        when(appointments.leavePeriods(ENTER, 7L, Y2025_FROM, Y2025_TO)).thenReturn(List.of(
                leave(1, "2025-03-01", "2025-12-31", "2025-06-14", 9L, "PERSONAL")));

        List<Period> got = new LeaveAttendancePeriods(List.of(source)).periods(ENTER, 7L, Y2025_FROM, Y2025_TO);

        assertThat(got).singleElement().satisfies(p -> {
            assertThat(p.endDate()).isEqualTo(LocalDate.of(2025, 6, 14));
            assertThat(p.treatment()).isEqualTo(Treatment.EXCLUDED);
        });
    }

    @Test
    void 공급원_여럿의_겹치는_기간을_시작일_순으로_모두_돌려준다() {
        // 출산전후휴가(#36) 같은 다른 공급원은 같은 인터페이스로 들어온다
        LeaveAttendancePeriods.LeavePeriodSource maternity = (enterCd, empId, from, to) -> List.of(
                new Period(empId, "MATERNITY", 100, "MATERNITY", "출산전후휴가", "STATUTORY", Treatment.DEEMED_ATTENDANCE,
                        "제2호", LocalDate.of(2025, 1, 10), LocalDate.of(2025, 4, 9)));
        when(appointments.leavePeriods(ENTER, 7L, Y2025_FROM, Y2025_TO)).thenReturn(List.of(
                leave(1, "2025-04-01", "2025-12-31", "2025-12-31", null, "PARENTAL_LEAVE")));

        List<Period> got = new LeaveAttendancePeriods(List.of(source, maternity))
                .periods(ENTER, 7L, Y2025_FROM, Y2025_TO);

        assertThat(got).extracting(Period::source).containsExactly("MATERNITY", AppointmentLeavePeriodSource.SOURCE);
        assertThat(got.get(0).endDate()).isAfter(got.get(1).startDate());
    }

    @Test
    void 조회_기간과_겹치지_않는_기간은_뺀다() {
        LeaveAttendancePeriods.LeavePeriodSource outside = (enterCd, empId, from, to) -> List.of(
                new Period(empId, "X", 1, "X", "x", "X", Treatment.EXCLUDED, null,
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)));

        assertThat(new LeaveAttendancePeriods(List.of(outside)).periods(ENTER, 7L, Y2025_FROM, Y2025_TO)).isEmpty();
    }

    @Test
    void 휴직이_없으면_규칙을_읽지_않는다() {
        Rules spy = mock(Rules.class);
        when(appointments.leavePeriods(ENTER, 7L, Y2025_FROM, Y2025_TO)).thenReturn(List.of());

        assertThat(new AppointmentLeavePeriodSource(appointments, spy).periods(ENTER, 7L, Y2025_FROM, Y2025_TO))
                .isEmpty();
        verify(spy, never()).of(ENTER);
    }

    @Test
    void 규칙이_없는_휴직_유형은_드러낸다() {
        when(appointments.leavePeriods(ENTER, 7L, Y2025_FROM, Y2025_TO)).thenReturn(List.of(
                leave(1, "2025-03-01", "2025-03-31", "2025-03-31", null, "UNKNOWN")));

        assertThatThrownBy(() -> source.periods(ENTER, 7L, Y2025_FROM, Y2025_TO))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("UNKNOWN");
    }

    @Test
    void 조회_기간이_거꾸로면_거절한다() {
        assertThatThrownBy(() -> new LeaveAttendancePeriods(List.of(source))
                .periods(ENTER, 7L, Y2025_TO, Y2025_FROM)).isInstanceOf(AppointmentException.class);
    }
}
