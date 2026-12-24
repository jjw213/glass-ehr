package com.glassehr.overtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalException;
import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.WorkHoursService;
import com.glassehr.attendance.WorkPolicyRules;
import com.glassehr.attendance.WorkPolicyService;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.overtime.OvertimeDtos.CreateRequest;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 연장·휴일근로 사후 신청(#372). 법인 설정 값은 회사 운영 설정이라 테스트 값은 가짜 값이다. */
class OvertimePostRequestTest {

    static final long EMP = 7L;
    static final String ENTER = "C001";
    static final String OTHER = "C002";
    /** 2099-03-10 10:00 서울 */
    static final Clock CLOCK = Clock.fixed(Instant.parse("2099-03-10T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    static final LocalDate YESTERDAY = LocalDate.of(2099, 3, 9);

    OvertimeRequestRepository requests;
    ApprovalService approvals;
    EmployeeRepository employees;
    EnterSettingService settings;
    WorkPeriodGuard periods;
    WorkHoursService workHours;
    OvertimeService service;
    OvertimeRequest saved;

    @BeforeEach
    void setUp() {
        requests = mock(OvertimeRequestRepository.class);
        approvals = mock(ApprovalService.class);
        employees = mock(EmployeeRepository.class);
        WorkPolicyService policies = mock(WorkPolicyService.class);
        when(policies.forEmployee(any(), anyLong(), any())).thenReturn(WorkPolicyRules.SYSTEM_DEFAULT);
        OvertimeCompensationService compensation = mock(OvertimeCompensationService.class);
        when(compensation.decide(any(), any(), any(), any(), any()))
                .thenReturn(OvertimeCompensationService.Decision.PREMIUM);
        settings = mock(EnterSettingService.class);
        setting(ENTER, Map.of(EnterSettingKey.OVERTIME_REQUEST_TIMING, 1, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 7));
        setting(OTHER, Map.of(EnterSettingKey.OVERTIME_REQUEST_TIMING, 0, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 7));
        periods = mock(WorkPeriodGuard.class);
        workHours = mock(WorkHoursService.class);
        service = new OvertimeService(requests, mock(SpecialOvertimeAuthRepository.class), approvals, employees,
                policies, compensation, null, settings, periods, workHours,
                com.glassehr.attendance.WeekStartTestSupport.mondayStart(), CLOCK);
        when(employees.findForUpdate(any(), eq(EMP))).thenReturn(Optional.of(mock(Employee.class)));
        when(requests.saveAndFlush(any())).thenAnswer(inv -> {
            saved = inv.getArgument(0);
            ReflectionTestUtils.setField(saved, "requestId", 11L);
            return saved;
        });
        when(approvals.submit(any(), anyString(), eq(11L), any(), eq(EMP))).thenReturn(99L);
        // 어제 09:00~22:00 출퇴근 기록
        record(YESTERDAY, YESTERDAY.atTime(9, 0), YESTERDAY.atTime(22, 0));
    }

    /** 주어진 키는 그 값, 나머지 사후 설정은 기본값(기록 없음 거부, 결재선 사전과 같음). */
    private void setting(String enterCd, Map<EnterSettingKey, Integer> values) {
        for (EnterSettingKey k : List.of(EnterSettingKey.OVERTIME_REQUEST_TIMING,
                EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, EnterSettingKey.OVERTIME_POST_NO_RECORD,
                EnterSettingKey.OVERTIME_POST_APPROVAL_LINE)) {
            when(settings.value(eq(enterCd), eq(k), any())).thenReturn(values.getOrDefault(k, 0));
        }
    }

    /** 근무일 day 의 실제 출퇴근 기록(원시 타각 + 승인 정정). in 이 null 이면 기록 없음. */
    private void record(LocalDate day, LocalDateTime in, LocalDateTime out) {
        when(workHours.currentShift(any(), eq(EMP), eq(day))).thenReturn(new WorkHoursService.Shift(in, out));
    }

    private static AuthUser user(String enterCd) {
        AuthUser u = mock(AuthUser.class);
        when(u.enterCd()).thenReturn(enterCd);
        when(u.empId()).thenReturn(EMP);
        return u;
    }

    private static CreateRequest req(LocalDateTime start, LocalDateTime end) {
        return new CreateRequest(OvertimeRequest.Kind.OVERTIME, start, end, 0, "장애 대응");
    }

    @Test
    void 사후_허용_법인은_기한_안_마감_전_기록_범위_안이면_사후_신청을_받는다() {
        var v = service.create(req(YESTERDAY.atTime(19, 0), YESTERDAY.atTime(21, 0)), user(ENTER));
        assertThat(v.post()).isTrue();
        assertThat(v.noRecord()).isFalse();
        assertThat(saved.isPost()).isTrue();
        verify(approvals).submit(ENTER, "OVERTIME", 11L, "연장근로(사후) 2099-03-09 19:00~21:00", EMP);
        verify(periods).isLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2099, 3));
    }

    @Test
    void 사전_신청은_사후_허용_법인에서도_사전으로_저장되고_사후_검사를_하지_않는다() {
        var v = service.create(req(LocalDateTime.of(2099, 3, 10, 19, 0), LocalDateTime.of(2099, 3, 10, 21, 0)),
                user(ENTER));
        assertThat(v.post()).isFalse();
        verify(approvals).submit(ENTER, "OVERTIME", 11L, "연장근로 2099-03-10 19:00~21:00", EMP);
        verify(workHours, never()).currentShift(any(), anyLong(), any());
    }

    @Test
    void 기한이_지난_근무일은_거부한다() {
        LocalDate old = LocalDate.of(2099, 3, 2); // 3월 2일 + 7일 = 3월 9일 < 오늘 3월 10일
        assertThatThrownBy(() -> service.create(req(old.atTime(19, 0), old.atTime(21, 0)), user(ENTER)))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("7일 이내");
        // 경계: 3월 3일 + 7일 = 3월 10일(오늘)은 기한 안
        LocalDate edge = LocalDate.of(2099, 3, 3);
        record(edge, edge.atTime(9, 0), edge.atTime(22, 0));
        assertThat(service.create(req(edge.atTime(19, 0), edge.atTime(21, 0)), user(ENTER)).post()).isTrue();
    }

    @Test
    void 기한_0일이면_근무일_당일만_받는다() {
        setting(ENTER, Map.of(EnterSettingKey.OVERTIME_REQUEST_TIMING, 1, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 0));
        assertThatThrownBy(() -> service.create(req(YESTERDAY.atTime(19, 0), YESTERDAY.atTime(21, 0)), user(ENTER)))
                .hasMessageContaining("0일 이내");
        LocalDate today = LocalDate.of(2099, 3, 10);
        record(today, today.atTime(7, 0), today.atTime(9, 30));
        assertThat(service.create(req(today.atTime(7, 0), today.atTime(9, 0)), user(ENTER)).post()).isTrue();
    }

    @Test
    void 근태가_마감된_달의_근무일은_거부한다() {
        setting(ENTER, Map.of(EnterSettingKey.OVERTIME_REQUEST_TIMING, 1, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 31));
        LocalDate feb = LocalDate.of(2099, 2, 28);
        record(feb, feb.atTime(9, 0), feb.atTime(22, 0));
        when(periods.isLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2099, 2))).thenReturn(true);
        assertThatThrownBy(() -> service.create(req(feb.atTime(19, 0), feb.atTime(21, 0)), user(ENTER)))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("마감")
                .extracting("status").isEqualTo(HttpStatus.CONFLICT);
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 출퇴근_기록_밖의_시간은_거부한다() {
        assertThatThrownBy(() -> service.create(req(YESTERDAY.atTime(21, 0), YESTERDAY.atTime(23, 0)), user(ENTER)))
                .hasMessageContaining("출퇴근 기록(3/9 09:00~3/9 22:00) 밖");
        assertThatThrownBy(() -> service.create(req(YESTERDAY.atTime(8, 0), YESTERDAY.atTime(10, 0)), user(ENTER)))
                .hasMessageContaining("밖");
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 간주_방식이어도_집계_구간이_아니라_실제_출퇴근_기록으로_확인한다() {
        // 간주(SCHEDULE) 집계 구간은 근무일정(09:00~18:00)이지만 실제 기록은 09:00~22:00. 일정 밖 19:00~21:00도 받는다.
        var v = service.create(req(YESTERDAY.atTime(19, 0), YESTERDAY.atTime(21, 0)), user(ENTER));
        assertThat(v.noRecord()).isFalse();
        verify(workHours, never()).workSpansByDate(any(), anyLong(), any(), any());
    }

    @Test
    void 자정을_넘긴_전날_근무_안의_시간은_기록_안으로_받는다() {
        // 3/7 20:00 출근 ~ 3/8 04:00 퇴근(전날 출근일에 귀속). 3/8 자체 기록은 없다.
        LocalDate day = LocalDate.of(2099, 3, 8);
        record(day.minusDays(1), day.minusDays(1).atTime(20, 0), day.atTime(4, 0));
        record(day, null, null);
        var v = service.create(req(day.atTime(1, 0), day.atTime(3, 0)), user(ENTER));
        assertThat(v.post()).isTrue();
        assertThat(v.noRecord()).isFalse();
        // 전날 근무 밖(04:00 이후)은 거부
        assertThatThrownBy(() -> service.create(req(day.atTime(3, 0), day.atTime(5, 0)), user(ENTER)))
                .hasMessageContaining("밖");
    }

    @Test
    void 끝나지_않은_근로는_사후_신청할_수_없다() {
        LocalDate today = LocalDate.of(2099, 3, 10);
        record(today, today.atTime(7, 0), today.atTime(12, 0));
        assertThatThrownBy(() -> service.create(req(today.atTime(9, 0), today.atTime(11, 0)), user(ENTER)))
                .hasMessageContaining("끝난 근로만");
    }

    @Test
    void 기록이_없는_날은_기본_설정이면_거부하고_허용_설정이면_기록_없음으로_받는다() {
        LocalDate day = LocalDate.of(2099, 3, 8);
        record(day, null, null);
        assertThatThrownBy(() -> service.create(req(day.atTime(19, 0), day.atTime(21, 0)), user(ENTER)))
                .hasMessageContaining("출퇴근 기록이 없어");

        setting(ENTER, Map.of(EnterSettingKey.OVERTIME_REQUEST_TIMING, 1, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 7,
                EnterSettingKey.OVERTIME_POST_NO_RECORD, 1));
        var v = service.create(req(day.atTime(19, 0), day.atTime(21, 0)), user(ENTER));
        assertThat(v.post()).isTrue();
        assertThat(v.noRecord()).isTrue();
        assertThat(saved.isNoRecord()).isTrue();
    }

    @Test
    void 근무일로_이어지지_않는_전날_근무는_기록_없음_판단을_막지_않는다() {
        // 3/8 09:00~18:00 주간 근무만 있고 3/9 기록은 없다. 허용 설정이면 3/9 신청은 기록 없음으로 받는다.
        LocalDate day = LocalDate.of(2099, 3, 9);
        record(day.minusDays(1), day.minusDays(1).atTime(9, 0), day.minusDays(1).atTime(18, 0));
        record(day, null, null);
        setting(ENTER, Map.of(EnterSettingKey.OVERTIME_REQUEST_TIMING, 1, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 7,
                EnterSettingKey.OVERTIME_POST_NO_RECORD, 1));
        var v = service.create(req(day.atTime(19, 0), day.atTime(21, 0)), user(ENTER));
        assertThat(v.noRecord()).isTrue();

        // 기본 설정(기록 없음 거부)이면 범위 밖이 아니라 기록 없음으로 거부한다.
        setting(ENTER, Map.of(EnterSettingKey.OVERTIME_REQUEST_TIMING, 1, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 7));
        assertThatThrownBy(() -> service.create(req(day.atTime(19, 0), day.atTime(21, 0)), user(ENTER)))
                .hasMessageContaining("출퇴근 기록이 없어");
    }

    @Test
    void 사후_결재선을_따로_쓰는_법인은_사후_유형으로_올린다() {
        setting(ENTER, Map.of(EnterSettingKey.OVERTIME_REQUEST_TIMING, 1, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 7,
                EnterSettingKey.OVERTIME_POST_APPROVAL_LINE, 1));
        service.create(req(YESTERDAY.atTime(19, 0), YESTERDAY.atTime(21, 0)), user(ENTER));
        verify(approvals).submit(eq(ENTER), eq(OvertimePostApprovalHandler.REQUEST_TYPE), eq(11L), any(), eq(EMP));
        // 사전 신청은 그대로 사전 결재선
        service.create(req(LocalDateTime.of(2099, 3, 10, 19, 0), LocalDateTime.of(2099, 3, 10, 21, 0)), user(ENTER));
        verify(approvals).submit(eq(ENTER), eq("OVERTIME"), eq(11L), any(), eq(EMP));
    }

    @Test
    void 다른_법인의_설정이_섞이지_않는다() {
        // C001 은 사후 허용, C002 는 사전만: C002 사원의 사후 신청은 지금과 같이 거부된다.
        assertThatThrownBy(() -> service.create(req(YESTERDAY.atTime(19, 0), YESTERDAY.atTime(21, 0)), user(OTHER)))
                .hasMessageContaining("사전 신청이라");
        verify(settings, never()).value(eq(ENTER), any(), any());
        assertThat(service.requestPolicy(user(OTHER))).isEqualTo(new OvertimeDtos.RequestPolicyView(false, 0));
        assertThat(service.requestPolicy(user(ENTER))).isEqualTo(new OvertimeDtos.RequestPolicyView(true, 7));
    }

    @Test
    void 사후_신청_승인은_그_날_근무_집계를_다시_계산하고_사전_신청은_하지_않는다() {
        OvertimeLimitChecker limits = mock(OvertimeLimitChecker.class);
        OvertimeApprovalHandler handler = new OvertimeApprovalHandler(requests, employees, limits,
                mock(OvertimeCompensationService.class), periods, workHours, CLOCK);
        OvertimeRequest post = new OvertimeRequest(ENTER, EMP, OvertimeRequest.Kind.OVERTIME, YESTERDAY.atTime(19, 0),
                YESTERDAY.atTime(21, 0), 0, "사유", LocalDateTime.of(2099, 3, 10, 9, 0));
        post.markPost(false);
        when(requests.findForUpdate(ENTER, 11L)).thenReturn(Optional.of(post));
        handler.onApproved(ENTER, 11L);
        // 한도 검사 전에 최신 실근로로 다시 계산하고(리뷰), 승인 뒤 승인 신청을 반영해 한 번 더 계산한다.
        InOrder order = inOrder(workHours, limits);
        order.verify(workHours).recalculate(ENTER, EMP, YESTERDAY, YESTERDAY, "OVERTIME-null");
        order.verify(limits).check(ENTER, post);
        order.verify(workHours).recalculate(ENTER, EMP, YESTERDAY, YESTERDAY, "OVERTIME-null");

        OvertimeRequest pre = new OvertimeRequest(ENTER, EMP, OvertimeRequest.Kind.OVERTIME,
                LocalDateTime.of(2099, 3, 11, 19, 0), LocalDateTime.of(2099, 3, 11, 21, 0), 0, "사유",
                LocalDateTime.of(2099, 3, 10, 9, 0));
        when(requests.findForUpdate(ENTER, 12L)).thenReturn(Optional.of(pre));
        handler.onApproved(ENTER, 12L);
        verify(limits).check(ENTER, pre);
        verify(workHours, never()).recalculate(eq(ENTER), eq(EMP), eq(LocalDate.of(2099, 3, 11)), any(), any());
    }

    @Test
    void 사후_결재_유형은_같은_반영_흐름을_쓴다() {
        OvertimeApprovalHandler base = mock(OvertimeApprovalHandler.class);
        OvertimePostApprovalHandler h = new OvertimePostApprovalHandler(base);
        assertThat(h.requestType()).isEqualTo("OVERTIME_POST");
        h.onApproved(ENTER, 11L);
        h.onRejected(ENTER, 12L);
        h.onWithdrawn(ENTER, 13L);
        verify(base).onApproved(ENTER, 11L);
        verify(base).onRejected(ENTER, 12L);
        verify(base).onWithdrawn(ENTER, 13L);
    }
}
