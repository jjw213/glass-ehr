package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.overtime.OvertimeCompensationService;
import com.glassehr.payroll.PayrollInputItem;
import com.glassehr.payroll.PayrollInputSource;
import com.glassehr.payroll.PayrollInputWriter;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.PeriodCorrectionService;
import com.glassehr.workperiod.PeriodCorrectionService.Resolution;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodScheduleService;
import com.glassehr.workperiod.WorkPeriodService;
import com.glassehr.workperiod.WorkPeriodStore;
import com.glassehr.workperiod.WorkPeriodStore.CorrectionRow;
import com.glassehr.workperiod.WorkPeriodStore.ScheduleRow;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 근태 마감 기간 흐름(#220): 마감일에 자동 마감 → 그 월 직접 수정 거부 → 마감 후 수정 요청 승인 → 담당자 되돌리기 →
 * 재마감 때 다시 집계해 새 확정본과 바뀐 급여 입력 원장 값을 남긴다. 실제 단계·잠금·수정 요청 서비스에 단계 저장소만
 * 메모리로 흉내 낸다(DB 는 Oracle 통합 테스트 몫). 법인·사원은 가짜 값.
 */
class AttendanceCloseCorrectionFlowTest {

    private static final String ENTER = "E01";
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final WorkPeriodKind ATT = WorkPeriodKind.ATTENDANCE_MONTH;
    private static final LocalDate FROM = NOV.atDay(1);
    private static final LocalDate TO = NOV.atEndOfMonth();

    private final Map<String, String> stages = new HashMap<>();
    private final String[] correctionStatus = {"PENDING"};
    private String resolution;

    private WorkPeriodStore store;
    private AttendanceMonthCloseMapper mapper;
    private WorkHoursService workHours;
    private PayrollInputWriter payrollInputs;
    private ApprovalService approvals;
    private WorkPeriodGuard guard;
    private WorkPeriodService periods;
    private PeriodCorrectionService corrections;
    private WorkPeriodScheduleService schedules;

    private static AuthUser user(String loginId, long empId, Permission... perms) {
        return new AuthUser("T001", ENTER, ENTER, loginId, empId, Set.of("HR"), Set.of(perms), Set.of(), "ip");
    }

    private static String key(WorkPeriodKind kind, YearMonth m) {
        return kind.name() + m;
    }

    private static HttpStatus status(Throwable e) {
        return ((WorkPeriodException) e).status();
    }

    @BeforeEach
    void setUp() {
        store = mock(WorkPeriodStore.class);
        when(store.stage(eq(ENTER), any(), any())).thenAnswer(i -> Optional.ofNullable(
                stages.get(key(i.getArgument(1), i.getArgument(2)))));
        when(store.lockStage(eq(ENTER), any(), any(), anyString())).thenAnswer(i -> {
            WorkPeriodKind kind = i.getArgument(1);
            return stages.computeIfAbsent(key(kind, i.getArgument(2)), k -> kind.firstStage());
        });
        org.mockito.Mockito.doAnswer(i -> stages.put(key(i.getArgument(1), i.getArgument(2)), i.getArgument(5)))
                .when(store).changeStage(eq(ENTER), any(), any(), anyString(), anyString(), anyString(), any(),
                        anyString(), any());
        when(store.history(any(), any(), any())).thenReturn(List.of());
        when(store.autoSchedules(ATT)).thenReturn(List.of(new ScheduleRow(ENTER, ATT, 1, 5, true, "hr1", null)));
        when(store.insertCorrection(eq(ENTER), eq(ATT), eq(NOV), eq(7L), eq("emp7"), anyString())).thenReturn(1L);
        when(store.correction(ENTER, 1L)).thenAnswer(i -> Optional.of(new CorrectionRow(1L, ATT, NOV, 7L, "가짜 사원",
                "emp7", "11월 5일 퇴근 누락", correctionStatus[0], null, null, resolution, null, null, null)));
        when(store.decideCorrection(eq(ENTER), eq(1L), anyString())).thenAnswer(i -> {
            correctionStatus[0] = i.getArgument(2);
            return 1;
        });
        when(store.resolveCorrection(eq(ENTER), eq(1L), anyString(), any(), anyString())).thenAnswer(i -> {
            correctionStatus[0] = "RESOLVED";
            resolution = i.getArgument(2);
            return 1;
        });

        mapper = mock(AttendanceMonthCloseMapper.class);
        workHours = mock(WorkHoursService.class);
        payrollInputs = mock(PayrollInputWriter.class);
        approvals = mock(ApprovalService.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(7L);
        when(e.getHireDate()).thenReturn(LocalDate.of(2020, 1, 1));
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(e));
        when(mapper.pendingCorrections(ENTER, FROM, TO)).thenReturn(List.of());
        when(mapper.pendingLeaves(ENTER, FROM, TO)).thenReturn(List.of());
        when(mapper.pendingExceptions(ENTER, FROM, TO)).thenReturn(List.of());
        when(mapper.missingOuts(ENTER, FROM, TO)).thenReturn(List.of());

        guard = new WorkPeriodGuard(store);
        AttendanceMonthCloseService close = new AttendanceMonthCloseService(mapper, workHours, employees, guard,
                payrollInputs, mock(OvertimeCompensationService.class), new WorkSummaryOverrideService(
                        mock(WorkSummaryOverrideStore.class), mock(DailyWorkSummaryMapper.class), employees, guard));
        periods = new WorkPeriodService(store, List.of(close));
        corrections = new PeriodCorrectionService(store, guard, approvals);
        EnterCompanyGate companies = mock(EnterCompanyGate.class);
        TenantModuleResolver modules = mock(TenantModuleResolver.class);
        when(companies.allows(ENTER)).thenReturn(true);
        when(companies.tenantOf(ENTER)).thenReturn("T001");
        when(companies.tenantUsable("T001")).thenReturn(true);
        when(modules.enabledModules("T001")).thenReturn(Set.of(TenantModules.ATTENDANCE));
        schedules = new WorkPeriodScheduleService(store, periods, companies, modules);
    }

    @Test
    void 마감_후_직접_수정은_거부하고_수정_요청_승인_뒤_되돌려_재마감하면_다시_집계해_급여_원장을_바꾼다() {
        // 1) 법인 일정(다음 달 1일 검토, 5일 마감)대로 자동 마감: 연장 60분이 급여 원장에 들어간다.
        when(mapper.findMonthRows(ENTER, FROM, TO)).thenReturn(List.of(
                MonthlyAttendanceTotalsTest.row(7, "2026-11-05", "WORKDAY", 0, 480, 0, 60, 0, 0, 0)));
        when(mapper.maxCloseSeq(ENTER, "202611")).thenReturn(0);
        schedules.runDue(LocalDate.of(2026, 12, 1));
        assertThat(guard.stage(ENTER, ATT, NOV)).isEqualTo("REVIEW");
        schedules.runDue(LocalDate.of(2026, 12, 5));
        assertThat(guard.stage(ENTER, ATT, NOV)).isEqualTo("CLOSED");
        verify(mapper).insertHead(ENTER, "202611", 1, 1, WorkPeriodScheduleService.ACTOR, null);
        verify(payrollInputs).put(ENTER, 7L, NOV, PayrollInputItem.OVERTIME_MIN, 60, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", WorkPeriodScheduleService.ACTOR);

        // 2) 마감된 월은 출퇴근·근태 정정·휴가 승인 등 직접 수정이 모두 409(각 서비스가 이 가드를 부른다).
        assertThatThrownBy(() -> guard.requireOpen(ENTER, ATT, NOV))
                .satisfies(ex -> assertThat(status(ex)).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> guard.lockAttendanceRecalculation(ENTER, LocalDate.of(2026, 11, 5)))
                .satisfies(ex -> assertThat(status(ex)).isEqualTo(HttpStatus.CONFLICT));
        assertThat(guard.lockPunchWindow(ENTER, NOV)).containsExactly(NOV);

        // 3) 사원이 수정 요청을 내고 결재가 승인돼도 자동 반영하지 않는다(잠금 유지, 재집계 없음).
        AuthUser employee = user("emp7", 7L);
        corrections.submit(employee, ATT, NOV, "11월 5일 퇴근 누락");
        verify(approvals).submit(eq(ENTER), eq(PeriodCorrectionService.REQUEST_TYPE), eq(1L), anyString(), eq(7L));
        corrections.onApproved(ENTER, 1L);
        assertThat(guard.isLocked(ENTER, ATT, NOV)).isTrue();
        verify(workHours, times(1)).recalculate(eq(ENTER), anyLong(), any(), any(), anyString());

        // 4) 담당자는 되돌린 뒤에만 REVERT 로 처리한다.
        AuthUser hr = user("hr1", 100L, Permission.ATTENDANCE_CLOSE, Permission.ATTENDANCE_CLOSE_REVERT);
        assertThatThrownBy(() -> corrections.resolve(hr, 1L, Resolution.REVERT, null))
                .satisfies(ex -> assertThat(status(ex)).isEqualTo(HttpStatus.CONFLICT));
        periods.revert(hr, ATT, NOV, "CLOSED", "수정 요청 1번 반영");
        assertThat(guard.stage(ENTER, ATT, NOV)).isEqualTo("REVIEW");
        guard.requireOpen(ENTER, ATT, NOV); // 이제 담당자가 고칠 수 있다
        assertThat(corrections.resolve(hr, 1L, Resolution.REVERT, "퇴근 시각 정정").resolution()).isEqualTo("REVERT");

        // 5) 정정 후(연장 120분) 다시 마감하면 재집계해 2번 확정본을 만들고 원장 값을 바꾼다.
        when(mapper.findMonthRows(ENTER, FROM, TO)).thenReturn(List.of(
                MonthlyAttendanceTotalsTest.row(7, "2026-11-05", "WORKDAY", 0, 480, 0, 120, 0, 0, 0)));
        when(mapper.maxCloseSeq(ENTER, "202611")).thenReturn(1);
        periods.advance(hr, ATT, NOV, "REVIEW");
        assertThat(guard.stage(ENTER, ATT, NOV)).isEqualTo("CLOSED");
        verify(workHours).recalculate(ENTER, 7L, FROM, TO, WorkPeriodScheduleService.ACTOR);
        verify(workHours).recalculate(ENTER, 7L, FROM, TO, "hr1");
        verify(mapper).insertHead(ENTER, "202611", 2, 1, "hr1", 100L);
        verify(payrollInputs).put(ENTER, 7L, NOV, PayrollInputItem.OVERTIME_MIN, 120, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", "hr1");
    }
}
