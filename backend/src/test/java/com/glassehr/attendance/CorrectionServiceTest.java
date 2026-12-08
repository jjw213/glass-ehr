package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.CorrectionDtos.CorrectionView;
import com.glassehr.attendance.CorrectionDtos.CreateRequest;
import com.glassehr.attendance.CorrectionDtos.DirectRequest;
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
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 근태 정정 요청·직권 정정·이력(#32). 사원·시각은 가짜 값(2099년). */
class CorrectionServiceTest {

    /** 2099-03-02 09:00:30 KST */
    private static final Instant NOW = Instant.parse("2099-03-02T00:00:30Z");
    private static final LocalDate DAY = LocalDate.of(2099, 2, 27);
    private static final String ENTER = "C001";

    private AttendanceCorrectionRepository corrections;
    private EmployeeRepository employees;
    private ApprovalService approvals;
    private WorkHoursService workHours;
    private CorrectionService service;

    private final AuthUser self = user(5L, Set.of(Permission.EMP_READ_SELF));
    private final AuthUser hr = user(9L, Set.of(Permission.EMP_WRITE, Permission.EMP_READ_ALL));

    private static AuthUser user(long empId, Set<Permission> perms) {
        return new AuthUser("T001", ENTER, ENTER, "user" + empId, empId, Set.of(), perms, Set.of(), "127.0.0.1");
    }

    @BeforeEach
    void setUp() {
        corrections = mock(AttendanceCorrectionRepository.class);
        employees = mock(EmployeeRepository.class);
        approvals = mock(ApprovalService.class);
        workHours = mock(WorkHoursService.class);
        Employee emp = mock(Employee.class);
        when(emp.getHireDate()).thenReturn(LocalDate.of(2099, 1, 1));
        when(employees.findForUpdate(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(employees.findByEnterCdAndEmpId(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(workHours.currentShift(ENTER, 5L, DAY))
                .thenReturn(new WorkHoursService.Shift(DAY.atTime(9, 0), null));
        when(corrections.saveAndFlush(any())).thenAnswer(inv -> {
            AttendanceCorrection c = inv.getArgument(0);
            ReflectionTestUtils.setField(c, "correctionId", 77L);
            return c;
        });
        when(approvals.submit(anyString(), anyString(), anyLong(), anyString(), anyLong())).thenReturn(300L);
        periodStore = mock(WorkPeriodStore.class);
        when(periodStore.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(periodStore.lockStage(any(), any(), any(), any())).thenReturn("OPEN");
        service = new CorrectionService(corrections, employees, approvals, workHours, new WorkPeriodGuard(periodStore),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private WorkPeriodStore periodStore;

    private void attendanceStage(String stage) {
        when(periodStore.stage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY)))
                .thenReturn(Optional.of(stage));
        when(periodStore.lockStage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY), "work-period-guard"))
                .thenReturn(stage);
    }

    @Test
    void 근태_월_검토_단계면_사원_정정_신청은_409_직권_정정은_된다() {
        // #219 설계 5.2: 근태 REVIEW 는 관리자 외 근태 정정 신청 마감.
        attendanceStage("REVIEW");
        assertThatThrownBy(() -> service.request(self,
                new CreateRequest(DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "퇴근 누락")))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(corrections, never()).saveAndFlush(any());
        verify(approvals, never()).submit(any(), any(), anyLong(), any(), anyLong());

        CorrectionView v = service.direct(hr,
                new DirectRequest(5L, DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "단말기 고장"));
        assertThat(v.status()).isEqualTo(AttendanceCorrection.Status.APPROVED);
    }

    @Test
    void 근태_월이_마감되면_직권_정정도_409이고_기록이_바뀌지_않는다() {
        // #219 설계 5.2: 근태 CLOSED 는 그 월 근태 기록·일별 집계 수정 잠금.
        attendanceStage("CLOSED");
        assertThatThrownBy(() -> service.direct(hr,
                new DirectRequest(5L, DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "단말기 고장")))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(corrections, never()).saveAndFlush(any());
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 사원_요청은_원래_값을_남기고_결재로_올리며_승인_전에는_재계산하지_않는다() {
        CorrectionView v = service.request(self,
                new CreateRequest(DAY, DAY.atTime(9, 0, 40), DAY.atTime(18, 30), "  퇴근 태깅 누락  "));

        assertThat(v.status()).isEqualTo(AttendanceCorrection.Status.IN_PROGRESS);
        assertThat(v.origin()).isEqualTo(AttendanceCorrection.Origin.REQUEST);
        assertThat(v.approvalId()).isEqualTo(300L);
        assertThat(v.beforeInAt()).isEqualTo(DAY.atTime(9, 0));
        assertThat(v.beforeOutAt()).isNull();
        assertThat(v.inAt()).isEqualTo(DAY.atTime(9, 0)); // 분 단위로 자름
        assertThat(v.outAt()).isEqualTo(DAY.atTime(18, 30));
        assertThat(v.reason()).isEqualTo("퇴근 태깅 누락");
        assertThat(v.requestedBy()).isEqualTo("user5");
        assertThat(v.requestedAt()).isEqualTo(LocalDateTime.of(2099, 3, 2, 9, 0, 30));
        assertThat(v.decidedAt()).isNull();
        verify(approvals).submit(ENTER, CorrectionApprovalHandler.REQUEST_TYPE, 77L, "근태 정정 2099-02-27 09:00~18:30",
                5L);
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 사유가_공백이면_400() {
        assertThatThrownBy(() -> service.request(self,
                new CreateRequest(DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "   ")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(corrections, never()).saveAndFlush(any());
        verify(approvals, never()).submit(any(), any(), anyLong(), any(), anyLong());
    }

    @Test
    void 시각_검사_근무일_밖_출근_역순_24시간_초과_미래는_400() {
        List<CreateRequest> bad = List.of(
                new CreateRequest(DAY, DAY.minusDays(1).atTime(23, 0), DAY.atTime(8, 0), "사유"),
                new CreateRequest(DAY, DAY.atTime(18, 0), DAY.atTime(9, 0), "사유"),
                new CreateRequest(DAY, DAY.atTime(9, 0), DAY.atTime(9, 0), "사유"),
                new CreateRequest(DAY, DAY.atTime(9, 0), DAY.plusDays(1).atTime(9, 1), "사유"),
                new CreateRequest(LocalDate.of(2099, 3, 2), LocalDateTime.of(2099, 3, 2, 8, 0),
                        LocalDateTime.of(2099, 3, 2, 18, 0), "사유"));
        for (CreateRequest r : bad) {
            assertThatThrownBy(() -> service.request(self, r)).as(r.toString())
                    .isInstanceOfSatisfying(AttendanceException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(corrections, never()).saveAndFlush(any());
    }

    @Test
    void 자정을_넘는_퇴근_24시간_이내는_받는다() {
        CorrectionView v = service.request(self,
                new CreateRequest(DAY, DAY.atTime(22, 0), DAY.plusDays(1).atTime(7, 0), "야간 근무 퇴근 누락"));
        assertThat(v.outAt()).isEqualTo(DAY.plusDays(1).atTime(7, 0));
    }

    @Test
    void 같은_근무일에_결재_중_요청이_있으면_409() {
        when(corrections.existsByEnterCdAndEmpIdAndWorkDateAndStatus(ENTER, 5L, DAY,
                AttendanceCorrection.Status.IN_PROGRESS)).thenReturn(true);
        assertThatThrownBy(() -> service.request(self,
                new CreateRequest(DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 입사일_전_근무일은_409() {
        LocalDate early = LocalDate.of(2098, 12, 31);
        assertThatThrownBy(() -> service.request(self,
                new CreateRequest(early, early.atTime(9, 0), early.atTime(18, 0), "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 사원과_연결되지_않은_계정은_요청할_수_없다() {
        AuthUser noEmp = new AuthUser("T001", ENTER, ENTER, "admin", null, Set.of(), Set.of(), Set.of(), "127.0.0.1");
        assertThatThrownBy(() -> service.request(noEmp,
                new CreateRequest(DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void 직권_정정은_결재_없이_승인으로_남기고_그날_집계를_다시_계산한다() {
        CorrectionView v = service.direct(hr,
                new DirectRequest(5L, DAY, DAY.atTime(8, 55), DAY.atTime(18, 5), "단말기 고장"));

        assertThat(v.origin()).isEqualTo(AttendanceCorrection.Origin.HR_DIRECT);
        assertThat(v.status()).isEqualTo(AttendanceCorrection.Status.APPROVED);
        assertThat(v.requestedBy()).isEqualTo("user9");
        assertThat(v.decidedAt()).isEqualTo(v.requestedAt());
        assertThat(v.approvalId()).isNull();
        verify(approvals, never()).submit(any(), any(), anyLong(), any(), anyLong());
        verify(workHours).recalculate(ENTER, 5L, DAY.minusDays(1), DAY, "CORRECTION-77");
    }

    @Test
    void 직권_정정은_재계산_기간을_사원보다_먼저_잠근다() {
        service.direct(hr, new DirectRequest(5L, DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "단말기 고장"));

        InOrder order = inOrder(periodStore, employees);
        order.verify(periodStore, times(2)).lockStage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY),
                "work-period-guard");
        order.verify(employees).findForUpdate(ENTER, 5L);
    }

    @Test
    void 다른_법인_사원은_직권_정정할_수_없다_404() {
        assertThatThrownBy(() -> service.direct(hr,
                new DirectRequest(6L, DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "사유")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(corrections, never()).saveAndFlush(any());
    }

    @Test
    void 이력은_본인이나_전체_조회_권한만_보고_결재_문서_번호를_붙인다() {
        AttendanceCorrection req = new AttendanceCorrection(ENTER, 5L, DAY, null, null, DAY.atTime(9, 0),
                DAY.atTime(18, 0), "사유", AttendanceCorrection.Origin.REQUEST, "user5", DAY.atTime(20, 0));
        ReflectionTestUtils.setField(req, "correctionId", 1L);
        AttendanceCorrection direct = new AttendanceCorrection(ENTER, 5L, DAY, null, null, DAY.atTime(9, 0),
                DAY.atTime(18, 0), "사유", AttendanceCorrection.Origin.HR_DIRECT, "user9", DAY.atTime(21, 0));
        ReflectionTestUtils.setField(direct, "correctionId", 2L);
        when(corrections.findByEnterCdAndEmpIdAndWorkDateBetweenOrderByWorkDateDescRequestedAtDescCorrectionIdDesc(
                ENTER, 5L, DAY, DAY)).thenReturn(List.of(direct, req));
        com.glassehr.approval.ApprovalDoc doc = mock(com.glassehr.approval.ApprovalDoc.class);
        when(doc.getApprovalId()).thenReturn(300L);
        when(approvals.findByRequest(ENTER, CorrectionApprovalHandler.REQUEST_TYPE, 1L)).thenReturn(doc);

        assertThat(service.history(self, 5L, DAY, DAY)).extracting(CorrectionView::correctionId,
                CorrectionView::approvalId).containsExactly(org.assertj.core.groups.Tuple.tuple(2L, null),
                        org.assertj.core.groups.Tuple.tuple(1L, 300L));
        assertThat(service.history(hr, 5L, DAY, DAY)).hasSize(2);

        AuthUser other = user(8L, Set.of(Permission.EMP_READ_SELF));
        assertThatThrownBy(() -> service.history(other, 5L, DAY, DAY))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.history(self, 5L, DAY, DAY.minusDays(1)))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.history(hr, 6L, DAY, DAY))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 저장되는_행은_요청자_법인으로_만든다() {
        service.request(self, new CreateRequest(DAY, DAY.atTime(9, 0), DAY.atTime(18, 0), "사유"));
        ArgumentCaptor<AttendanceCorrection> saved = ArgumentCaptor.forClass(AttendanceCorrection.class);
        verify(corrections).saveAndFlush(saved.capture());
        assertThat(saved.getValue().getEnterCd()).isEqualTo(ENTER);
        verify(employees).findForUpdate(eq(ENTER), eq(5L));
    }
}
