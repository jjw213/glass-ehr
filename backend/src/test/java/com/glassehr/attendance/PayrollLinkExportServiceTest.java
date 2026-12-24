package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AttendanceMonthCloseMapper.CloseHead;
import com.glassehr.attendance.AttendanceMonthCloseMapper.ClosedEmp;
import com.glassehr.attendance.AttendanceMonthCloseMapper.ExtEmpNo;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.overtime.OvertimeCompensationService;
import com.glassehr.payroll.PayrollInputWriter;
import com.glassehr.tenant.ModulePolicies;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** #427 급여 연계 자료: 급여 구독 / 미구독+허용 / 미구독+막음, 마감 전 거부, 담당자 수정 값 반영. */
class PayrollLinkExportServiceTest {

    private static final String TENANT = "T01";
    private static final String ENTER = "E01";
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final WorkPeriodKind ATT = WorkPeriodKind.ATTENDANCE_MONTH;

    private AttendanceMonthCloseMapper mapper;
    private WorkPeriodGuard periods;
    private EmployeeRepository employees;
    private TenantModuleResolver modules;
    private ModulePolicies policies;
    private final WorkSummaryOverrideStore overrideStore = mock(WorkSummaryOverrideStore.class);
    private AttendanceMonthCloseService closes;
    private PayrollLinkExportService service;

    private static ClosedEmp emp(long id, String no, int overtime) {
        return new ClosedEmp(id, no, "가짜 사원" + id, 20, 18, 480, 9120, 8640, 0, overtime, 30, 0, 0, 1, 0, 2, 1, 1,
                1);
    }

    @BeforeEach
    void setUp() {
        mapper = mock(AttendanceMonthCloseMapper.class);
        periods = mock(WorkPeriodGuard.class);
        employees = mock(EmployeeRepository.class);
        modules = mock(TenantModuleResolver.class);
        policies = mock(ModulePolicies.class);
        closes = new AttendanceMonthCloseService(mapper, mock(WorkHoursService.class), employees, periods,
                mock(PayrollInputWriter.class), mock(OvertimeCompensationService.class),
                new WorkSummaryOverrideService(overrideStore, mock(DailyWorkSummaryMapper.class), employees, periods));
        service = new PayrollLinkExportService(closes, mapper, modules, policies);
        when(periods.stage(ENTER, ATT, NOV)).thenReturn("CLOSED");
        when(mapper.heads(ENTER, "202611")).thenReturn(List.of(new CloseHead(2, 1, "hr1", 9L,
                LocalDateTime.of(2026, 12, 1, 9, 0))));
        when(mapper.closedEmps(ENTER, "202611", 2, null)).thenReturn(List.of(emp(1, "E0001", 60)));
    }

    private void subscribe(boolean payroll, boolean exportPolicy) {
        when(modules.enabledModules(TENANT)).thenReturn(payroll
                ? Set.of(TenantModules.ATTENDANCE, TenantModules.PAYROLL) : Set.of(TenantModules.ATTENDANCE));
        when(policies.policy(TENANT, TenantModules.PAYROLL))
                .thenReturn(new ModulePolicies.Policy(TenantModules.PAYROLL, exportPolicy, 30, false));
    }

    @Test
    void 급여를_구독하면_운영자_정책과_관계없이_내려받는다() {
        subscribe(true, false);
        assertThat(service.allowed(TENANT)).isTrue();
        PayrollLinkExportService.Export x = service.export(TENANT, ENTER, NOV, PayrollLinkExportService.Unit.MINUTE,
                false);
        assertThat(x.fileName()).isEqualTo("payroll-link-2026-11.csv");
        assertThat(x.empIds()).containsExactly(1L);
        String[] lines = x.csv().split("\r\n");
        assertThat(lines[0]).startsWith("﻿사번,성명,귀속월,소정근로일수,근로일수,결근일수")
                .contains("연장근로시간(분)").endsWith("마감 차수");
        assertThat(lines[1]).isEqualTo("E0001,가짜 사원1,2026-11,20,18,1,0,2,1,1,1,480,9120,8640,0,60,30,0,0,2");
        assertThat(lines[0]).doesNotContain("금액");
        verify(policies, never()).policy(anyString(), anyString());
    }

    @Test
    void 급여_미구독이어도_운영자가_허용하면_내려받는다_시간_소수와_외부_사번() {
        subscribe(false, true);
        when(mapper.extEmpNos(ENTER)).thenReturn(List.of(new ExtEmpNo(1L, "X-100")));
        PayrollLinkExportService.Export x = service.export(TENANT, ENTER, NOV, PayrollLinkExportService.Unit.HOUR,
                true);
        String[] lines = x.csv().split("\r\n");
        assertThat(lines[0]).startsWith("﻿외부 사번,").contains("연장근로시간(시간)");
        // 분 ÷ 60, 소수 둘째 자리 반올림(표시 변환): 480→8.00, 9120→152.00, 60→1.00, 30→0.50
        assertThat(lines[1]).isEqualTo("X-100,가짜 사원1,2026-11,20,18,1,0,2,1,1,1,8.00,152.00,144.00,0.00,1.00,0.50,"
                + "0.00,0.00,2");
    }

    @Test
    void 외부_사번_매핑이_없는_사원은_사번_그대로다() {
        subscribe(false, true);
        when(mapper.extEmpNos(ENTER)).thenReturn(List.of());
        assertThat(service.export(TENANT, ENTER, NOV, PayrollLinkExportService.Unit.MINUTE, true).csv()
                .split("\r\n")[1]).startsWith("E0001,");
    }

