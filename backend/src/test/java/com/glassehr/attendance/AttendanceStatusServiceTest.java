package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AttendanceStatusService.TodayStatus;
import com.glassehr.attendance.DailyWorkSummaryMapper.EmpPunch;
import com.glassehr.attendance.DailyWorkSummaryMapper.PunchRecord;
import com.glassehr.attendance.LeaveDtos.TeamLeaveView;
import com.glassehr.attendance.LeaveDtos.TeamView;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import com.glassehr.workperiod.WorkPeriodGuard;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 근태 현황(#40). 사원·부서·시각은 모두 가짜 값(2099년). 오늘 = 2099-03-04(수). */
class AttendanceStatusServiceTest {

    private static final String ENTER = "T1";
    private static final LocalDate TODAY = LocalDate.of(2099, 3, 4);
    private static final YearMonth MARCH = YearMonth.of(2099, 3);
    private static final long DEPT = 10L;
    private static final long SUB = 11L;
    private static final long OTHER = 20L;

    private final DailyWorkSummaryMapper mapper = mock(DailyWorkSummaryMapper.class);
    private final WorkHoursService workHours = mock(WorkHoursService.class);
    private final LeaveService leaves = mock(LeaveService.class);
    private final ApprovedWorkTypes workTypes = mock(ApprovedWorkTypes.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final OrgDeptService org = mock(OrgDeptService.class);
    private final AttendanceRecordPolicyService recordPolicies = mock(AttendanceRecordPolicyService.class);
    private final WorkSummaryOverrideStore store = mock(WorkSummaryOverrideStore.class);
    private AttendanceStatusService service;

    @BeforeEach
    void setUp() {
        service = new AttendanceStatusService(mapper, workHours, leaves, employees, org, recordPolicies,
                new WorkSummaryOverrideService(store, mapper, employees, mock(WorkPeriodGuard.class)), workTypes,
                WeekStartTestSupport.mondayStart(),
                Clock.fixed(Instant.parse("2099-03-04T01:00:00Z"), WorkHoursService.SEOUL));
        DeptNode sub = new DeptNode(SUB, "D11", "가짜1팀", DEPT, null, 1, TODAY, null, List.of());
        DeptNode dept = new DeptNode(DEPT, "D10", "가짜본부", null, 1L, 1, TODAY, null, List.of(sub));
        DeptNode other = new DeptNode(OTHER, "D20", "가짜다른부", null, null, 2, TODAY, null, List.of());
        when(org.tree(ENTER, TODAY)).thenReturn(new OrgTree(TODAY, List.of(dept, other)));
        when(workHours.scheduledDays(eq(ENTER), anyLong(), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            return from.datesUntil(to.plusDays(1))
                    .map(d -> new WorkHoursService.ScheduledDay(d, DayKind.WORKDAY, true, 480)).toList();
        });
    }

    private static Employee emp(long id, String no, Long deptId, LocalDate hire, LocalDate retire) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(no);
        when(e.getName()).thenReturn("가짜" + id);
        when(e.getCurrentDeptId()).thenReturn(deptId);
        when(e.getHireDate()).thenReturn(hire);
        when(e.getRetireDate()).thenReturn(retire);
        return e;
    }

    private static AuthUser user(Long empId, Set<Permission> ps, Set<Long> managed) {
        return new AuthUser("TN1", ENTER, ENTER, "u", empId, Set.of("EMPLOYEE"), ps, managed, "127.0.0.1");
    }

    private static DailyWorkSummaryRow summary(long empId, LocalDate d, int worked, int overtime) {
        return new DailyWorkSummaryRow(empId, d, "WORKDAY", 1L, 480, null, 0, d.atTime(9, 0), d.atTime(18, 0), 60,
                worked, worked, worked - overtime, 0, overtime, 0, 0, 0, null, null, null, null, null, "sys",
                d.atTime(23, 0));
    }

    /** 실적 방식·표시를 바꾼 집계 행(#285 recordMode). */
    private static DailyWorkSummaryRow withMode(DailyWorkSummaryRow r, String mode, String issues) {
        return new DailyWorkSummaryRow(r.empId(), r.workDate(), r.dayKind(), r.patternId(), r.contractMinutes(),
                r.leaveKind(), r.leaveMinutes(), r.workStart(), r.workEnd(), r.breakMinutes(), r.workedMinutes(),
                r.recognizedMinutes(), r.regularMinutes(), r.extraMinutes(), r.overtimeMinutes(), r.nightMinutes(),
                r.holidayMinutes(), r.holidayExcessMinutes(), r.overtimeRate(), r.nightRate(), r.holidayRate(),
                r.holidayExcessRate(), issues, r.calculatedBy(), r.calculatedAt(), mode);
    }

    private static AttendanceRecordPolicyService.VersionView scheduleVersion() {
        return new AttendanceRecordPolicyService.VersionView(LocalDate.of(2099, 1, 1), "가짜 간주 정책", 1, null,
                AttendanceRecordPolicyService.RecordMode.SCHEDULE, null, false, 0, false, 0, false, true, null,
                "sys", null);
    }

    @Test
    void 간주_정책이면_출퇴근_기록이_없어도_오늘은_근무중이고_결근_신청이_있으면_미출근() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        LocalDate hire = LocalDate.of(2099, 1, 1);
        // 사원 목(mock)은 when(...) 밖에서 먼저 만든다(중첩 스텁 금지)
        List<Employee> team = List.of(
                emp(1L, "E1", DEPT, hire, null), emp(2L, "E2", DEPT, hire, null), emp(3L, "E3", DEPT, hire, null));
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, DEPT)).thenReturn(team);
        when(leaves.team(hr, DEPT, TODAY, TODAY)).thenReturn(new TeamView(DEPT, TODAY, TODAY, List.of()));
        // 1: 집계 없음 + 적용 정책 간주 / 2: 집계 행이 간주인데 승인된 결근 신청 / 3: 정책 없음(타각과 같게)
        when(recordPolicies.versionsByDate(ENTER, 1L, TODAY, TODAY)).thenReturn(Map.of(TODAY, scheduleVersion()));
        when(mapper.findRangeForEmps(ENTER, List.of(1L, 2L, 3L), TODAY, TODAY)).thenReturn(List.of(
                withMode(summary(2L, TODAY, 0, 0), "SCHEDULE", WorkHoursService.ISSUE_EXCEPTION_ABSENT)));

        AttendanceStatusService.TeamToday t = service.teamToday(hr, DEPT);

        assertThat(t.employees()).extracting(AttendanceStatusService.EmpToday::status).containsExactly(
                TodayStatus.WORKING, TodayStatus.NOT_IN, TodayStatus.NOT_IN);
    }

    /** 저장하지 않고 계산한 간주 집계 행(#333). */
    private static DailyWorkSummaryRow preview(long empId, LocalDate d, String kind, int worked, String leaveKind,
            int leave) {
        return new DailyWorkSummaryRow(empId, d, kind, 1L, 480, leaveKind, leave, null, null, 60, worked, worked,
                worked, 0, 0, 0, 0, 0, null, null, null, null, null, WorkHoursService.PREVIEW_ACTOR, d.atTime(23, 0),
                "SCHEDULE");
    }

    @Test
    void 간주_날_미계산일은_저장하지_않고_계산한_미확정_값을_보이고_저장된_행과_미래는_그대로() {
        AuthUser me = user(1L, Set.of(Permission.EMP_READ_SELF), Set.of());
        Employee e = emp(1L, "E1", DEPT, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndEmpId(ENTER, 1L)).thenReturn(Optional.of(e));
        LocalDate d1 = MARCH.atDay(1); // 일요일(휴일)
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        LocalDate d3 = LocalDate.of(2099, 3, 3);
        Map<LocalDate, AttendanceRecordPolicyService.VersionView> modes = new java.util.HashMap<>();
        for (LocalDate d = d1; !d.isAfter(TODAY); d = d.plusDays(1)) {
            modes.put(d, scheduleVersion());
        }
        when(recordPolicies.versionsByDate(ENTER, 1L, d1, TODAY)).thenReturn(modes);
        // 2일은 저장된 집계(480분)가 있다.
        when(mapper.findRange(ENTER, 1L, d1, MARCH.atEndOfMonth()))
                .thenReturn(List.of(withMode(summary(1L, d2, 480, 0), "SCHEDULE", null)));
        LocalDate prevMonday = LocalDate.of(2099, 2, 23);
        WorkHoursService.WeekInputs w1 = new WorkHoursService.WeekInputs(ENTER, prevMonday, Set.of(), Map.of());
        WorkHoursService.WeekInputs w2 = new WorkHoursService.WeekInputs(ENTER, d2, Set.of(), Map.of());
        when(workHours.weekInputs(ENTER, prevMonday)).thenReturn(w1);
        when(workHours.weekInputs(ENTER, d2)).thenReturn(w2);
        when(workHours.computeWeek(1L, w1)).thenReturn(List.of(preview(1L, d1, "HOLIDAY", 0, null, 0)));
        when(workHours.computeWeek(1L, w2)).thenReturn(List.of(
                preview(1L, d2, "WORKDAY", 999, null, 0),
                preview(1L, d3, "WORKDAY", 240, "HALF_DAY_AM", 240),
                preview(1L, TODAY, "WORKDAY", 480, null, 0),
                preview(1L, TODAY.plusDays(1), "WORKDAY", 480, null, 0)));

        AttendanceStatusService.MyMonth m = service.myMonth(me, MARCH);

        AttendanceStatusService.CalendarDay h = m.days().get(0);
        assertThat(h.provisional()).isTrue();
        assertThat(h.calculated()).isFalse();
        assertThat(h.dayKind()).isEqualTo("HOLIDAY");
        assertThat(h.workedMinutes()).isZero();
        AttendanceStatusService.CalendarDay saved = m.days().get(1);
        assertThat(saved.calculated()).isTrue();
        assertThat(saved.provisional()).isFalse();
        assertThat(saved.workedMinutes()).isEqualTo(480);
        AttendanceStatusService.CalendarDay half = m.days().get(2);
        assertThat(half.provisional()).isTrue();
        assertThat(half.workedMinutes()).isEqualTo(240);
        assertThat(half.leaveMinutes()).isEqualTo(240);
        assertThat(m.days().get(3).provisional()).isTrue();
        assertThat(m.days().get(3).workedMinutes()).isEqualTo(480);
        AttendanceStatusService.CalendarDay future = m.days().get(4);
        assertThat(future.provisional()).isFalse();
        assertThat(future.workedMinutes()).isNull();
        assertThat(m.totals().workedMinutes()).isEqualTo(0 + 480 + 240 + 480);
        assertThat(m.totals().provisional()).isTrue();
        verify(workHours, never()).weekInputs(ENTER, LocalDate.of(2099, 3, 9));
    }

    @Test
    void 타각_날과_저장된_행만_있는_달은_미확정_계산을_하지_않는다() {
        AuthUser me = user(1L, Set.of(Permission.EMP_READ_SELF), Set.of());
        Employee e = emp(1L, "E1", DEPT, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndEmpId(ENTER, 1L)).thenReturn(Optional.of(e));
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        when(recordPolicies.versionsByDate(ENTER, 1L, MARCH.atDay(1), TODAY)).thenReturn(Map.of(d2,
                new AttendanceRecordPolicyService.VersionView(LocalDate.of(2099, 1, 1), "가짜 타각 정책", 1, null,
                        AttendanceRecordPolicyService.RecordMode.PUNCH, null, false, 0, false, 0, false, true, null,
                        "sys", null)));

        AttendanceStatusService.MyMonth m = service.myMonth(me, MARCH);

        assertThat(m.days()).noneMatch(AttendanceStatusService.CalendarDay::provisional);
        assertThat(m.totals().provisional()).isFalse();
        verify(workHours, never()).computeWeek(anyLong(), any());
    }

    @Test
    void 팀_월간도_간주_미계산일을_미확정으로_보이고_주_입력은_사원끼리_나눠_쓴다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        LocalDate hire = LocalDate.of(2099, 1, 1);
        List<Employee> team = List.of(emp(1L, "E1", SUB, hire, null), emp(2L, "E2", SUB, hire, null));
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, SUB)).thenReturn(team);
        LocalDate from = MARCH.atDay(1);
        LocalDate to = MARCH.atEndOfMonth();
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        when(leaves.team(hr, SUB, from, to)).thenReturn(new TeamView(SUB, from, to, List.of()));
        when(recordPolicies.versionsByDate(eq(ENTER), anyLong(), eq(from), eq(TODAY)))
                .thenReturn(Map.of(d2, scheduleVersion()));
        WorkHoursService.WeekInputs w = new WorkHoursService.WeekInputs(ENTER, d2, Set.of(), Map.of());
        when(workHours.weekInputs(ENTER, d2)).thenReturn(w);
        when(workHours.computeWeek(1L, w)).thenReturn(List.of(preview(1L, d2, "WORKDAY", 480, null, 0)));
        when(workHours.computeWeek(2L, w)).thenReturn(List.of(preview(2L, d2, "WORKDAY", 240, "HALF_DAY_PM", 240)));

        AttendanceStatusService.TeamMonth t = service.teamMonth(hr, SUB, MARCH);

        AttendanceStatusService.EmpMonth a = t.employees().get(0);
        assertThat(a.days().get(1).provisional()).isTrue();
        assertThat(a.days().get(1).workedMinutes()).isEqualTo(480);
        assertThat(a.days().get(2).workedMinutes()).isNull();
        assertThat(a.totals().provisional()).isTrue();
        assertThat(t.employees().get(1).totals().workedMinutes()).isEqualTo(240);
        verify(workHours, times(1)).weekInputs(ENTER, d2);

        assertThat(service.exportTeamMonth(hr, SUB, MARCH).csv())
                .contains("2099-03-02,WORKDAY(미확정),,,480,")
                .contains("2099-03-02,WORKDAY(미확정),,,240,");
    }

    @Test
    void 간주_날은_월간_표에서_퇴근_누락으로_보지_않는다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        Employee one = emp(1L, "E1", SUB, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, SUB)).thenReturn(List.of(one));
        LocalDate from = MARCH.atDay(1);
        LocalDate to = MARCH.atEndOfMonth();
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        LocalDate d3 = LocalDate.of(2099, 3, 3);
        // 2일: 간주로 저장된 집계 / 3일: 집계 없음 + 적용 정책 간주
        when(mapper.findRangeForEmps(ENTER, List.of(1L), from, to))
                .thenReturn(List.of(withMode(summary(1L, d2, 480, 0), "SCHEDULE", null)));
        when(recordPolicies.versionsByDate(ENTER, 1L, d3, d3)).thenReturn(Map.of(d3, scheduleVersion()));
        when(mapper.findPunchesForEmps(ENTER, List.of(1L), from, to.plusDays(1))).thenReturn(List.of(
                new EmpPunch(1L, "IN", d2.atTime(9, 0), d2), new EmpPunch(1L, "IN", d3.atTime(9, 0), d3)));
        when(leaves.team(hr, SUB, from, to)).thenReturn(new TeamView(SUB, from, to, List.of()));

        List<AttendanceStatusService.TeamDay> days = service.teamMonth(hr, SUB, MARCH).employees().get(0).days();

        assertThat(days.get(1).missingOut()).isFalse();
        assertThat(days.get(2).missingOut()).isFalse();
    }

    /** 승인된 근태 구분(#374) 하루 몫. 가짜 코드. */
    private static ApprovedWorkTypes.Day typeDay(String name, boolean recordExempt) {
        return new ApprovedWorkTypes.Day(1L, "T1", name, com.glassehr.code.WorkRecognition.SCHEDULE,
                com.glassehr.code.WorkRecognition.Unit.DAY, null, null, null, recordExempt);
    }

    @Test
    void 출퇴근_기록_면제_근태_구분이_승인된_날은_기록이_없어도_미출근이_아니고_이름을_보인다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        LocalDate hire = LocalDate.of(2099, 1, 1);
        List<Employee> team = List.of(emp(1L, "E1", DEPT, hire, null), emp(2L, "E2", DEPT, hire, null),
                emp(3L, "E3", DEPT, hire, null));
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, DEPT)).thenReturn(team);
        when(leaves.team(hr, DEPT, TODAY, TODAY)).thenReturn(new TeamView(DEPT, TODAY, TODAY, List.of()));
        // 1: 출장(면제) 승인 / 2: 면제 아닌 외근 승인 / 3: 없음
        when(workTypes.ofEmps(eq(ENTER), any(), eq(TODAY), eq(TODAY))).thenReturn(Map.of(
                1L, Map.of(TODAY, List.of(typeDay("출장", true))),
                2L, Map.of(TODAY, List.of(typeDay("외근", false)))));

        AttendanceStatusService.TeamToday t = service.teamToday(hr, DEPT);

        assertThat(t.employees()).extracting(AttendanceStatusService.EmpToday::status).containsExactly(
                TodayStatus.WORKING, TodayStatus.NOT_IN, TodayStatus.NOT_IN);
        assertThat(t.employees()).extracting(AttendanceStatusService.EmpToday::typeName)
                .containsExactly("출장", "외근", null);
    }

    @Test
    void 출퇴근_기록_면제_근태_구분이_승인된_날은_월간_표에서_퇴근_누락으로_보지_않는다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        Employee one = emp(1L, "E1", SUB, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, SUB)).thenReturn(List.of(one));
        LocalDate from = MARCH.atDay(1);
        LocalDate to = MARCH.atEndOfMonth();
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        LocalDate d3 = LocalDate.of(2099, 3, 3);
        when(mapper.findPunchesForEmps(ENTER, List.of(1L), from, to.plusDays(1))).thenReturn(List.of(
                new EmpPunch(1L, "IN", d2.atTime(9, 0), d2), new EmpPunch(1L, "IN", d3.atTime(9, 0), d3)));
        when(leaves.team(hr, SUB, from, to)).thenReturn(new TeamView(SUB, from, to, List.of()));
        when(workTypes.ofEmps(eq(ENTER), any(), eq(from), eq(to)))
                .thenReturn(Map.of(1L, Map.of(d2, List.of(typeDay("출장", true)))));

        List<AttendanceStatusService.TeamDay> days = service.teamMonth(hr, SUB, MARCH).employees().get(0).days();

        assertThat(days.get(1).missingOut()).isFalse();
        assertThat(days.get(1).typeName()).isEqualTo("출장");
        assertThat(days.get(2).missingOut()).isTrue();
        assertThat(days.get(2).typeName()).isNull();
    }

    @Test
    void 앞_반일_기록_면제_구분은_집계가_남긴_퇴근_누락을_월간_표에_그대로_보인다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        Employee one = emp(1L, "E1", SUB, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, SUB)).thenReturn(List.of(one));
        LocalDate from = MARCH.atDay(1);
        LocalDate to = MARCH.atEndOfMonth();
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        LocalDate d3 = LocalDate.of(2099, 3, 3);
        LocalDate d1 = LocalDate.of(2099, 3, 1);
        // 2일: 앞 반일 출장, 집계가 퇴근 누락 유지 / 3일: 뒤 반일 출장, 집계가 퇴근 누락 뺌
        // 1일: 앞 반일 출장, 집계 없음 → 종업을 덮는지 알 수 없어 누락으로 본다
        when(mapper.findRangeForEmps(ENTER, List.of(1L), from, to)).thenReturn(List.of(
                withMode(summary(1L, d2, 240, 0), "PUNCH", "MISSING_OUT"),
                withMode(summary(1L, d3, 480, 0), "PUNCH", "WORK_TYPE_SCHEDULE")));
        when(mapper.findPunchesForEmps(ENTER, List.of(1L), from, to.plusDays(1))).thenReturn(List.of(
                new EmpPunch(1L, "IN", d2.atTime(9, 0), d2), new EmpPunch(1L, "IN", d3.atTime(9, 0), d3),
                new EmpPunch(1L, "IN", d1.atTime(9, 0), d1)));
        when(leaves.team(hr, SUB, from, to)).thenReturn(new TeamView(SUB, from, to, List.of()));
        when(workTypes.ofEmps(eq(ENTER), any(), eq(from), eq(to))).thenReturn(Map.of(1L, Map.of(
                d2, List.of(halfDay(AttendanceTypeRequest.HalfPart.AM)),
                d3, List.of(halfDay(AttendanceTypeRequest.HalfPart.PM)),
                d1, List.of(halfDay(AttendanceTypeRequest.HalfPart.AM)))));

        List<AttendanceStatusService.TeamDay> days = service.teamMonth(hr, SUB, MARCH).employees().get(0).days();

        assertThat(days.get(1).missingOut()).isTrue();
        assertThat(days.get(2).missingOut()).isFalse();
        assertThat(days.get(0).missingOut()).isTrue();
    }

    /** 기록 면제 반일 근태 구분(#374) 하루 몫. 가짜 코드. */
    private static ApprovedWorkTypes.Day halfDay(AttendanceTypeRequest.HalfPart half) {
        return new ApprovedWorkTypes.Day(1L, "T1", "출장", com.glassehr.code.WorkRecognition.SCHEDULE,
                com.glassehr.code.WorkRecognition.Unit.HALF_DAY, half, null, null, true);
    }

    @Test
    void 담당자_수정을_내_캘린더와_월합계에_반영한다() {
        AuthUser me = user(1L, Set.of(Permission.EMP_READ_SELF), Set.of());
        Employee e = emp(1L, "E1", DEPT, MARCH.atDay(1), null);
        when(employees.findByEnterCdAndEmpId(ENTER, 1L)).thenReturn(Optional.of(e));
        when(mapper.findRange(ENTER, 1L, MARCH.atDay(1), MARCH.atEndOfMonth()))
                .thenReturn(List.of(summary(1L, TODAY, 540, 60)));
        when(store.active(ENTER, Set.of(1L), TODAY, TODAY)).thenReturn(List.of(
                new WorkSummaryOverrideStore.Entry(1, 1, TODAY, WorkSummaryOverrideItem.OVERTIME,
                        90, 60, false, "수정", "MANUAL", "sys", TODAY.atTime(18, 0))));

        var month = service.myMonth(me, MARCH);
        assertThat(month.days().get(TODAY.getDayOfMonth() - 1).overtimeMinutes()).isEqualTo(90);
        assertThat(month.totals().overtimeMinutes()).isEqualTo(90);
    }

    @Test
    void 내_캘린더는_날마다_근무분_연장_휴가를_보인다() {
        AuthUser me = user(1L, Set.of(Permission.EMP_READ_SELF), Set.of());
        Employee e = emp(1L, "E1", DEPT, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndEmpId(ENTER, 1L)).thenReturn(Optional.of(e));
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        when(mapper.findRange(ENTER, 1L, MARCH.atDay(1), MARCH.atEndOfMonth()))
                .thenReturn(List.of(summary(1L, d2, 540, 60)));
        when(mapper.findPunches(ENTER, 1L, MARCH.atDay(1), MARCH.atEndOfMonth().plusDays(1))).thenReturn(List.of(
                new PunchRecord("IN", d2.atTime(8, 55), d2), new PunchRecord("OUT", d2.atTime(19, 5), d2)));
        LocalDate d3 = LocalDate.of(2099, 3, 3);
        LeaveDtos.LeaveView leave = new LeaveDtos.LeaveView(5L, 1L, "ANNUAL", "연차", "ANNUAL", true, "DAY", d3, d3,
                1, 1, "1", null, "APPROVED", null, false, null, null, null, null,
                List.of(new LeaveDtos.DayView(d3, "ANNUAL", 480, "1", true)), null);
        LeaveDtos.LeaveView rejected = new LeaveDtos.LeaveView(6L, 1L, "ANNUAL", "연차", "ANNUAL", true, "DAY", d2,
                d2, 1, 1, "1", null, "REJECTED", null, false, null, null, null, null,
                List.of(new LeaveDtos.DayView(d2, "ANNUAL", 480, "1", true)), null);
        when(leaves.list(me, 1L, MARCH.atDay(1), MARCH.atEndOfMonth())).thenReturn(List.of(leave, rejected));

        AttendanceStatusService.MyMonth m = service.myMonth(me, MARCH);

        assertThat(m.days()).hasSize(31);
        AttendanceStatusService.CalendarDay day2 = m.days().get(1);
        assertThat(day2.calculated()).isTrue();
        assertThat(day2.workedMinutes()).isEqualTo(540);
        assertThat(day2.overtimeMinutes()).isEqualTo(60);
        assertThat(day2.firstIn()).isEqualTo(LocalDateTime.of(2099, 3, 2, 8, 55));
        assertThat(day2.lastOut()).isEqualTo(LocalDateTime.of(2099, 3, 2, 19, 5));
        assertThat(day2.leaves()).isEmpty();
        AttendanceStatusService.CalendarDay day3 = m.days().get(2);
        assertThat(day3.calculated()).isFalse();
        assertThat(day3.dayKind()).isEqualTo("WORKDAY");
        assertThat(day3.leaves()).extracting(AttendanceStatusService.LeaveMark::typeName).containsExactly("연차");
        assertThat(m.totals().workedMinutes()).isEqualTo(540);
        assertThat(m.totals().overtimeMinutes()).isEqualTo(60);
        assertThat(m.totals().leaveDays()).isEqualTo(1);
    }

    @Test
    void 사원과_연결되지_않은_계정은_내_캘린더를_못_본다() {
        assertThatThrownBy(() -> service.myMonth(user(null, Set.of(Permission.EMP_READ_ALL), Set.of()), MARCH))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 부서장은_맡은_부서만_고를_수_있고_범위_밖은_거부() {
        AuthUser head = user(1L, Set.of(Permission.EMP_READ_DEPT), Set.of(DEPT, SUB));
        Employee self = emp(1L, "E1", DEPT, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndEmpId(ENTER, 1L)).thenReturn(Optional.of(self));
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, DEPT)).thenReturn(List.of());

        AttendanceStatusService.TeamToday t = service.teamToday(head, null);
        assertThat(t.deptId()).isEqualTo(DEPT);
        assertThat(t.depts()).extracting(AttendanceStatusService.DeptOption::deptId).containsExactly(DEPT, SUB);

        assertThatThrownBy(() -> service.teamToday(head, OTHER)).isInstanceOf(AttendanceException.class)
                .hasMessageContaining("권한");
        assertThatThrownBy(() -> service.teamMonth(head, OTHER, MARCH)).isInstanceOf(AttendanceException.class);
        verify(employees, never()).findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, OTHER);
    }

    @Test
    void 맡은_부서가_없으면_거부() {
        assertThatThrownBy(() -> service.teamToday(user(1L, Set.of(Permission.EMP_READ_DEPT), Set.of()), null))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 오늘_상태_요약은_근무중_퇴근_휴가_미출근_휴무로_나눈다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        when(employees.findByEnterCdAndEmpId(ENTER, 9L)).thenReturn(Optional.empty());
        LocalDate hire = LocalDate.of(2099, 1, 1);
        List<Employee> members = List.of(emp(1L, "E1", DEPT, hire, null), emp(2L, "E2", DEPT, hire, null),
                emp(3L, "E3", DEPT, hire, null), emp(4L, "E4", DEPT, hire, null), emp(5L, "E5", DEPT, hire, null),
                emp(6L, "E6", DEPT, hire, TODAY.minusDays(1)), emp(7L, "E7", DEPT, TODAY.plusDays(1), null));
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, DEPT)).thenReturn(members);
        when(mapper.findPunchesForEmps(ENTER, List.of(1L, 2L, 3L, 4L, 5L), TODAY, TODAY)).thenReturn(List.of(
                new EmpPunch(1L, "IN", TODAY.atTime(9, 0), TODAY),
                new EmpPunch(2L, "IN", TODAY.atTime(7, 0), TODAY),
                new EmpPunch(2L, "OUT", TODAY.atTime(9, 30), TODAY)));
        when(leaves.team(hr, DEPT, TODAY, TODAY)).thenReturn(new TeamView(DEPT, TODAY, TODAY, List.of(
                new TeamLeaveView(1L, 3L, "가짜3", "휴가", "DAY", TODAY, TODAY, "APPROVED", List.of(TODAY)),
                new TeamLeaveView(2L, 4L, "가짜4", "연차", "DAY", TODAY, TODAY, "IN_PROGRESS", List.of(TODAY)))));
        when(workHours.scheduledDays(ENTER, 5L, TODAY, TODAY))
                .thenReturn(List.of(new WorkHoursService.ScheduledDay(TODAY, DayKind.OFFDAY, true, 0)));

        AttendanceStatusService.TeamToday t = service.teamToday(hr, DEPT);

        assertThat(t.employees()).extracting(AttendanceStatusService.EmpToday::status).containsExactly(
                TodayStatus.WORKING, TodayStatus.DONE, TodayStatus.LEAVE, TodayStatus.NOT_IN, TodayStatus.OFF);
        assertThat(t.employees().get(2).leaveName()).isEqualTo("휴가");
        assertThat(t.counts()).containsEntry(TodayStatus.WORKING, 1).containsEntry(TodayStatus.DONE, 1)
                .containsEntry(TodayStatus.LEAVE, 1).containsEntry(TodayStatus.NOT_IN, 1)
                .containsEntry(TodayStatus.OFF, 1);
        assertThat(t.depts()).hasSize(3);
    }

    @Test
    void 오늘_퇴근_후_다시_출근하면_마지막_기록에_따라_근무중이다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        Employee one = emp(1L, "E1", DEPT, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, DEPT)).thenReturn(List.of(one));
        when(mapper.findPunchesForEmps(ENTER, List.of(1L), TODAY, TODAY)).thenReturn(List.of(
                new EmpPunch(1L, "IN", TODAY.atTime(9, 0), TODAY),
                new EmpPunch(1L, "OUT", TODAY.atTime(12, 0), TODAY),
                new EmpPunch(1L, "IN", TODAY.atTime(13, 0), TODAY)));
        when(leaves.team(hr, DEPT, TODAY, TODAY)).thenReturn(new TeamView(DEPT, TODAY, TODAY, List.of()));

        AttendanceStatusService.TeamToday t = service.teamToday(hr, DEPT);

        assertThat(t.employees().get(0).status()).isEqualTo(TodayStatus.WORKING);
        assertThat(t.counts()).containsEntry(TodayStatus.WORKING, 1).containsEntry(TodayStatus.DONE, 0);
    }

    @Test
    void 월간_표와_CSV는_같은_값이고_퇴근_누락과_결재_중_휴가를_표시한다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        LocalDate hire = LocalDate.of(2099, 1, 1);
        Employee one = emp(1L, "=E1", SUB, hire, null);
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, SUB)).thenReturn(List.of(one));
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        LocalDate d3 = LocalDate.of(2099, 3, 3);
        LocalDate from = MARCH.atDay(1);
        LocalDate to = MARCH.atEndOfMonth();
        when(mapper.findRangeForEmps(ENTER, List.of(1L), from, to)).thenReturn(List.of(summary(1L, d2, 600, 120)));
        when(mapper.findPunchesForEmps(ENTER, List.of(1L), from, to.plusDays(1))).thenReturn(List.of(
                new EmpPunch(1L, "IN", d2.atTime(9, 0), d2), new EmpPunch(1L, "OUT", d2.atTime(20, 0), d2),
                new EmpPunch(1L, "IN", d3.atTime(9, 0), d3)));
        LocalDate d10 = LocalDate.of(2099, 3, 10);
        when(leaves.team(hr, SUB, from, to)).thenReturn(new TeamView(SUB, from, to, List.of(
                new TeamLeaveView(1L, 1L, "가짜1", "연차", "DAY", d10, d10, "IN_PROGRESS", List.of(d10)))));

        AttendanceStatusService.TeamMonth t = service.teamMonth(hr, SUB, MARCH);
        AttendanceStatusService.EmpMonth e = t.employees().get(0);
        assertThat(e.days()).hasSize(31);
        assertThat(e.days().get(1).workedMinutes()).isEqualTo(600);
        assertThat(e.days().get(1).overtimeMinutes()).isEqualTo(120);
        assertThat(e.days().get(2).missingOut()).isTrue();
        assertThat(e.days().get(9).leavePending()).isTrue();
        assertThat(e.totals().leaveDays()).isZero();
        assertThat(e.totals().overtimeMinutes()).isEqualTo(120);

        AttendanceStatusService.Export x = service.exportTeamMonth(hr, SUB, MARCH);
        assertThat(x.csv()).startsWith("﻿사번,성명,일자");
        assertThat(x.csv()).contains("'=E1,가짜1,2099-03-02,WORKDAY,09:00,20:00,600,120,,\r\n");
        assertThat(x.csv()).contains("'=E1,가짜1,2099-03-03,,09:00,,,,,Y\r\n");
        assertThat(x.csv()).contains("2099-03-10,,,,,,연차(결재 중),");
        assertThat(x.csv().split("\r\n")).hasSize(1 + 31);
        assertThat(x.empIds()).containsExactly(1L);
        assertThat(x.fileName()).isEqualTo("attendance-2099-03-11.csv");
    }

    @Test
    void 자정을_넘긴_퇴근은_출근일에_연결하고_다음_날_퇴근_누락으로_보지_않는다() {
        AuthUser hr = user(9L, Set.of(Permission.EMP_READ_ALL), Set.of());
        Employee one = emp(1L, "E1", SUB, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, SUB)).thenReturn(List.of(one));
        LocalDate from = MARCH.atDay(1);
        LocalDate to = MARCH.atEndOfMonth();
        LocalDate last = MARCH.atEndOfMonth();
        when(mapper.findPunchesForEmps(ENTER, List.of(1L), from, to.plusDays(1))).thenReturn(List.of(
                new EmpPunch(1L, "IN", last.atTime(22, 0), last),
                new EmpPunch(1L, "OUT", last.plusDays(1).atTime(7, 0), last.plusDays(1))));
        when(leaves.team(hr, SUB, from, to)).thenReturn(new TeamView(SUB, from, to, List.of()));

        AttendanceStatusService.TeamDay day = service.teamMonth(hr, SUB, MARCH).employees().get(0).days().get(30);

        assertThat(day.firstIn()).isEqualTo(last.atTime(22, 0));
        assertThat(day.lastOut()).isEqualTo(last.plusDays(1).atTime(7, 0));
        assertThat(day.missingOut()).isFalse();
    }

    @Test
    void 휴일근로는_기준시간과_초과시간을_합산한다() {
        AuthUser me = user(1L, Set.of(Permission.EMP_READ_SELF), Set.of());
        Employee one = emp(1L, "E1", DEPT, LocalDate.of(2099, 1, 1), null);
        when(employees.findByEnterCdAndEmpId(ENTER, 1L)).thenReturn(Optional.of(one));
        LocalDate d2 = LocalDate.of(2099, 3, 2);
        DailyWorkSummaryRow row = summary(1L, d2, 600, 0);
        row = new DailyWorkSummaryRow(row.empId(), row.workDate(), row.dayKind(), row.patternId(),
                row.contractMinutes(), row.leaveKind(), row.leaveMinutes(), row.workStart(), row.workEnd(),
                row.breakMinutes(), row.workedMinutes(), row.recognizedMinutes(), row.regularMinutes(),
                row.extraMinutes(), row.overtimeMinutes(), row.nightMinutes(), 480, 120, row.overtimeRate(),
                row.nightRate(), row.holidayRate(), row.holidayExcessRate(), row.issues(), row.calculatedBy(),
                row.calculatedAt());
        when(mapper.findRange(ENTER, 1L, MARCH.atDay(1), MARCH.atEndOfMonth())).thenReturn(List.of(row));
        when(mapper.findPunches(ENTER, 1L, MARCH.atDay(1), MARCH.atEndOfMonth().plusDays(1)))
                .thenReturn(List.of());
        when(leaves.list(me, 1L, MARCH.atDay(1), MARCH.atEndOfMonth())).thenReturn(List.of());

        AttendanceStatusService.MyMonth month = service.myMonth(me, MARCH);

        assertThat(month.days().get(1).holidayMinutes()).isEqualTo(600);
        assertThat(month.totals().holidayMinutes()).isEqualTo(600);
    }
}
