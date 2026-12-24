package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.AttendanceTypeRequestDtos.CancelRequest;
import com.glassehr.attendance.AttendanceTypeRequestDtos.CreateRequest;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import com.glassehr.auth.AuthUser;
import com.glassehr.code.AttendanceCodeService;
import com.glassehr.code.AttendanceTypeDetail;
import com.glassehr.code.AttendanceTypeDetailRepository;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.code.WorkRecognition;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 근태 구분 신청(#374) 검증: 겹침 거부, 마감 월 신청·취소 거부. 날짜·코드는 가짜 값(2099-03-02 월요일). */
class AttendanceTypeRequestServiceTest {

    private static final String ENTER = "C001";
    private static final long EMP = 7L;
    private static final LocalDate MON = LocalDate.of(2099, 3, 2);

    private final AttendanceTypeRequestRepository requests = mock(AttendanceTypeRequestRepository.class);
    private final AttendanceTypeCancelRepository cancels = mock(AttendanceTypeCancelRepository.class);
    private final CommonCodeRepository codes = mock(CommonCodeRepository.class);
    private final AttendanceTypeDetailRepository details = mock(AttendanceTypeDetailRepository.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final ApprovalService approvals = mock(ApprovalService.class);
    private final WorkHoursService workHours = mock(WorkHoursService.class);
    private final LeaveRequestRepository leaveRequests = mock(LeaveRequestRepository.class);
    private final LeaveRequestDayRepository leaveDays = mock(LeaveRequestDayRepository.class);
    private final AttendanceExceptionRequestRepository exceptions = mock(AttendanceExceptionRequestRepository.class);
    private final WorkPeriodGuard periods = mock(WorkPeriodGuard.class);
    private AttendanceTypeRequestService service;
    private final AuthUser me = new AuthUser("TN1", ENTER, ENTER, "u", EMP, Set.of("EMPLOYEE"), Set.of(), Set.of(),
            "127.0.0.1");

    @BeforeEach
    void setUp() {
        service = new AttendanceTypeRequestService(requests, cancels, codes, details, employees, approvals, workHours,
                leaveRequests, leaveDays, exceptions, periods,
                Clock.fixed(Instant.parse("2099-03-01T01:00:00Z"), WorkHoursService.SEOUL));
        CommonCode code = mock(CommonCode.class);
        when(code.getCode()).thenReturn("T1");
        when(code.getCodeName()).thenReturn("가짜출장");
        when(code.isActive()).thenReturn(true);
        when(code.getProcessType()).thenReturn(AttendanceCodeService.WORK);
        when(codes.findByEnterCdAndGroupCodeAndCode(ENTER, CodeGroups.ATTENDANCE_TYPE, "T1"))
                .thenReturn(Optional.of(code));
        AttendanceTypeDetail detail = mock(AttendanceTypeDetail.class);
        when(detail.isApprovalRequired()).thenReturn(true);
        when(detail.allows(any())).thenReturn(true);
        when(details.findByEnterCdAndCode(ENTER, "T1")).thenReturn(Optional.of(detail));
        Employee e = mock(Employee.class);
        when(e.getHireDate()).thenReturn(LocalDate.of(2099, 1, 1));
        when(employees.findForUpdate(ENTER, EMP)).thenReturn(Optional.of(e));
        when(workHours.scheduledDays(eq(ENTER), eq(EMP), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            return from.datesUntil(to.plusDays(1))
                    .map(d -> new WorkHoursService.ScheduledDay(d, DayKind.WORKDAY, true, 480)).toList();
        });
        when(requests.saveAndFlush(any())).thenAnswer(inv -> {
            AttendanceTypeRequest r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "requestId", 11L);
            return r;
        });
    }

    private static CreateRequest req(WorkRecognition.Unit unit, AttendanceTypeRequest.HalfPart half, Integer s,
            Integer e) {
        return new CreateRequest(null, "T1", MON, MON, unit, half, s, e, "가짜장소", "가짜사유", null);
    }

    private static AttendanceTypeRequest existing(WorkRecognition.Unit unit, AttendanceTypeRequest.HalfPart half,
            Integer s, Integer e) {
        return new AttendanceTypeRequest(ENTER, EMP, "T1", MON, MON, unit, half, s, e, null, "가짜사유", null, null,
                MON.atStartOfDay());
    }

    @Test
    void 겹치지_않으면_결재로_올린다() {
        when(requests.findOverlapping(eq(ENTER), eq(EMP), any(), any(), any())).thenReturn(List.of(
                existing(WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.PM, null, null)));
        service.create(me, req(WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.AM, null, null));
        verify(approvals).submit(eq(ENTER), eq(AttendanceTypeApprovalHandler.REQUEST_TYPE), eq(11L), anyString(),
                eq(EMP));
    }

    @Test
    void 같은_날_다른_근태_구분과_시간이_겹치면_거부() {
        when(requests.findOverlapping(eq(ENTER), eq(EMP), any(), any(), any())).thenReturn(List.of(
                existing(WorkRecognition.Unit.HOUR, null, 13 * 60, 15 * 60)));
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.HOUR, null, 14 * 60, 16 * 60)))
                .isInstanceOf(AttendanceException.class)
                .satisfies(ex -> assertThat(((AttendanceException) ex).status()).isEqualTo(HttpStatus.CONFLICT));
        // 끝과 시작이 맞닿으면 겹치지 않는다
        service.create(me, req(WorkRecognition.Unit.HOUR, null, 15 * 60, 16 * 60));
        verify(approvals).submit(eq(ENTER), any(), anyLong(), anyString(), eq(EMP));
    }

    @Test
    void 자정을_넘는_시간_신청은_이웃_날짜_신청과도_겹침을_검사한다() {
        // 전날 22:00~다음 날 02:00 = 오늘 00:00~02:00 이라 오늘 01:00~03:00 과 겹친다
        AttendanceTypeRequest prev = new AttendanceTypeRequest(ENTER, EMP, "T1", MON.minusDays(1), MON.minusDays(1),
                WorkRecognition.Unit.HOUR, null, 22 * 60, 26 * 60, null, "가짜사유", null, null, MON.atStartOfDay());
        when(requests.findOverlapping(ENTER, EMP, MON.minusDays(1), MON.plusDays(1),
                AttendanceTypeRequestService.ACTIVE)).thenReturn(List.of(prev));
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.HOUR, null, 60, 3 * 60)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("근태 구분");
        // 맞닿으면(02:00 시작) 겹치지 않고, 이웃 날짜의 시간 신청은 종일 신청과 겹치지 않는다
        service.create(me, req(WorkRecognition.Unit.HOUR, null, 2 * 60, 4 * 60));
        service.create(me, req(WorkRecognition.Unit.DAY, null, null, null));
        verify(approvals, times(2)).submit(eq(ENTER), any(), anyLong(), anyString(), eq(EMP));
    }

    @Test
    void 오늘_자정을_넘는_시간_신청은_다음_날_신청과_겹치면_거부() {
        AttendanceTypeRequest next = new AttendanceTypeRequest(ENTER, EMP, "T1", MON.plusDays(1), MON.plusDays(1),
                WorkRecognition.Unit.HOUR, null, 0, 4 * 60, null, "가짜사유", null, null, MON.atStartOfDay());
        when(requests.findOverlapping(ENTER, EMP, MON.minusDays(1), MON.plusDays(1),
                AttendanceTypeRequestService.ACTIVE)).thenReturn(List.of(next));
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.HOUR, null, 22 * 60, 26 * 60)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("근태 구분");
        service.create(me, req(WorkRecognition.Unit.HOUR, null, 20 * 60, 24 * 60));
        verify(approvals).submit(eq(ENTER), any(), anyLong(), anyString(), eq(EMP));
    }

    /** 야간 근무일정 22:00~다음 날 07:00 — 날마다 근무일정 구간. */
    private void nightSchedule() {
        when(workHours.scheduleSpans(eq(ENTER), eq(EMP), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            java.util.Map<LocalDate, WorkHoursCalculator.Interval> spans = new java.util.HashMap<>();
            from.datesUntil(to.plusDays(1)).forEach(d -> spans.put(d, new WorkHoursCalculator.Interval(
                    d.atTime(22, 0), d.plusDays(1).atTime(7, 0))));
            return spans;
        });
    }

    @Test
    void 야간_근무일정의_전날_종일_신청은_오늘_새벽_시간_신청과_겹치면_거부() {
        nightSchedule();
        AttendanceTypeRequest prev = new AttendanceTypeRequest(ENTER, EMP, "T1", MON.minusDays(1), MON.minusDays(1),
                WorkRecognition.Unit.DAY, null, null, null, null, "가짜사유", null, null, MON.atStartOfDay());
        when(requests.findOverlapping(ENTER, EMP, MON.minusDays(1), MON.plusDays(1),
                AttendanceTypeRequestService.ACTIVE)).thenReturn(List.of(prev));
        // 전날 종일 = 전날 22:00~오늘 07:00 이라 오늘 00:00~02:00 과 겹친다
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.HOUR, null, 0, 2 * 60)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("근태 구분");
        // 07:00 에 맞닿으면 겹치지 않고, 오늘 종일(오늘 22:00~)도 전날 종일과 겹치지 않는다
        service.create(me, req(WorkRecognition.Unit.HOUR, null, 7 * 60, 8 * 60));
        service.create(me, req(WorkRecognition.Unit.DAY, null, null, null));
        verify(approvals, times(2)).submit(eq(ENTER), any(), anyLong(), anyString(), eq(EMP));
    }

    @Test
    void 야간_근무일정의_오늘_종일_반일_신청은_다음_날_새벽_시간_신청과_겹치면_거부() {
        nightSchedule();
        AttendanceTypeRequest next = new AttendanceTypeRequest(ENTER, EMP, "T1", MON.plusDays(1), MON.plusDays(1),
                WorkRecognition.Unit.HOUR, null, 0, 2 * 60, null, "가짜사유", null, null, MON.atStartOfDay());
        when(requests.findOverlapping(ENTER, EMP, MON.minusDays(1), MON.plusDays(1),
                AttendanceTypeRequestService.ACTIVE)).thenReturn(List.of(next));
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.DAY, null, null, null)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("근태 구분");
        assertThatThrownBy(() -> service.create(me,
                req(WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.PM, null, null)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("근태 구분");
        verify(approvals, never()).submit(any(), any(), anyLong(), anyString(), anyLong());
    }

    @Test
    void 같은_날_휴가와_겹치면_거부하고_반대쪽_반차와는_겹치지_않는다() {
        LeaveRequest leave = mock(LeaveRequest.class);
        when(leave.getRequestId()).thenReturn(5L);
        when(leaveRequests.findOverlapping(eq(ENTER), eq(List.of(EMP)), any(), any(), any()))
                .thenReturn(List.of(leave));
        LeaveRequestDay day = mock(LeaveRequestDay.class);
        when(day.getLeaveDate()).thenReturn(MON);
        when(day.getLeaveKind()).thenReturn(LeaveKind.HALF_DAY_AM);
        when(leaveDays.findDays(eq(ENTER), eq(List.of(5L)), any(), any())).thenReturn(List.of(day));

        assertThatThrownBy(() -> service.create(me,
                req(WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.AM, null, null)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("휴가");
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.DAY, null, null, null)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("휴가");
        service.create(me, req(WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.PM, null, null));
        verify(approvals).submit(eq(ENTER), any(), anyLong(), anyString(), eq(EMP));
    }

    @Test
    void 외부_근태_가져오기로_넣은_근태_구분과_겹치면_거부하고_반대쪽_반일과는_겹치지_않는다() {
        // #399 리뷰: 종일 SCHEDULE 을 가져온 뒤 같은 날 종일 NONE 을 신청하면 집계가 가져온 구간을 다시 채운다
        when(workHours.typeUses(eq(ENTER), eq(EMP), any(), any())).thenReturn(List.of(
                new DailyWorkSummaryMapper.TypeUse(MON, "DAY", null, "SCHEDULE", "N")));
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.DAY, null, null, null)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("외부 근태 가져오기");
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.HOUR, null, 9 * 60, 10 * 60)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("외부 근태 가져오기");

        when(workHours.typeUses(eq(ENTER), eq(EMP), any(), any())).thenReturn(List.of(
                new DailyWorkSummaryMapper.TypeUse(MON, "HALF_AM", null, "SCHEDULE", "N")));
        assertThatThrownBy(() -> service.create(me,
                req(WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.AM, null, null)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("외부 근태 가져오기");
        service.create(me, req(WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.PM, null, null));
        verify(approvals).submit(eq(ENTER), any(), anyLong(), anyString(), eq(EMP));
    }

    @Test
    void 야간_근무일정의_전날_가져온_근태_구분은_오늘_새벽_시간_신청과_겹치면_거부() {
        nightSchedule();
        when(workHours.typeUses(eq(ENTER), eq(EMP), any(), any())).thenReturn(List.of(
                new DailyWorkSummaryMapper.TypeUse(MON.minusDays(1), "HOUR", 60, "SCHEDULE", "N")));
        // 전날 가져온 구분 = 전날 근무일정 22:00~오늘 07:00 을 덮어 오늘 00:00~02:00 과 겹친다
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.HOUR, null, 0, 2 * 60)))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("외부 근태 가져오기");
        service.create(me, req(WorkRecognition.Unit.HOUR, null, 7 * 60, 8 * 60));
        verify(approvals).submit(eq(ENTER), any(), anyLong(), anyString(), eq(EMP));
    }

    @Test
    void 가져오기_겹침은_직접_신청한_휴가_근태구분만_보고_가져온_휴가는_뺀다() {
        LeaveRequest own = mock(LeaveRequest.class);
        when(own.getRequestId()).thenReturn(5L);
        when(own.getImportBatchId()).thenReturn(null); // mock 기본값 0L 이 아닌, 직접 신청(묶음 번호 없음)
        LeaveRequest imported = mock(LeaveRequest.class);
        when(imported.getImportBatchId()).thenReturn(9L);
        when(leaveRequests.findOverlapping(eq(ENTER), eq(List.of(EMP)), any(), any(), any()))
                .thenReturn(List.of(own, imported));
        LeaveRequestDay day = mock(LeaveRequestDay.class);
        when(day.getLeaveDate()).thenReturn(MON);
        when(day.getLeaveKind()).thenReturn(LeaveKind.HALF_DAY_AM);
        when(leaveDays.findDays(eq(ENTER), eq(List.of(5L)), any(), any())).thenReturn(List.of(day));

        assertThat(service.importOverlap(ENTER, EMP, MON, WorkRecognition.Unit.DAY, null)).contains("휴가");
        assertThat(service.importOverlap(ENTER, EMP, MON, WorkRecognition.Unit.HALF_DAY,
                AttendanceTypeRequest.HalfPart.PM)).isNull();

        AttendanceTypeRequest hour = mock(AttendanceTypeRequest.class);
        when(hour.getUnit()).thenReturn(WorkRecognition.Unit.HOUR);
        when(hour.getStartMin()).thenReturn(600);
        when(hour.getEndMin()).thenReturn(660);
        when(hour.getFromDate()).thenReturn(MON);
        when(hour.getToDate()).thenReturn(MON);
        when(requests.findOverlapping(ENTER, EMP, MON.minusDays(1), MON.plusDays(1),
                AttendanceTypeRequestService.ACTIVE)).thenReturn(List.of(hour));
        when(leaveRequests.findOverlapping(eq(ENTER), eq(List.of(EMP)), any(), any(), any())).thenReturn(List.of());
        // 가져온 시간 단위는 시각이 없어 같은 날 시간 신청과 겹친다고 본다.
        assertThat(service.importOverlap(ENTER, EMP, MON, WorkRecognition.Unit.HOUR, null)).contains("근태 구분");
    }

    @Test
    void 가져오기_겹침은_자정을_넘겨_이어지는_전날_신청도_본다() {
        // 주간 근무일정 09:00~18:00. 전날 26:00~34:00(= 오늘 02:00~10:00) 시간 신청은 오늘 근무일정과 겹친다.
        when(workHours.scheduleSpans(eq(ENTER), eq(EMP), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            java.util.Map<LocalDate, WorkHoursCalculator.Interval> spans = new java.util.HashMap<>();
            from.datesUntil(to.plusDays(1)).forEach(d -> spans.put(d, new WorkHoursCalculator.Interval(
                    d.atTime(9, 0), d.atTime(18, 0))));
            return spans;
        });
        when(leaveRequests.findOverlapping(eq(ENTER), eq(List.of(EMP)), any(), any(), any())).thenReturn(List.of());
        AttendanceTypeRequest prev = new AttendanceTypeRequest(ENTER, EMP, "T1", MON.minusDays(1), MON.minusDays(1),
                WorkRecognition.Unit.HOUR, null, 26 * 60, 34 * 60, null, "가짜사유", null, null, MON.atStartOfDay());
        when(requests.findOverlapping(ENTER, EMP, MON.minusDays(1), MON.plusDays(1),
                AttendanceTypeRequestService.ACTIVE)).thenReturn(List.of(prev));
        assertThat(service.importOverlap(ENTER, EMP, MON, WorkRecognition.Unit.DAY, null)).contains("근태 구분");
        assertThat(service.importOverlap(ENTER, EMP, MON, WorkRecognition.Unit.HALF_DAY,
                AttendanceTypeRequest.HalfPart.PM)).contains("근태 구분");

        // 전날 20:00~24:00 은 오늘 근무일정(09:00~)에 닿지 않는다.
        AttendanceTypeRequest evening = new AttendanceTypeRequest(ENTER, EMP, "T1", MON.minusDays(1),
                MON.minusDays(1), WorkRecognition.Unit.HOUR, null, 20 * 60, 24 * 60, null, "가짜사유", null, null,
                MON.atStartOfDay());
        when(requests.findOverlapping(ENTER, EMP, MON.minusDays(1), MON.plusDays(1),
                AttendanceTypeRequestService.ACTIVE)).thenReturn(List.of(evening));
        assertThat(service.importOverlap(ENTER, EMP, MON, WorkRecognition.Unit.DAY, null)).isNull();
    }

    @Test
    void 가져올_휴가는_같은_날_근태_구분_신청과_휴가_신청과_같은_기준으로_겹침을_본다() {
        when(requests.findOverlapping(ENTER, EMP, MON, MON, AttendanceTypeRequestService.ACTIVE))
                .thenReturn(List.of(existing(WorkRecognition.Unit.DAY, null, null, null)));
        assertThat(service.importLeaveOverlap(ENTER, EMP, MON, LeaveKind.HALF_DAY_AM)).contains("근태 구분");

        when(requests.findOverlapping(ENTER, EMP, MON, MON, AttendanceTypeRequestService.ACTIVE))
                .thenReturn(List.of(existing(WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.PM,
                        null, null)));
        assertThat(service.importLeaveOverlap(ENTER, EMP, MON, LeaveKind.HALF_DAY_AM)).isNull();
        assertThat(service.importLeaveOverlap(ENTER, EMP, MON, LeaveKind.HALF_DAY_PM)).contains("근태 구분");
        assertThat(service.importLeaveOverlap(ENTER, EMP, MON, LeaveKind.FULL_DAY)).contains("근태 구분");
    }

    @Test
    void 마감된_달은_신청을_받지_않는다() {
        doThrow(new WorkPeriodException(HttpStatus.CONFLICT, "마감"))
                .when(periods).requireBefore(eq(ENTER), eq(WorkPeriodKind.ATTENDANCE_MONTH), eq(YearMonth.of(2099, 3)),
                        eq("REVIEW"), anyString());
        assertThatThrownBy(() -> service.create(me, req(WorkRecognition.Unit.DAY, null, null, null)))
                .isInstanceOf(WorkPeriodException.class);
        verify(requests, never()).saveAndFlush(any());
        verify(approvals, never()).submit(any(), any(), anyLong(), any(), anyLong());
    }

    @Test
    void 마감된_달은_승인된_신청의_취소도_받지_않는다() {
        AttendanceTypeRequest r = existing(WorkRecognition.Unit.DAY, null, null, null);
        ReflectionTestUtils.setField(r, "requestId", 11L);
        r.decide(AttendanceTypeRequest.Status.APPROVED, LocalDateTime.of(2099, 3, 1, 10, 0));
        when(requests.findForUpdate(ENTER, 11L)).thenReturn(Optional.of(r));
        doThrow(new WorkPeriodException(HttpStatus.CONFLICT, "마감"))
                .when(periods).requireBefore(eq(ENTER), eq(WorkPeriodKind.ATTENDANCE_MONTH), any(), any(), any());
        assertThatThrownBy(() -> service.cancel(me, 11L, new CancelRequest("가짜사유")))
                .isInstanceOf(WorkPeriodException.class);
        verify(cancels, never()).saveAndFlush(any());
    }

    @Test
    void 시간_휴가는_오전반일_오후반일_근태구분과도_겹친다() {
        // 시간 휴가는 근무일정 끝에서 빼므로 길면 앞 반까지 침범한다(#399 리뷰).
        assertThat(AttendanceTypeRequestService.leaveOverlaps(LeaveKind.HOURS, WorkRecognition.Unit.HALF_DAY,
                AttendanceTypeRequest.HalfPart.AM)).isTrue();
        assertThat(AttendanceTypeRequestService.leaveOverlaps(LeaveKind.HOURS, WorkRecognition.Unit.HALF_DAY,
                AttendanceTypeRequest.HalfPart.PM)).isTrue();
        // 서로 다른 반의 반차·반일은 그대로 함께 쓸 수 있다.
        assertThat(AttendanceTypeRequestService.leaveOverlaps(LeaveKind.HALF_DAY_PM, WorkRecognition.Unit.HALF_DAY,
                AttendanceTypeRequest.HalfPart.AM)).isFalse();
    }
}
