package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.AttendanceExceptionRequest.Kind;
import com.glassehr.attendance.AttendanceRecordPolicyService.RecordMode;
import com.glassehr.attendance.AttendanceRecordPolicyService.VersionView;
import com.glassehr.attendance.ExceptionRequestDtos.CancelRequest;
import com.glassehr.attendance.ExceptionRequestDtos.CodeOption;
import com.glassehr.attendance.ExceptionRequestDtos.CreateRequest;
import com.glassehr.attendance.ExceptionRequestDtos.ExceptionView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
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
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 근태 예외 신청(결근·지각·조퇴·외출, #285·#286). 사원·날짜는 가짜 값(2099년). */
class ExceptionRequestServiceTest {

    private static final Instant NOW = Instant.parse("2099-03-02T00:00:30Z");
    private static final LocalDate DAY = LocalDate.of(2099, 2, 27);
    private static final String ENTER = "C001";

    private AttendanceExceptionRequestRepository requests;
    private AttendanceExceptionCancelRepository cancels;
    private CommonCodeRepository codes;
    private EmployeeRepository employees;
    private ApprovalService approvals;
    private AttendanceRecordPolicyService policies;
    private WorkPeriodStore periodStore;
    private ExceptionRequestService service;
    private final AttendanceTypeRequestRepository typeRequests = mock(AttendanceTypeRequestRepository.class);

    private final AuthUser self = new AuthUser("T001", ENTER, ENTER, "user5", 5L, Set.of(),
            Set.of(Permission.EMP_READ_SELF), Set.of(), "127.0.0.1");
    private final AuthUser other = new AuthUser("T001", ENTER, ENTER, "user6", 6L, Set.of(),
            Set.of(Permission.EMP_READ_SELF), Set.of(), "127.0.0.1");
    private final AuthUser hr = new AuthUser("T001", ENTER, ENTER, "hr1", null, Set.of(),
            Set.of(Permission.EMP_WRITE), Set.of(), "127.0.0.1");

    private static VersionView policy(RecordMode mode) {
        return new VersionView(LocalDate.of(2099, 1, 1), "기본", null, null, mode, null, false, 0, false, 0, false,
                true, null, "seed", null);
    }

    private static CommonCode code(String code, String name, String processType, boolean active) {
        CommonCode c = mock(CommonCode.class);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(name);
        when(c.getProcessType()).thenReturn(processType);
        when(c.isActive()).thenReturn(active);
        return c;
    }

    private static CreateRequest req(String code, Integer minutes, String reason) {
        return new CreateRequest(null, DAY, code, minutes, null, null, reason);
    }

    private static CreateRequest outing(int start, int end) {
        return new CreateRequest(null, DAY, "OUTING", null, start, end, "은행");
    }

    private void stubCode(CommonCode c) {
        String value = c.getCode();
        when(codes.findByEnterCdAndGroupCodeAndCode(ENTER, CodeGroups.ATTENDANCE_TYPE, value))
                .thenReturn(Optional.of(c));
    }

    @BeforeEach
    void setUp() {
        requests = mock(AttendanceExceptionRequestRepository.class);
        cancels = mock(AttendanceExceptionCancelRepository.class);
        codes = mock(CommonCodeRepository.class);
        employees = mock(EmployeeRepository.class);
        approvals = mock(ApprovalService.class);
        policies = mock(AttendanceRecordPolicyService.class);
        for (Kind k : Kind.values()) {
            stubCode(code(k.name(), k.name(), k.name(), true));
        }
        Employee emp = mock(Employee.class);
        when(emp.getHireDate()).thenReturn(LocalDate.of(2099, 1, 1));
        when(employees.findForUpdate(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(employees.findByEnterCdAndEmpId(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(policies.versionsByDate(ENTER, 5L, DAY, DAY)).thenReturn(Map.of(DAY, policy(RecordMode.SCHEDULE)));
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(ENTER, 5L, DAY, DAY,
                ExceptionRequestService.ACTIVE)).thenReturn(List.of());
        when(requests.saveAndFlush(any())).thenAnswer(inv -> {
            AttendanceExceptionRequest r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "requestId", 41L);
            return r;
        });
        when(cancels.saveAndFlush(any())).thenAnswer(inv -> {
            AttendanceExceptionCancel c = inv.getArgument(0);
            ReflectionTestUtils.setField(c, "cancelId", 7L);
            return c;
        });
        when(approvals.submit(anyString(), anyString(), anyLong(), anyString(), anyLong())).thenReturn(300L);
        periodStore = mock(WorkPeriodStore.class);
        when(periodStore.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(periodStore.lockStage(any(), any(), any(), any())).thenReturn("OPEN");
        service = new ExceptionRequestService(requests, cancels, codes, employees, approvals, policies,
                new WorkPeriodGuard(periodStore), typeRequests, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void 같은_날_근태_구분_신청이_있으면_결근_신청을_거부한다() {
        AttendanceTypeRequest trip = new AttendanceTypeRequest(ENTER, 5L, "BIZ_TRIP", DAY, DAY,
                com.glassehr.code.WorkRecognition.Unit.DAY, null, null, null, "부산", "출장", null, null,
                DAY.atStartOfDay());
        when(typeRequests.findOverlapping(ENTER, 5L, DAY, DAY, AttendanceTypeRequestService.ACTIVE))
                .thenReturn(List.of(trip));
        assertThatThrownBy(() -> service.create(self, req("ABSENT", null, "개인 사정")))
                .isInstanceOf(AttendanceException.class)
                .extracting(x -> ((AttendanceException) x).status()).isEqualTo(HttpStatus.CONFLICT);
        // 지각은 근태 구분과 함께 둘 수 있다(근태 구분 쪽 검사도 결근만 본다).
        assertThat(service.create(self, req("LATE", 30, "병원")).approvalId()).isEqualTo(300L);
    }

    private AttendanceExceptionRequest approvedRequest() {
        AttendanceExceptionRequest r = new AttendanceExceptionRequest(ENTER, 5L, DAY, Kind.LATE, 30, "사유",
                DAY.atStartOfDay());
        ReflectionTestUtils.setField(r, "requestId", 41L);
        r.decide(AttendanceExceptionRequest.Status.APPROVED, DAY.atTime(9, 0));
        when(requests.findForUpdate(ENTER, 41L)).thenReturn(Optional.of(r));
        return r;
    }

    private void closeMonth(String stage) {
        when(periodStore.stage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY)))
                .thenReturn(Optional.of(stage));
        when(periodStore.lockStage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY), "work-period-guard"))
                .thenReturn(stage);
    }

    @Test
    void 간주_직원의_지각_신청을_저장하고_결재로_올린다() {
        ExceptionView v = service.create(self, req("LATE", 30, " 병원 "));
        assertThat(v.approvalId()).isEqualTo(300L);
        assertThat(v.status()).isEqualTo(AttendanceExceptionRequest.Status.IN_PROGRESS);
        assertThat(v.reason()).isEqualTo("병원");
        assertThat(v.code()).isEqualTo("LATE");
        assertThat(v.registeredBy()).isNull();
        verify(approvals).submit(ENTER, "ATTENDANCE_EXCEPTION", 41L, "지각 2099-02-27 30분", 5L);
    }

    @Test
    void 회사가_만든_코드는_처리방식으로_동작하고_코드값을_남긴다() {
        stubCode(code("HOSPITAL_LATE", "병원 지각", "LATE", true));
        ExceptionView v = service.create(self, req("HOSPITAL_LATE", 20, "병원"));
        assertThat(v.code()).isEqualTo("HOSPITAL_LATE");
        assertThat(v.kind()).isEqualTo(Kind.LATE);
    }

    @Test
    void 예외_처리방식이_아니거나_사용_안_하는_코드는_400() {
        stubCode(code("BUSINESS_TRIP", "출장", "BUSINESS_TRIP", true));
        stubCode(code("OLD_ABSENT", "옛 결근", "ABSENT", false));
        for (String c : List.of("BUSINESS_TRIP", "OLD_ABSENT", "NONE")) {
            assertThatThrownBy(() -> service.create(self, req(c, null, "사유")))
                    .isInstanceOfSatisfying(AttendanceException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 예외_코드_목록은_사용_중인_예외_처리방식_코드만() {
        List<CommonCode> group = List.of(code("BUSINESS_TRIP", "출장", "BUSINESS_TRIP", true),
                code("ABSENT", "결근", "ABSENT", true), code("OUTING", "외출", "OUTING", true),
                code("OLD", "옛 지각", "LATE", false));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(ENTER, CodeGroups.ATTENDANCE_TYPE))
                .thenReturn(group);
        assertThat(service.codes(self)).containsExactly(new CodeOption("ABSENT", "결근", Kind.ABSENT),
                new CodeOption("OUTING", "외출", Kind.OUTING));
    }

    @Test
    void 외출은_시각_구간으로_신청하고_분은_받지_않는다() {
        ExceptionView v = service.create(self, outing(600, 690));
        assertThat(v.outingStartMin()).isEqualTo(600);
        assertThat(v.outingEndMin()).isEqualTo(690);
        assertThat(v.minutes()).isNull();
        verify(approvals).submit(ENTER, "ATTENDANCE_EXCEPTION", 41L, "외출 2099-02-27 10:00~11:30", 5L);
    }

    @Test
    void 외출_시각이_없거나_거꾸로면_400_다른_구분은_외출_시각을_못_적는다() {
        assertThatThrownBy(() -> service.create(self, new CreateRequest(null, DAY, "OUTING", null, 600, null, "은행")))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.create(self, outing(700, 600))).isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.create(self, new CreateRequest(null, DAY, "OUTING", 10, 600, 660, "은행")))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.create(self, new CreateRequest(null, DAY, "ABSENT", null, 600, 660, "사유")))
                .isInstanceOf(AttendanceException.class);
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 같은_날_외출은_시각이_겹치면_409_안_겹치면_된다() {
        AttendanceExceptionRequest first = new AttendanceExceptionRequest(ENTER, 5L, DAY, "OUTING", Kind.OUTING,
                null, 600, 660, "은행", null, DAY.atStartOfDay());
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(ENTER, 5L, DAY, DAY,
                ExceptionRequestService.ACTIVE)).thenReturn(List.of(first));
        assertThatThrownBy(() -> service.create(self, outing(630, 700)))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(service.create(self, outing(840, 900)).approvalId()).isEqualTo(300L);
    }

    @Test
    void 타각_정책인_날은_400() {
        when(policies.versionsByDate(ENTER, 5L, DAY, DAY)).thenReturn(Map.of(DAY, policy(RecordMode.PUNCH)));
        assertThatThrownBy(() -> service.create(self, req("ABSENT", null, "개인 사정")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 결근은_분을_적지_않고_지각_조퇴는_분이_필요하다() {
        assertThatThrownBy(() -> service.create(self, req("ABSENT", 10, "사유")))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.create(self, req("EARLY_LEAVE", null, "사유")))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.create(self, req("LATE", 10, "  ")))
                .isInstanceOf(AttendanceException.class);
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 같은_날_결근이_있으면_다른_신청은_409_지각과_조퇴는_함께_된다() {
        AttendanceExceptionRequest late = new AttendanceExceptionRequest(ENTER, 5L, DAY, Kind.LATE, 30, "사유",
                DAY.atStartOfDay());
        when(requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(ENTER, 5L, DAY, DAY,
                ExceptionRequestService.ACTIVE)).thenReturn(List.of(late));
        assertThat(service.create(self, req("EARLY_LEAVE", 60, "사유")).approvalId()).isEqualTo(300L);
        assertThatThrownBy(() -> service.create(self, req("LATE", 10, "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.create(self, req("ABSENT", null, "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 근태_월_검토_단계부터_신청을_받지_않는다() {
        closeMonth("REVIEW");
        assertThatThrownBy(() -> service.create(self, req("LATE", 10, "사유")))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 마감된_달은_신청을_거부하고_정정_절차를_안내한다() {
        closeMonth("CLOSED");
        assertThatThrownBy(() -> service.create(self, req("ABSENT", null, "사유")))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.getMessage()).contains("근태 정정"));
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 사원과_연결되지_않은_계정은_본인_신청_403() {
        assertThatThrownBy(() -> service.create(hr, req("LATE", 10, "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void 근태_담당자가_대리_등록하면_대상_사원_결재선으로_올리고_등록자를_남긴다() {
        ExceptionView v = service.createProxy(hr, new CreateRequest(5L, DAY, "ABSENT", null, null, null, "무단"));
        assertThat(v.empId()).isEqualTo(5L);
        assertThat(v.registeredBy()).isEqualTo("hr1");
        verify(approvals).submit(ENTER, "ATTENDANCE_EXCEPTION", 41L, "결근 2099-02-27", 5L);
    }

    @Test
    void 다른_법인_사원_대리_등록과_조회는_404() {
        when(employees.findForUpdate(ENTER, 99L)).thenReturn(Optional.empty());
        when(employees.findByEnterCdAndEmpId(ENTER, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.createProxy(hr,
                new CreateRequest(99L, DAY, "ABSENT", null, null, null, "무단")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.ofEmployee(hr, 99L))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 대리_등록은_대상_사원이_필요하다() {
        assertThatThrownBy(() -> service.createProxy(hr, req("ABSENT", null, "무단")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 승인된_신청의_취소를_결재로_올린다() {
        approvedRequest();
        ExceptionView v = service.cancel(self, 41L, new CancelRequest(" 출근했음 "));
        assertThat(v.cancelStatus()).isEqualTo(AttendanceExceptionCancel.Status.IN_PROGRESS);
        ArgumentCaptor<AttendanceExceptionCancel> saved = ArgumentCaptor.forClass(AttendanceExceptionCancel.class);
        verify(cancels).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getReason()).isEqualTo("출근했음");
        assertThat(saved.getValue().getRequestedBy()).isEqualTo("user5");
        verify(approvals).submit(ENTER, "ATTENDANCE_EXCEPTION_CANCEL", 7L, "취소: 지각 2099-02-27 30분", 5L);
    }

    @Test
    void 근태_담당자도_취소를_올릴_수_있고_남의_신청은_404() {
        approvedRequest();
        assertThat(service.cancel(hr, 41L, new CancelRequest("대리 취소")).requestId()).isEqualTo(41L);
        assertThatThrownBy(() -> service.cancel(other, 41L, new CancelRequest("사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 결재_중인_신청은_취소_대신_회수_이미_취소_결재_중이면_409() {
        AttendanceExceptionRequest pending = new AttendanceExceptionRequest(ENTER, 5L, DAY, Kind.LATE, 30, "사유",
                DAY.atStartOfDay());
        when(requests.findForUpdate(ENTER, 40L)).thenReturn(Optional.of(pending));
        assertThatThrownBy(() -> service.cancel(self, 40L, new CancelRequest("사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        approvedRequest();
        when(cancels.existsByEnterCdAndRequestIdAndStatus(ENTER, 41L, AttendanceExceptionCancel.Status.IN_PROGRESS))
                .thenReturn(true);
        assertThatThrownBy(() -> service.cancel(self, 41L, new CancelRequest("사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(cancels, never()).saveAndFlush(any());
    }

    @Test
    void 마감된_달은_취소도_받지_않는다() {
        approvedRequest();
        closeMonth("CLOSED");
        assertThatThrownBy(() -> service.cancel(self, 41L, new CancelRequest("사유")))
                .isInstanceOf(WorkPeriodException.class);
        verify(approvals, never()).submit(anyString(), eq("ATTENDANCE_EXCEPTION_CANCEL"), anyLong(), anyString(),
                anyLong());
    }
}
