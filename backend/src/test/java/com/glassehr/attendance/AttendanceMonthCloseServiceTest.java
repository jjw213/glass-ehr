package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AttendanceMonthCloseMapper.CheckItem;
import com.glassehr.attendance.AttendanceMonthCloseMapper.CloseHead;
import com.glassehr.attendance.AttendanceMonthCloseMapper.ClosedEmp;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.payroll.PayrollInputItem;
import com.glassehr.payroll.PayrollInputSource;
import com.glassehr.payroll.PayrollInputWriter;
import com.glassehr.overtime.OvertimeCompensationService;
import com.glassehr.overtime.OvertimeCompensationService.PayrollDeduction;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.core.io.ClassPathResource;

class AttendanceMonthCloseServiceTest {

    private static final String ENTER = "E01";
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final WorkPeriodKind ATT = WorkPeriodKind.ATTENDANCE_MONTH;
    private static final LocalDate FROM = NOV.atDay(1);
    private static final LocalDate TO = NOV.atEndOfMonth();

    private AttendanceMonthCloseMapper mapper;
    private WorkHoursService workHours;
    private EmployeeRepository employees;
    private WorkPeriodGuard periods;
    private PayrollInputWriter payrollInputs;
    private OvertimeCompensationService compensations;
    private AttendanceMonthCloseService service;
    private final WorkSummaryOverrideStore overrideStore = mock(WorkSummaryOverrideStore.class);

