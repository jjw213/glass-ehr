package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AttendanceRecordPolicyService.Applied;
import com.glassehr.attendance.AttendanceRecordPolicyService.RecordMode;
import com.glassehr.attendance.AttendanceRecordPolicyService.VersionView;
import com.glassehr.attendance.WorkSummaryBatchService.SettingRequest;
import com.glassehr.attendance.WorkSummaryBatchStore.SettingRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyRepository;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 근무 집계 자동 배치·타각 즉시 집계(#313). 법인·사원·날짜는 가짜 값(2099년). */
class WorkSummaryBatchServiceTest {

    private static final String ENTER = "C001";
    /** 실행일 2099-03-02 → 대상일(전날) 2099-03-01 */
    private static final LocalDate RUN_DAY = LocalDate.of(2099, 3, 2);
    private static final LocalDate TARGET = RUN_DAY.minusDays(1);

    private WorkSummaryBatchStore store;
    private WorkHoursService workHours;
    private EmployeeRepository employees;
    private WorkPeriodGuard periods;
    private AttendanceRecordPolicyService policies;
    private WorkSummaryBatchService service;

    @BeforeEach
    void setUp() {
        store = mock(WorkSummaryBatchStore.class);
        workHours = mock(WorkHoursService.class);
        employees = mock(EmployeeRepository.class);
        periods = mock(WorkPeriodGuard.class);
        policies = mock(AttendanceRecordPolicyService.class);
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        DailySummaryBoardService board = new DailySummaryBoardService(mock(DailyWorkSummaryMapper.class), workHours,
                employees, mock(OrgDeptService.class), periods, new WorkSummaryOverrideService(
                        mock(WorkSummaryOverrideStore.class), mock(DailyWorkSummaryMapper.class), employees, periods));
        service = new WorkSummaryBatchService(store, board, workHours, policies, periods, tm, Clock.systemUTC());
        Employee a = emp(1L, LocalDate.of(2099, 1, 1), null);
        Employee b = emp(2L, LocalDate.of(2099, 1, 1), null);
        Employee retired = emp(3L, LocalDate.of(2099, 1, 1), LocalDate.of(2099, 2, 28));
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(a, b, retired));
        when(store.claim(eq(ENTER), any(), anyString(), any())).thenReturn(Optional.of(10L));
    }

    private static Employee emp(long id, LocalDate hire, LocalDate retire) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getHireDate()).thenReturn(hire);
        when(e.getRetireDate()).thenReturn(retire);
        return e;
    }

    private void setting(boolean enabled, String times) {
        when(store.setting(ENTER)).thenReturn(Optional.of(new SettingRow(enabled, times, "hr", LocalDateTime.now())));
    }

    @Test
    void 화요일_배치는_월요일_새벽_퇴근이_있으면_일요일까지_다시_집계한다() {
        when(store.hasOvernightOut(ENTER, RUN_DAY)).thenReturn(true);
        service.runDue(ENTER, RUN_DAY.plusDays(1).atTime(3, 0));
        verify(workHours).recalculate(ENTER, 1L, TARGET, RUN_DAY, WorkSummaryBatchService.ACTOR);
    }

    @Test
    void 정책은_타각_커밋_후에만_조회하고_조회_실패를_전파하지_않는다() {
        when(policies.resolve(ENTER, 1L, TARGET)).thenThrow(new IllegalStateException("조회 실패"));
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.onPunch(ENTER, 1L, TARGET, "emp");
            verify(policies, never()).resolve(ENTER, 1L, TARGET);
            var callbacks = TransactionSynchronizationManager.getSynchronizations();
            assertThat(callbacks).hasSize(1);
            assertThatCode(callbacks.get(0)::afterCommit).doesNotThrowAnyException();
            verify(policies).resolve(ENTER, 1L, TARGET);
            verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void 설정이_없으면_켜짐_03시_1회이고_그_전에는_실행하지_않는다() {
        assertThat(service.view(ENTER).setting().enabled()).isTrue();
        assertThat(service.view(ENTER).setting().times()).containsExactly("03:00");

        assertThat(service.runDue(ENTER, RUN_DAY.atTime(2, 59))).isZero();
        verify(store, never()).claim(any(), any(), any(), any());

        assertThat(service.runDue(ENTER, RUN_DAY.atTime(3, 0))).isEqualTo(1);
        verify(store).claim(ENTER, TARGET, "03:00", RUN_DAY.atTime(3, 0));
    }

    @Test
    void 스케줄러는_자정_직전의_실제_폴링_시각을_다음_호출에_전달한다() {
        EnterCompanyRepository enters = mock(EnterCompanyRepository.class);
        EnterCompany company = mock(EnterCompany.class);
        when(company.getEnterCd()).thenReturn(ENTER);
        when(enters.findByActiveTrueOrderByEnterCdAsc()).thenReturn(List.of(company));
        WorkSummaryBatchService batch = mock(WorkSummaryBatchService.class);
        LocalDateTime previous = RUN_DAY.atTime(23, 57);
        LocalDateTime now = RUN_DAY.plusDays(1).atTime(0, 2);
        when(batch.now()).thenReturn(previous, now);
        WorkSummaryBatchScheduler scheduler = new WorkSummaryBatchScheduler(enters, batch);

        scheduler.tick();
        scheduler.tick();

        verify(batch).runDue(ENTER, null, previous);
        verify(batch).runDue(ENTER, previous, now);
    }

    @Test
    void 근태_해지_뒤에도_종료일까지의_집계는_배치가_저장한다() {
        // #430 리뷰: 종료일(TARGET) 다음 날 03:00 배치는 종료일을 집계해 둬야 마지막 달 마감 전에 담당자 수정을 할 수 있다.
        EnterCompanyRepository enters = mock(EnterCompanyRepository.class);
        EnterCompany company = mock(EnterCompany.class);
        when(company.getEnterCd()).thenReturn(ENTER);
        when(enters.findByActiveTrueOrderByEnterCdAsc()).thenReturn(List.of(company));
        WorkSummaryBatchService batch = mock(WorkSummaryBatchService.class);
        LocalDateTime now = RUN_DAY.atTime(3, 0);
        when(batch.now()).thenReturn(now);
        com.glassehr.tenant.EnterCompanyGate companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        LocalDate[] lastOn = {TARGET};
        WorkSummaryBatchScheduler scheduler = new WorkSummaryBatchScheduler(enters, batch);
        scheduler.setModuleWindow(new com.glassehr.tenant.ModuleWindow(companies,
                new com.glassehr.tenant.TenantModuleResolver() {
                    @Override
                    public Set<String> enabledModules(String tenantId) {
                        return Set.of("hr");
                    }

                    @Override
                    public LocalDate lastOnDay(String tenantId, String moduleId) {
                        return lastOn[0];
                    }
                }));

        scheduler.tick();
        verify(batch).runDue(ENTER, null, now, TARGET);
        verify(batch, never()).runDue(eq(ENTER), any(), any());

        // 종료일을 모르면(근태를 쓴 적 없음) 집계하지 않는다.
        lastOn[0] = null;
        scheduler.tick();
        verify(batch, times(1)).runDue(eq(ENTER), any(), any(), any());

        // 서비스: 대상일이 종료일 뒤인 슬롯은 건너뛰고, 종료일까지는 실행한다.
        setting(true, "03:00");
        assertThat(service.runDue(ENTER, null, RUN_DAY.plusDays(1).atTime(3, 0), TARGET)).isZero();
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
        assertThat(service.runDue(ENTER, null, now, TARGET)).isEqualTo(1);
        verify(workHours).recalculate(ENTER, 1L, TARGET, TARGET, WorkSummaryBatchService.ACTOR);
    }

    @Test
    void 자정을_넘긴_폴링은_직전_폴링_이후의_슬롯을_각_실행일_기준으로_집계한다() {
        setting(true, "00:01,23:57,23:59");
        LocalDateTime previous = RUN_DAY.atTime(23, 57);
        LocalDateTime now = RUN_DAY.plusDays(1).atTime(0, 2);

        assertThat(service.runDue(ENTER, previous, now)).isEqualTo(2);
        verify(store).claim(ENTER, TARGET, "23:59", now);
        verify(workHours).recalculate(ENTER, 1L, TARGET, TARGET, WorkSummaryBatchService.ACTOR);
        verify(store).claim(ENTER, RUN_DAY, "00:01", now);
        verify(workHours).recalculate(ENTER, 1L, RUN_DAY, RUN_DAY, WorkSummaryBatchService.ACTOR);
    }

    @Test
    void 설정한_시각이_지난_슬롯만_전날을_재직_사원_전체로_집계한다() {
        setting(true, "03:00,12:30");
        assertThat(service.runDue(ENTER, RUN_DAY.atTime(9, 0))).isEqualTo(1);
        verify(store).claim(ENTER, TARGET, "03:00", RUN_DAY.atTime(9, 0));
        verify(store, never()).claim(eq(ENTER), any(), eq("12:30"), any());
        // 전날 하루만, 그날 재직한 사원만(2월 말 퇴직자 제외)
        verify(workHours).recalculate(ENTER, 1L, TARGET, TARGET, WorkSummaryBatchService.ACTOR);
        verify(workHours).recalculate(ENTER, 2L, TARGET, TARGET, WorkSummaryBatchService.ACTOR);
        verify(workHours, never()).recalculate(eq(ENTER), eq(3L), any(), any(), any());
        verify(store).finish(eq(ENTER), eq(10L), any(), eq(2), eq(2), eq(0), eq(0), eq("DONE"), isNull());
    }

    @Test
    void 이미_돈_슬롯과_다른_서버가_선점한_슬롯은_다시_실행하지_않는다() {
        setting(true, "03:00,06:00");
        when(store.claimedSlots(ENTER, TARGET)).thenReturn(List.of("03:00"));
        when(store.claim(ENTER, TARGET, "06:00", RUN_DAY.atTime(7, 0))).thenReturn(Optional.empty());

        assertThat(service.runDue(ENTER, RUN_DAY.atTime(7, 0))).isZero();
        verify(store, never()).claim(ENTER, TARGET, "03:00", RUN_DAY.atTime(7, 0));
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
        verify(store, never()).finish(any(), anyLong(), any(), anyInt(), anyInt(), anyInt(), anyInt(), any(), any());
    }

    @Test
    void 꺼져_있으면_실행하지_않는다() {
        setting(false, "03:00");
        assertThat(service.runDue(ENTER, RUN_DAY.atTime(23, 0))).isZero();
        verify(store, never()).claim(any(), any(), any(), any());
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 마감된_근태_월의_날은_건너뛰고_사원별_실패는_세고_계속한다() {
        setting(true, "03:00");
        when(periods.isLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(TARGET))).thenReturn(true);
        service.runDue(ENTER, RUN_DAY.atTime(3, 5));
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
        verify(store).finish(eq(ENTER), eq(10L), any(), eq(2), eq(0), eq(0), eq(2), eq("DONE"), eq(
                "마감된 근태 월이라 건너뜀: [2099-03]"));

        when(periods.isLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(TARGET))).thenReturn(false);
        when(store.claim(eq(ENTER), eq(RUN_DAY), anyString(), any())).thenReturn(Optional.of(11L));
        when(workHours.recalculate(ENTER, 1L, RUN_DAY, RUN_DAY, WorkSummaryBatchService.ACTOR))
                .thenThrow(new IllegalStateException("기준값 없음"));
        service.runDue(ENTER, RUN_DAY.plusDays(1).atTime(3, 5));
        verify(workHours).recalculate(ENTER, 2L, RUN_DAY, RUN_DAY, WorkSummaryBatchService.ACTOR);
        verify(store).finish(eq(ENTER), eq(11L), any(), eq(2), eq(1), eq(1), eq(0), eq("DONE"), isNull());
    }

    @Test
    void 설정_저장은_1에서_6개_HHmm_중복없이_정렬해_기록을_남긴다() {
        AuthUser hr = new AuthUser("T001", ENTER, ENTER, "hr", 1L, Set.of("HR"), Set.of(), Set.of(), null);
        service.save(hr, new SettingRequest(true, List.of("12:00", "03:00")));
        verify(store).saveSetting(eq(ENTER), eq(true), eq("03:00,12:00"), eq("hr"), any());

        assertBad(() -> service.save(hr, new SettingRequest(null, List.of("03:00"))));
        assertBad(() -> service.save(hr, new SettingRequest(true, List.of())));
        assertBad(() -> service.save(hr, new SettingRequest(true,
                List.of("01:00", "02:00", "03:00", "04:00", "05:00", "06:00", "07:00"))));
        assertBad(() -> service.save(hr, new SettingRequest(true, List.of("03:00", "03:00"))));
        assertBad(() -> service.save(hr, new SettingRequest(true, List.of("24:00"))));
        assertBad(() -> service.save(hr, new SettingRequest(true, List.of("3:00"))));
        verify(store, times(1)).saveSetting(any(), any(Boolean.class), any(), any(), any());
    }

    private static void assertBad(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(AttendanceException.class)
                .satisfies(e -> assertThat(((AttendanceException) e).status())
                        .isEqualTo(org.springframework.http.HttpStatus.BAD_REQUEST));
    }

    private static VersionView policy(RecordMode mode, boolean aggregate) {
        return new VersionView(LocalDate.of(2099, 1, 1), "정책", 1, null, mode,
                mode == RecordMode.PUNCH ? AttendanceRecordPolicyService.MissingPunch.ABSENT : null, false, 0, false,
                0, false, true, null, "sys", null, true, 100, aggregate);
    }

    @Test
    void 타각_즉시_집계는_옵션을_켠_타각_정책_사원만_다시_집계한다() {
        when(policies.resolve(ENTER, 1L, TARGET)).thenReturn(new Applied(1L, TARGET, 5L, false,
                policy(RecordMode.PUNCH, true)));
        when(policies.resolve(ENTER, 2L, TARGET)).thenReturn(new Applied(2L, TARGET, 6L, false,
                policy(RecordMode.PUNCH, false)));
        when(policies.resolve(ENTER, 3L, TARGET)).thenReturn(new Applied(3L, TARGET, 7L, false,
                policy(RecordMode.SCHEDULE, false)));
        when(policies.resolve(ENTER, 4L, TARGET)).thenReturn(new Applied(4L, TARGET, null, false, null));

        for (long id = 1; id <= 4; id++) {
            service.onPunch(ENTER, id, TARGET, "emp");
        }
        verify(workHours).recalculate(ENTER, 1L, TARGET, TARGET, "emp");
        verify(workHours, times(1)).recalculate(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 타각_즉시_집계는_마감_월이면_건너뛰고_실패해도_예외를_내지_않는다() {
        when(policies.resolve(ENTER, 1L, TARGET)).thenReturn(new Applied(1L, TARGET, 5L, false,
                policy(RecordMode.PUNCH, true)));
        when(periods.isLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(TARGET))).thenReturn(true);
        service.onPunch(ENTER, 1L, TARGET, "emp");
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());

        when(periods.isLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(TARGET))).thenReturn(false);
        when(workHours.recalculate(ENTER, 1L, TARGET, TARGET, "emp")).thenThrow(new IllegalStateException("실패"));
        assertThatCode(() -> service.onPunch(ENTER, 1L, TARGET, "emp")).doesNotThrowAnyException();
        when(policies.resolve(ENTER, 1L, TARGET)).thenThrow(new IllegalStateException("조회 실패"));
        assertThatCode(() -> service.onPunch(ENTER, 1L, TARGET, "emp")).doesNotThrowAnyException();
    }
}
