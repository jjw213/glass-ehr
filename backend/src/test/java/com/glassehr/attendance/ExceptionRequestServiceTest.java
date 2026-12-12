package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.AttendanceExceptionRequest.Kind;
import com.glassehr.attendance.AttendanceRecordPolicyService.RecordMode;
import com.glassehr.attendance.AttendanceRecordPolicyService.VersionView;
import com.glassehr.attendance.ExceptionRequestDtos.CreateRequest;
import com.glassehr.attendance.ExceptionRequestDtos.ExceptionView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 근태 예외 신청(결근·지각·조퇴, #285). 사원·날짜는 가짜 값(2099년). */
class ExceptionRequestServiceTest {

    private static final Instant NOW = Instant.parse("2099-03-02T00:00:30Z");
    private static final LocalDate DAY = LocalDate.of(2099, 2, 27);
    private static final String ENTER = "C001";

    private AttendanceExceptionRequestRepository requests;
    private EmployeeRepository employees;
    private ApprovalService approvals;
    private AttendanceRecordPolicyService policies;
    private WorkPeriodStore periodStore;
    private ExceptionRequestService service;

    private final AuthUser self = new AuthUser("T001", ENTER, ENTER, "user5", 5L, Set.of(),
            Set.of(Permission.EMP_READ_SELF), Set.of(), "127.0.0.1");

    private static VersionView policy(RecordMode mode) {
        return new VersionView(LocalDate.of(2099, 1, 1), "기본", null, null, mode, null, false, 0, false, 0, false,
                true, null, "seed", null);
    }

    @BeforeEach
    void setUp() {
        requests = mock(AttendanceExceptionRequestRepository.class);
        employees = mock(EmployeeRepository.class);
        approvals = mock(ApprovalService.class);
        policies = mock(AttendanceRecordPolicyService.class);
        Employee emp = mock(Employee.class);
        when(emp.getHireDate()).thenReturn(LocalDate.of(2099, 1, 1));
        when(employees.findForUpdate(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(policies.versionsByDate(ENTER, 5L, DAY, DAY)).thenReturn(Map.of(DAY, policy(RecordMode.SCHEDULE)));
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(ENTER, 5L, DAY, DAY,
                ExceptionRequestService.ACTIVE)).thenReturn(List.of());
        when(requests.saveAndFlush(any())).thenAnswer(inv -> {
            AttendanceExceptionRequest r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "requestId", 41L);
            return r;
        });
        when(approvals.submit(anyString(), anyString(), anyLong(), anyString(), anyLong())).thenReturn(300L);
        periodStore = mock(WorkPeriodStore.class);
        when(periodStore.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(periodStore.lockStage(any(), any(), any(), any())).thenReturn("OPEN");
        service = new ExceptionRequestService(requests, employees, approvals, policies,
                new WorkPeriodGuard(periodStore), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void 간주_직원의_지각_신청을_저장하고_결재로_올린다() {
        ExceptionView v = service.create(self, new CreateRequest(DAY, Kind.LATE, 30, " 병원 "));
        assertThat(v.approvalId()).isEqualTo(300L);
        assertThat(v.status()).isEqualTo(AttendanceExceptionRequest.Status.IN_PROGRESS);
        assertThat(v.reason()).isEqualTo("병원");
        verify(approvals).submit(ENTER, "ATTENDANCE_EXCEPTION", 41L, "지각 2099-02-27 30분", 5L);
    }

    @Test
    void 타각_정책인_날은_400() {
        when(policies.versionsByDate(ENTER, 5L, DAY, DAY)).thenReturn(Map.of(DAY, policy(RecordMode.PUNCH)));
        assertThatThrownBy(() -> service.create(self, new CreateRequest(DAY, Kind.ABSENT, null, "개인 사정")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 결근은_분을_적지_않고_지각_조퇴는_분이_필요하다() {
        assertThatThrownBy(() -> service.create(self, new CreateRequest(DAY, Kind.ABSENT, 10, "사유")))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.create(self, new CreateRequest(DAY, Kind.EARLY_LEAVE, null, "사유")))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.create(self, new CreateRequest(DAY, Kind.LATE, 10, "  ")))
                .isInstanceOf(AttendanceException.class);
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 같은_날_결근이_있으면_다른_신청은_409_지각과_조퇴는_함께_된다() {
        AttendanceExceptionRequest late = new AttendanceExceptionRequest(ENTER, 5L, DAY, Kind.LATE, 30, "사유",
                DAY.atStartOfDay());
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(ENTER, 5L, DAY, DAY,
                ExceptionRequestService.ACTIVE)).thenReturn(List.of(late));
        assertThat(service.create(self, new CreateRequest(DAY, Kind.EARLY_LEAVE, 60, "사유")).approvalId())
                .isEqualTo(300L);
        assertThatThrownBy(() -> service.create(self, new CreateRequest(DAY, Kind.LATE, 10, "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.create(self, new CreateRequest(DAY, Kind.ABSENT, null, "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 근태_월_검토_단계부터_신청을_받지_않는다() {
        when(periodStore.stage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY)))
                .thenReturn(Optional.of("REVIEW"));
        when(periodStore.lockStage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY), "work-period-guard"))
                .thenReturn("REVIEW");
        assertThatThrownBy(() -> service.create(self, new CreateRequest(DAY, Kind.LATE, 10, "사유")))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 사원과_연결되지_않은_계정은_403() {
        AuthUser admin = new AuthUser("T001", ENTER, ENTER, "admin", null, Set.of(), Set.of(), Set.of(), "127.0.0.1");
        assertThatThrownBy(() -> service.create(admin, new CreateRequest(DAY, Kind.LATE, 10, "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
    }
}