    private static Employee emp(long id, String hire, String retire) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getHireDate()).thenReturn(hire == null ? null : LocalDate.parse(hire));
        when(e.getRetireDate()).thenReturn(retire == null ? null : LocalDate.parse(retire));
        return e;
    }

    private static CheckItem item(String kind, boolean resolved) {
        return new CheckItem(kind, 1L, 1L, "E0001", "가짜 사원", LocalDate.of(2026, 11, 5), resolved);
    }

    @BeforeEach
    void setUp() {
        mapper = mock(AttendanceMonthCloseMapper.class);
        workHours = mock(WorkHoursService.class);
        employees = mock(EmployeeRepository.class);
        periods = mock(WorkPeriodGuard.class);
        payrollInputs = mock(PayrollInputWriter.class);
        compensations = mock(OvertimeCompensationService.class);
        service = new AttendanceMonthCloseService(mapper, workHours, employees, periods, payrollInputs, compensations,
                new WorkSummaryOverrideService(overrideStore, mock(DailyWorkSummaryMapper.class), employees, periods));
        when(periods.stage(ENTER, ATT, NOV)).thenReturn("REVIEW");
        when(mapper.pendingCorrections(ENTER, FROM, TO)).thenReturn(List.of());
        when(mapper.pendingLeaves(ENTER, FROM, TO)).thenReturn(List.of());
        when(mapper.pendingExceptions(ENTER, FROM, TO)).thenReturn(List.of());
        when(mapper.missingOuts(ENTER, FROM, TO)).thenReturn(List.of());
        when(mapper.missingPunchReviews(ENTER, FROM, TO)).thenReturn(List.of());
    }

    @Test
    void 점검_목록은_결재_중_정정_휴가와_퇴근_누락을_모으고_채워진_퇴근_누락은_막지_않는다() {
        when(mapper.pendingCorrections(ENTER, FROM, TO)).thenReturn(List.of(item("CORRECTION", false)));
        when(mapper.pendingLeaves(ENTER, FROM, TO)).thenReturn(List.of(item("LEAVE", false)));
        when(mapper.pendingExceptions(ENTER, FROM, TO)).thenReturn(List.of(item("EXCEPTION", false)));
        when(mapper.missingOuts(ENTER, FROM, TO))
                .thenReturn(List.of(item("MISSING_OUT", false), item("MISSING_OUT", true)));
        when(mapper.missingPunchReviews(ENTER, FROM, TO))
                .thenReturn(List.of(item("MISSING_PUNCH_REVIEW", false)));
        AttendanceMonthCloseService.Checklist c = service.checklist(ENTER, NOV);
        assertThat(c.items()).extracting(CheckItem::kind)
                .containsExactly("CORRECTION", "LEAVE", "EXCEPTION", "MISSING_OUT", "MISSING_OUT",
                        "MISSING_PUNCH_REVIEW");
        assertThat(c.blocking()).isEqualTo(5);
        assertThat(c.stage()).isEqualTo("REVIEW");
    }

    @Test
    void 종업_시각으로_보완한_퇴근_누락은_SQL에서_해결된_항목으로_조회한다() throws Exception {
        String xml = new ClassPathResource("mapper/attendance/AttendanceMonthCloseMapper.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(xml).contains("LIKE '%,OUT_SET_TO_SCHEDULE,%'");
    }

    @Test
    void 미타각_확인_점검은_재직_기간의_집계만_조회한다() throws Exception {
        String xml = new ClassPathResource("mapper/attendance/AttendanceMonthCloseMapper.xml")
                .getContentAsString(StandardCharsets.UTF_8);
        String query = xml.substring(xml.indexOf("<select id=\"missingPunchReviews\""),
                xml.indexOf("</select>", xml.indexOf("<select id=\"missingPunchReviews\"")));
        assertThat(query)
                .contains("e.hire_date &lt;= s.work_date")
                .contains("e.retire_date IS NULL OR e.retire_date &gt;= s.work_date");
    }

    @Test
    void 마감이_아닌_진행이나_급여_월은_아무것도_하지_않는다() {
        service.beforeAdvance(ENTER, ATT, NOV, "OPEN", "REVIEW", "hr1", 1L);
        service.beforeAdvance(ENTER, WorkPeriodKind.PAYROLL_MONTH, NOV, "INPUT", "CALCULATED", "hr1", 1L);
        verifyNoInteractions(mapper, workHours, employees);
    }

    @Test
    void 마감하면_재직_기간만_다시_집계하고_사원별_합계를_새_번호로_확정한다() {
        Employee whole = emp(1, "2020-01-01", null);
        Employee hiredMid = emp(2, "2026-11-16", null);
        Employee retiredMid = emp(3, "2019-03-01", "2026-11-10");
        Employee retiredBefore = emp(4, "2019-03-01", "2026-10-31");
        Employee hiredAfter = emp(5, "2026-12-01", null);
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER))
                .thenReturn(List.of(whole, hiredMid, retiredMid, retiredBefore, hiredAfter));
        when(mapper.findMonthRows(ENTER, FROM, TO)).thenReturn(List.of(
                MonthlyAttendanceTotalsTest.row(1, "2026-11-02", "WORKDAY", 0, 480, 0, 60, 0, 0, 0),
                MonthlyAttendanceTotalsTest.row(2, "2026-11-15", "WORKDAY", 0, 480, 0, 0, 0, 0, 0),
                MonthlyAttendanceTotalsTest.row(3, "2026-11-02", "WORKDAY", 0, 480, 0, 0, 30, 0, 0),
                MonthlyAttendanceTotalsTest.row(3, "2026-11-11", "WORKDAY", 0, 480, 0, 0, 0, 0, 0),
                MonthlyAttendanceTotalsTest.row(4, "2026-11-02", "WORKDAY", 0, 480, 0, 0, 0, 0, 0)));
        when(mapper.maxCloseSeq(ENTER, "202611")).thenReturn(1);

        service.beforeAdvance(ENTER, ATT, NOV, "REVIEW", "CLOSED", "hr1", 9L);

        verify(workHours).recalculate(ENTER, 1L, FROM, TO, "hr1");
        verify(workHours).recalculate(ENTER, 2L, LocalDate.of(2026, 11, 16), TO, "hr1");
        verify(workHours).recalculate(ENTER, 3L, FROM, LocalDate.of(2026, 11, 10), "hr1");
        verify(workHours, never()).recalculate(eq(ENTER), eq(4L), any(), any(), anyString());
        verify(workHours, never()).recalculate(eq(ENTER), eq(5L), any(), any(), anyString());
        verify(mapper).insertHead(ENTER, "202611", 2, 3, "hr1", 9L);
        ArgumentCaptor<MonthlyAttendanceTotals> totals = ArgumentCaptor.forClass(MonthlyAttendanceTotals.class);
        verify(mapper, org.mockito.Mockito.times(3)).insertEmp(eq(ENTER), eq("202611"), eq(2), totals.capture(), any());
        assertThat(totals.getAllValues()).containsExactly(
                new MonthlyAttendanceTotals(1, 1, 1, 0, 540, 480, 0, 60, 0, 0, 0),
                new MonthlyAttendanceTotals(2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                new MonthlyAttendanceTotals(3, 1, 1, 0, 480, 480, 0, 0, 30, 0, 0));
        // 확정한 연장·야간·휴일 분을 같은 귀속월 급여 입력 원장에 근태 월을 출처로 넣는다(#216).
        verify(payrollInputs).put(ENTER, 1L, NOV, PayrollInputItem.OVERTIME_MIN, 60, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", "hr1");
        verify(payrollInputs).put(ENTER, 3L, NOV, PayrollInputItem.NIGHT_MIN, 30, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", "hr1");
        verify(payrollInputs).put(ENTER, 2L, NOV, PayrollInputItem.OVERTIME_MIN, 0, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", "hr1");
    }

    @Test
    void 근태_월중_종료_뒤_읽기_전용_기간에_종료일까지만_집계해_마지막_달을_마감하고_원장에_넣는다() {
        // #430: 11/15 종료, 지금은 읽기 전용. 결재 중 근태 문서는 조회만 되므로 마감을 막지 않고 안내만 한다.
        LocalDate end = LocalDate.of(2026, 11, 15);
        com.glassehr.tenant.EnterCompanyGate companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        service.setModuleWindow(new com.glassehr.tenant.ModuleWindow(companies,
                new com.glassehr.tenant.TenantModuleResolver() {
                    @Override
                    public java.util.Set<String> enabledModules(String tenantId) {
                        return java.util.Set.of("hr", "payroll");
                    }

                    @Override
                    public java.util.Map<String, LocalDate> readOnlyModules(String tenantId) {
                        return java.util.Map.of("attendance", end.plusDays(30));
                    }

                    @Override
                    public LocalDate lastOnDay(String tenantId, String moduleId) {
                        return end;
                    }
                }));
        when(mapper.pendingCorrections(ENTER, FROM, end)).thenReturn(List.of(item("CORRECTION", false)));
        when(mapper.pendingLeaves(ENTER, FROM, end)).thenReturn(List.of(item("LEAVE", false)));
        when(mapper.pendingExceptions(ENTER, FROM, end)).thenReturn(List.of());
        when(mapper.missingOuts(ENTER, FROM, end)).thenReturn(List.of(item("MISSING_OUT", false)));
        when(mapper.missingPunchReviews(ENTER, FROM, end)).thenReturn(List.of());

        AttendanceMonthCloseService.Checklist c = service.checklist(ENTER, NOV);
        assertThat(c.notice()).isEqualTo(AttendanceMonthCloseService.FINAL_CLOSE_NOTICE);
        assertThat(c.blocking()).isEqualTo(1); // 퇴근 누락은 담당자 수정으로 고친 뒤 마감
        verify(mapper, never()).pendingCorrections(ENTER, FROM, TO);

        // 원자료 정정은 읽기 전용으로 막히므로, 그 날의 담당자 수정이 타각 누락을 해소한다(리뷰 P1).
        when(mapper.missingPunchReviews(ENTER, FROM, end)).thenReturn(List.of(item("MISSING_PUNCH_REVIEW", false)));
        when(overrideStore.active(eq(ENTER), any(), eq(FROM), eq(end))).thenReturn(List.of(new WorkSummaryOverrideStore.Entry(
                1L, 1L, LocalDate.of(2026, 11, 5), WorkSummaryOverrideItem.values()[0], 480, 0, false, "확인", "MANUAL",
                "hr1", null)));
        assertThat(service.checklist(ENTER, NOV).blocking()).isZero();

        when(mapper.missingOuts(ENTER, FROM, end)).thenReturn(List.of());
        when(mapper.missingPunchReviews(ENTER, FROM, end)).thenReturn(List.of());
        Employee whole = emp(1, "2020-01-01", null);
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(whole));
        when(mapper.findMonthRows(ENTER, FROM, end)).thenReturn(List.of(
                MonthlyAttendanceTotalsTest.row(1, "2026-11-02", "WORKDAY", 0, 480, 0, 60, 0, 0, 0)));
        when(mapper.maxCloseSeq(ENTER, "202611")).thenReturn(0);

        service.beforeAdvance(ENTER, ATT, NOV, "REVIEW", "CLOSED", "hr1", 9L);

        verify(workHours).recalculate(ENTER, 1L, FROM, end, "hr1");
        verify(workHours, never()).recalculate(ENTER, 1L, FROM, TO, "hr1");
        verify(payrollInputs).put(ENTER, 1L, NOV, PayrollInputItem.OVERTIME_MIN, 60, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", "hr1");
    }

    @Test
    void 마감_확정본과_급여_입력_원장은_담당자_수정_값을_계산값보다_우선한다() {
        Employee one = emp(1, "2020-01-01", null);
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(one));
        when(mapper.findMonthRows(ENTER, FROM, TO)).thenReturn(List.of(
                MonthlyAttendanceTotalsTest.row(1, "2026-11-02", "WORKDAY", 0, 480, 0, 60, 0, 0, 0)));
        LocalDate d = LocalDate.of(2026, 11, 2);
        // #315: 연장 60 → 담당자 수정 90(사유 기록). 실근로는 수정 없음.
        when(overrideStore.active(eq(ENTER), any(), eq(d), eq(d))).thenReturn(List.of(new WorkSummaryOverrideStore.Entry(
                1L, 1L, d, WorkSummaryOverrideItem.OVERTIME, 90, 60, false, "신청 누락", "MANUAL", "hr1",
                LocalDateTime.of(2026, 11, 20, 9, 0))));

        service.beforeAdvance(ENTER, ATT, NOV, "REVIEW", "CLOSED", "hr1", 9L);

        ArgumentCaptor<MonthlyAttendanceTotals> totals = ArgumentCaptor.forClass(MonthlyAttendanceTotals.class);
        verify(mapper).insertEmp(eq(ENTER), eq("202611"), eq(1), totals.capture(), any());
        assertThat(totals.getValue().overtimeMinutes()).isEqualTo(90);
        verify(payrollInputs).put(ENTER, 1L, NOV, PayrollInputItem.OVERTIME_MIN, 90, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", "hr1");
    }

    @Test
    void 보상휴가로_대체한_구간만_빼고_같은_날의_나머지_근로는_급여에_유지한다() {
        Employee one = emp(1, "2020-01-01", null);
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(one));
        when(mapper.findMonthRows(ENTER, FROM, TO)).thenReturn(List.of(
                MonthlyAttendanceTotalsTest.row(1, "2026-11-02", "WORKDAY", 0, 480, 0, 0, 60, 0, 0),
                MonthlyAttendanceTotalsTest.row(1, "2026-11-03", "WORKDAY", 0, 480, 0, 0, 30, 0, 0)));
        when(compensations.compLeavePayrollDeductions(eq(ENTER), eq(1L), eq(FROM), eq(TO), any(), any())).thenReturn(List.of(
                new PayrollDeduction(LocalDate.of(2026, 11, 3), 0, 10, 0, 0)));

        service.beforeAdvance(ENTER, ATT, NOV, "REVIEW", "CLOSED", "hr1", 9L);

        verify(payrollInputs).put(ENTER, 1L, NOV, PayrollInputItem.NIGHT_MIN, 80, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", "hr1");
    }

    @Test
    void 같은_날_일부_휴일근로만_보상휴가이면_나머지_휴일근로는_급여에_유지한다() {
        MonthlyAttendanceTotals actual = AttendanceMonthCloseService.deductCompLeave(
                new MonthlyAttendanceTotals(1, 0, 1, 0, 480, 0, 0, 0, 0, 480, 0),
                Map.of(LocalDate.of(2026, 11, 1),
                        MonthlyAttendanceTotalsTest.row(1, "2026-11-01", "HOLIDAY", 0, 0, 0, 0, 0, 480, 0)),
                List.of(new PayrollDeduction(LocalDate.of(2026, 11, 1), 0, 0, 240, 0)));

        assertThat(actual.holidayMinutes()).isEqualTo(240);
        assertThat(actual.holidayExcessMinutes()).isZero();
    }

    @Test
    void 휴일_인정_단위_보정이_초과분으로_옮겨_간_음수_차감은_초과분_지급에_더한다() {
        // 집계 480·15에서 이내 5분 갈음, 인정 보정 5분이 초과분으로 옮겨 감(#216 리뷰): 남은 지급 대상 475·20.
        MonthlyAttendanceTotals actual = AttendanceMonthCloseService.deductCompLeave(
                new MonthlyAttendanceTotals(1, 0, 1, 0, 495, 0, 0, 0, 0, 480, 15),
                Map.of(LocalDate.of(2026, 11, 1),
                        MonthlyAttendanceTotalsTest.row(1, "2026-11-01", "HOLIDAY", 0, 0, 0, 0, 0, 480, 15)),
                List.of(new PayrollDeduction(LocalDate.of(2026, 11, 1), 0, 0, 5, -5)));

        assertThat(actual.holidayMinutes()).isEqualTo(475);
        assertThat(actual.holidayExcessMinutes()).isEqualTo(20);
    }

    @Test
    void 보상휴가_차감은_그_날_실제_집계시간을_넘지_않고_다른_날_지급분을_줄이지_않는다() {
        // 1일 240분 보상휴가 신청이 남아도 1일 실연장은 0분, 2일 지급 대상 연장 120분은 그대로 급여에 넣는다(#216 리뷰).
        MonthlyAttendanceTotals actual = AttendanceMonthCloseService.deductCompLeave(
                new MonthlyAttendanceTotals(1, 2, 2, 0, 1080, 960, 0, 120, 0, 0, 0),
                Map.of(LocalDate.of(2026, 11, 2),
                        MonthlyAttendanceTotalsTest.row(1, "2026-11-02", "WORKDAY", 0, 480, 0, 0, 0, 0, 0),
                        LocalDate.of(2026, 11, 3),
                        MonthlyAttendanceTotalsTest.row(1, "2026-11-03", "WORKDAY", 0, 480, 0, 120, 0, 0, 0)),
                List.of(new PayrollDeduction(LocalDate.of(2026, 11, 2), 240, 0, 0, 0)));

        assertThat(actual.overtimeMinutes()).isEqualTo(120);
    }

    @Test
    void 다시_집계한_뒤_점검_항목이_남으면_마감을_거부하고_확정하지_않는다() {
        Employee one = emp(1, "2020-01-01", null);
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(one));
        when(mapper.missingOuts(ENTER, FROM, TO)).thenReturn(List.of(item("MISSING_OUT", false)));
        assertThatThrownBy(() -> service.beforeAdvance(ENTER, ATT, NOV, "REVIEW", "CLOSED", "hr1", 9L))
                .isInstanceOfSatisfying(WorkPeriodException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    // 롤백되면 점검 목록에 남지 않으므로 거부 응답에 처리할 사원·날짜를 담는다.
                    assertThat(e.getMessage()).contains("E0001 가짜 사원 2026-11-05 퇴근 누락");
                });
        verify(workHours).recalculate(ENTER, 1L, FROM, TO, "hr1");
        verify(mapper, never()).insertHead(any(), any(), anyInt(), anyInt(), any(), any());
    }

    @Test
    void 거부_응답의_항목은_해결된_것을_빼고_10건까지만_적는다() {
        List<CheckItem> items = new java.util.ArrayList<>();
        items.add(item("MISSING_OUT", true));
        for (int i = 0; i < 12; i++) {
            items.add(item("CORRECTION", false));
        }
        String text = AttendanceMonthCloseService.describe(items);
        assertThat(text).contains("결재 중 정정").doesNotContain("퇴근 누락").endsWith(" 외 2건");
    }

    @Test
    void 법령_기준값이_없어_집계할_수_없으면_409로_마감을_거부한다() {
        Employee one = emp(1, "2020-01-01", null);
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(one));
        when(workHours.recalculate(ENTER, 1L, FROM, TO, "hr1"))
                .thenThrow(mock(LegalRateException.class));
        assertThatThrownBy(() -> service.beforeAdvance(ENTER, ATT, NOV, "REVIEW", "CLOSED", "hr1", 9L))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(mapper, never()).insertHead(any(), any(), anyInt(), anyInt(), any(), any());
    }

    @Test
    void 급여_조회는_마감된_월의_마지막_확정본만_돌려준다() {
        when(periods.stage(ENTER, ATT, NOV)).thenReturn("CLOSED");
        LocalDateTime at = LocalDateTime.of(2026, 12, 2, 9, 0);
        when(mapper.heads(ENTER, "202611")).thenReturn(List.of(new CloseHead(1, 3, "hr1", 9L, at.minusDays(1)),
                new CloseHead(2, 3, "hr1", 9L, at)));
        ClosedEmp e = new ClosedEmp(1L, "E0001", "가짜 사원", 20, 20, 0, 9600, 9600, 0, 0, 0, 0, 0);
        when(mapper.closedEmps(ENTER, "202611", 2, null)).thenReturn(List.of(e));

        AttendanceMonthCloseService.Confirmed c = service.confirmed(ENTER, NOV, null);

        assertThat(c.closeSeq()).isEqualTo(2);
        assertThat(c.closedAt()).isEqualTo(at);
        assertThat(c.employees()).containsExactly(e);
    }

    @Test
    void 마감_전이나_해제된_월은_급여_조회를_거부한다() {
        for (String stage : List.of("OPEN", "REVIEW")) {
            when(periods.stage(ENTER, ATT, NOV)).thenReturn(stage);
            assertThatThrownBy(() -> service.confirmed(ENTER, NOV, null))
                    .isInstanceOfSatisfying(WorkPeriodException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        }
        verify(mapper, never()).closedEmps(any(), any(), anyInt(), any());
        when(periods.stage(ENTER, ATT, NOV)).thenReturn("CLOSED");
        when(mapper.heads(ENTER, "202611")).thenReturn(List.of());
        assertThatThrownBy(() -> service.confirmed(ENTER, NOV, 1L)).isInstanceOf(WorkPeriodException.class);
        verify(mapper, never()).closedEmps(any(), any(), anyInt(), any());
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 급여_구독이_끝나도_근태_마감은_원장에_쓴다() {
        var companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        service.setModuleWindow(new com.glassehr.tenant.ModuleWindow(companies,
                tenant -> java.util.Set.of("hr", "attendance")));
        Employee one = emp(1, "2020-01-01", null);
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(one));
        when(mapper.findMonthRows(ENTER, FROM, TO)).thenReturn(List.of(
                MonthlyAttendanceTotalsTest.row(1, "2026-11-02", "WORKDAY", 0, 480, 0, 60, 0, 0, 0)));
        service.beforeAdvance(ENTER, ATT, NOV, "REVIEW", "CLOSED", "hr1", 9L);
        verify(payrollInputs).put(ENTER, 1L, NOV, PayrollInputItem.OVERTIME_MIN, 60, PayrollInputSource.ATTENDANCE,
                "202611", "근태 월 마감 202611", "hr1");
    }
}