    @Test
    void 급여_미구독이고_운영자가_막으면_403이고_확정본을_읽지_않는다() {
        subscribe(false, false);
        assertThat(service.allowed(TENANT)).isFalse();
        assertThatThrownBy(() -> service.export(TENANT, ENTER, NOV, PayrollLinkExportService.Unit.MINUTE, false))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(mapper, never()).closedEmps(anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt(), any());
    }

    @Test
    void 마감_전_달은_409로_거부한다() {
        subscribe(true, false);
        when(periods.stage(ENTER, ATT, NOV)).thenReturn("REVIEW");
        assertThatThrownBy(() -> service.export(TENANT, ENTER, NOV, PayrollLinkExportService.Unit.MINUTE, false))
                .isInstanceOfSatisfying(com.glassehr.workperiod.WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void V128_전_확정본은_일수를_빈_칸으로_둔다() {
        subscribe(true, false);
        when(mapper.closedEmps(ENTER, "202611", 2, null)).thenReturn(List.of(
                new ClosedEmp(1L, "E0001", "가짜 사원1", 20, 18, 0, 0, 0, 0, 0, 0, 0, 0)));
        assertThat(service.export(TENANT, ENTER, NOV, PayrollLinkExportService.Unit.MINUTE, false).csv()
                .split("\r\n")[1]).startsWith("E0001,가짜 사원1,2026-11,20,18,,,,,,,0,");
    }

    @Test
    void 담당자_수정_값이_마감_확정본을_거쳐_연계_자료에_나온다() {
        subscribe(true, false);
        // 마감: 연장 60 → 담당자 수정 90(#315). 확정본에 저장되는 값을 잡아 그대로 내보내기에 돌려준다.
        when(periods.stage(ENTER, ATT, NOV)).thenReturn("REVIEW");
        Employee one = mock(Employee.class);
        when(one.getEmpId()).thenReturn(1L);
        when(one.getHireDate()).thenReturn(LocalDate.of(2020, 1, 1));
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(one));
        LocalDate d = LocalDate.of(2026, 11, 2);
        when(mapper.pendingCorrections(eq(ENTER), any(), any())).thenReturn(List.of());
        when(mapper.pendingLeaves(eq(ENTER), any(), any())).thenReturn(List.of());
        when(mapper.pendingExceptions(eq(ENTER), any(), any())).thenReturn(List.of());
        when(mapper.missingOuts(eq(ENTER), any(), any())).thenReturn(List.of());
        when(mapper.missingPunchReviews(eq(ENTER), any(), any())).thenReturn(List.of());
        when(mapper.findMonthRows(eq(ENTER), any(), any())).thenReturn(List.of(
                MonthlyAttendanceTotalsTest.row(1, "2026-11-02", "WORKDAY", 0, 480, 0, 60, 0, 0, 0)));
        when(overrideStore.active(eq(ENTER), any(), eq(d), eq(d))).thenReturn(List.of(new WorkSummaryOverrideStore.Entry(
                1L, 1L, d, WorkSummaryOverrideItem.OVERTIME, 90, 60, false, "신청 누락", "MANUAL", "hr1",
                LocalDateTime.of(2026, 11, 20, 9, 0))));
        when(mapper.heads(ENTER, "202611")).thenReturn(List.of());
        closes.beforeAdvance(ENTER, ATT, NOV, "REVIEW", "CLOSED", "hr1", 9L);
        ArgumentCaptor<MonthlyAttendanceTotals> t = ArgumentCaptor.forClass(MonthlyAttendanceTotals.class);
        ArgumentCaptor<MonthlyAttendanceDays> days = ArgumentCaptor.forClass(MonthlyAttendanceDays.class);
        verify(mapper).insertEmp(eq(ENTER), eq("202611"), eq(1), t.capture(), days.capture());
        MonthlyAttendanceTotals tt = t.getValue();
        MonthlyAttendanceDays dd = days.getValue();

        when(periods.stage(ENTER, ATT, NOV)).thenReturn("CLOSED");
        when(mapper.heads(ENTER, "202611")).thenReturn(List.of(new CloseHead(1, 1, "hr1", 9L,
                LocalDateTime.of(2026, 12, 1, 9, 0))));
        when(mapper.closedEmps(ENTER, "202611", 1, null)).thenReturn(List.of(new ClosedEmp(1L, "E0001", "가짜 사원1",
                tt.scheduledDays(), tt.workedDays(), tt.leaveMinutes(), tt.recognizedMinutes(), tt.regularMinutes(),
                tt.extraMinutes(), tt.overtimeMinutes(), tt.nightMinutes(), tt.holidayMinutes(),
                tt.holidayExcessMinutes(), dd.absentDays(), dd.halfAbsentDays(), dd.lateDays(), dd.earlyLeaveDays(),
                dd.leaveDays(), dd.partialLeaveDays())));
        String line = service.export(TENANT, ENTER, NOV, PayrollLinkExportService.Unit.MINUTE, false).csv()
                .split("\r\n")[1];
        // 소정 1일, 근로 1일, 결근 1(자료 행에 출근 시각이 없어 #114 판정 그대로), 나머지 일수 0, 휴가 0분,
        // 인정 570(480+90), 소정 480, 소정외 0, 연장 90(수정 값)
        assertThat(line).isEqualTo("E0001,가짜 사원1,2026-11,1,1,1,0,0,0,0,0,0,570,480,0,90,0,0,0,1");
    }
}
