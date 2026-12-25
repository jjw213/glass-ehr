package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.DailyWorkSummaryMapper.PunchRecord;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.attendance.WorkHoursService.Shift;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** 원자료 모으기·근무 짝짓기·재계산 저장. 기준값은 테스트 입력(법령 정답 아님). 날짜는 가짜 값(2099-03-02 월요일). */
class WorkHoursServiceTest {

    private static final String ENTER = "C001";
    private static final long EMP = 7L;
    private static final long PATTERN = 3L;
    private static final LocalDate MON = LocalDate.of(2099, 3, 2);

    private DailyWorkSummaryMapper mapper;
    private EmpWorkPatternRepository assignments;
    private WorkPatternRepository patterns;
    private HolidayService holidays;
    private ApprovedLeaveProvider leaves;
    private ApprovedOvertimeProvider overtimes;
    private WorkHoursLegalRules legalRules;
    private EmployeeRepository employees;
    private WorkPolicyService policies;
    private WorkHoursService service;
    private WorkPeriodGuard periodGuard;
    private AttendanceRecordPolicyService recordPolicies;
    private AttendanceExceptionRequestRepository exceptions;
    private final ApprovedWorkTypes workTypes = mock(ApprovedWorkTypes.class);

    // --- 일별 근무 실적(#285): 근태 실적 기준 정책별 ---

    private static AttendanceRecordPolicyService.VersionView recordPolicy(AttendanceRecordPolicyService.RecordMode mode,
            AttendanceRecordPolicyService.MissingPunch missing, boolean late, int lateGrace, boolean early,
            int earlyGrace) {
        return new AttendanceRecordPolicyService.VersionView(LocalDate.of(2099, 1, 1), "정책", null, null, mode,
                missing, late, lateGrace, early, earlyGrace, false, true, null, "hr1", null);
    }

    private static final AttendanceRecordPolicyService.VersionView SCHEDULE = recordPolicy(
            AttendanceRecordPolicyService.RecordMode.SCHEDULE, null, false, 0, false, 0);

    private static AttendanceRecordPolicyService.VersionView punchPolicy(AttendanceRecordPolicyService.MissingPunch m) {
        return recordPolicy(AttendanceRecordPolicyService.RecordMode.PUNCH, m, false, 0, false, 0);
    }

    /** 날짜별 적용 정책. fn 이 null 을 주는 날은 정책 없음. */
    private void recordPolicyIs(java.util.function.Function<LocalDate, AttendanceRecordPolicyService.VersionView> fn) {
        when(recordPolicies.versionsByDate(eq(ENTER), eq(EMP), any(), any())).thenAnswer(inv -> {
            Map<LocalDate, AttendanceRecordPolicyService.VersionView> m = new java.util.HashMap<>();
            LocalDate to = inv.getArgument(3);
            for (LocalDate d = inv.getArgument(2); !d.isAfter(to); d = d.plusDays(1)) {
                AttendanceRecordPolicyService.VersionView v = fn.apply(d);
                if (v != null) {
                    m.put(d, v);
                }
            }
            return m;
        });
    }

    @Test
    void 간주_정책이면_출근_기록_없이도_소정근로시간을_일한_것으로_본다() {
        recordPolicyIs(d -> SCHEDULE);
        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");
        DailyWorkSummaryRow wed = rows.get(2);
        assertThat(wed.workedMinutes()).isEqualTo(480);
        assertThat(wed.regularMinutes()).isEqualTo(480);
        assertThat(wed.breakMinutes()).isEqualTo(60);
        assertThat(wed.workStart()).isNull();
        assertThat(wed.issues()).isNull();
        assertThat(wed.recordMode()).isEqualTo("SCHEDULE");
        // 휴무일·주휴일은 근무일정 구간이 없다
        assertThat(rows.get(5).workedMinutes()).isZero();
        assertThat(rows.get(6).workedMinutes()).isZero();
    }

    @Test
    void 근태_종료일_뒤와_재구독_전_빈_기간은_집계_행을_만들지_않는다() {
        // #430: 수요일(3/4) 종료, 3/6(금)~3/7(토)는 재구독 전 빈 기간이었다고 둔다. 간주 정책이라도 결근·근무를 만들지 않는다.
        recordPolicyIs(d -> SCHEDULE);
        com.glassehr.tenant.EnterCompanyGate companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        LocalDate wed = MON.plusDays(2);
        service.setModuleWindow(new com.glassehr.tenant.ModuleWindow(companies,
                new com.glassehr.tenant.TenantModuleResolver() {
                    @Override
                    public java.util.Set<String> enabledModules(String tenantId) {
                        return java.util.Set.of("hr");
                    }

                    @Override
                    public LocalDate lastOnDay(String tenantId, String moduleId) {
                        return wed;
                    }
                }));
        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");
        assertThat(rows).extracting(DailyWorkSummaryRow::workDate).containsExactly(MON, MON.plusDays(1), wed);
        verify(mapper, times(3)).insert(eq(ENTER), any());

        service.setModuleWindow(new com.glassehr.tenant.ModuleWindow(companies,
                new com.glassehr.tenant.TenantModuleResolver() {
                    @Override
                    public java.util.Set<String> enabledModules(String tenantId) {
                        return java.util.Set.of("hr", "attendance");
                    }

                    @Override
                    public List<com.glassehr.tenant.ModuleGap> gaps(String tenantId, String moduleId) {
                        return List.of(new com.glassehr.tenant.ModuleGap(MON.plusDays(4), MON.plusDays(5)));
                    }
                }));
        assertThat(service.recalculate(ENTER, EMP, MON, MON, "hr1")).extracting(DailyWorkSummaryRow::workDate)
                .containsExactly(MON, MON.plusDays(1), wed, MON.plusDays(3), MON.plusDays(6));
    }

    @Test
    void 재구독_전_빈_날의_간주_근무는_주간_누계에_넣지_않는다() {
        // #430 리뷰: 월요일이 빈 기간이고 화요일부터 재구독. 화~금 간주 4일(1,920분) + 토요일(휴무일) 승인 근로 240분은
        // 1주 기준시간(2,400분) 안이므로 연장이 아니다. 빈 월요일의 간주 480분을 누계에 넣으면 토요일이 연장으로 잘못 분류된다.
        recordPolicyIs(d -> SCHEDULE);
        LocalDate sat = MON.plusDays(5);
        when(overtimes.approvedWork(ENTER, EMP, MON, MON.plusDays(6))).thenReturn(List.of(
                new ApprovedOvertimeProvider.ApprovedWork(sat, sat.atTime(14, 0), sat.atTime(18, 0), 0)));
        com.glassehr.tenant.EnterCompanyGate companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        service.setModuleWindow(new com.glassehr.tenant.ModuleWindow(companies,
                new com.glassehr.tenant.TenantModuleResolver() {
                    @Override
                    public java.util.Set<String> enabledModules(String tenantId) {
                        return java.util.Set.of("hr", "attendance");
                    }

                    @Override
                    public List<com.glassehr.tenant.ModuleGap> gaps(String tenantId, String moduleId) {
                        return List.of(new com.glassehr.tenant.ModuleGap(MON, MON));
                    }
                }));

        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");

        assertThat(rows).extracting(DailyWorkSummaryRow::workDate).doesNotContain(MON);
        DailyWorkSummaryRow saturday = rows.stream().filter(r -> r.workDate().equals(sat)).findFirst().orElseThrow();
        assertThat(saturday.workedMinutes()).isEqualTo(240);
        assertThat(saturday.overtimeMinutes()).isZero();
        assertThat(saturday.extraMinutes()).isEqualTo(240);
    }

    @Test
    void 간주_정책은_퇴직일_이후의_근로를_집계하지_않는다() {
        recordPolicyIs(d -> SCHEDULE);
        Employee employee = employees.findByEnterCdAndEmpId(ENTER, EMP).orElseThrow();
        when(employee.getHireDate()).thenReturn(LocalDate.of(2099, 1, 1));
        when(employee.getRetireDate()).thenReturn(MON.plusDays(2));

        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");

        assertThat(rows.subList(0, 3)).extracting(DailyWorkSummaryRow::workedMinutes)
                .containsExactly(480, 480, 480);
        assertThat(rows.subList(3, 7)).extracting(DailyWorkSummaryRow::workedMinutes)
                .containsExactly(0, 0, 0, 0);
    }

    @Test
    void 간주_정책은_출퇴근_기록과_관계없이_근무일정대로이고_종일_휴가와_반차를_뺀다() {
        recordPolicyIs(d -> SCHEDULE);
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(7, 0)), punch(AttendancePunch.Type.OUT, wed.atTime(22, 0)));
        when(leaves.approvedLeaves(any(), anyLong(), any(), any())).thenReturn(Map.of(
                MON, new WorkHoursCalculator.Leave(WorkHoursCalculator.LeaveKind.FULL_DAY, 480, true),
                MON.plusDays(1), new WorkHoursCalculator.Leave(WorkHoursCalculator.LeaveKind.HALF_DAY_AM, 240, true)));
        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");
        assertThat(rows.get(2).workedMinutes()).isEqualTo(480);
        assertThat(rows.get(2).overtimeMinutes()).isZero();
        assertThat(rows.get(0).workedMinutes()).isZero();
        // 오전 반차 240분(휴게 아닌 분): 09:00~12:00 180분 + 13:00~14:00 60분을 빼고 14:00~18:00 240분
        assertThat(rows.get(1).workedMinutes()).isEqualTo(240);
    }

    @Test
    void 간주_정책에서_승인된_연장근로_신청은_집계에_들어간다() {
        recordPolicyIs(d -> SCHEDULE);
        LocalDate wed = MON.plusDays(2);
        when(overtimes.approvedWork(ENTER, EMP, MON, MON.plusDays(6))).thenReturn(List.of(
                new ApprovedOvertimeProvider.ApprovedWork(wed, wed.atTime(18, 0), wed.atTime(20, 30), 30)));
        when(overtimes.approvedDates(ENTER, EMP, MON, MON.plusDays(6))).thenReturn(Set.of(wed));
        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, wed, wed, "hr1").get(2);
        assertThat(w.workedMinutes()).isEqualTo(600);
        assertThat(w.overtimeMinutes()).isEqualTo(120);
        assertThat(w.issues()).isNull();
    }

    @Test
    void 자정을_넘긴_승인근로와_다음_날_일정의_겹친_시각은_한_번만_집계한다() {
        recordPolicyIs(d -> SCHEDULE);
        LocalDate tue = MON.plusDays(1);
        when(overtimes.approvedWork(ENTER, EMP, MON, MON.plusDays(6))).thenReturn(List.of(
                new ApprovedOvertimeProvider.ApprovedWork(MON, MON.atTime(22, 0), tue.atTime(10, 0), 0)));
        when(overtimes.approvedDates(ENTER, EMP, MON, MON.plusDays(6))).thenReturn(Set.of(MON));

        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, tue, "hr1");

        assertThat(rows.get(0).workedMinutes()).isEqualTo(1200); // 일정 480분 + 신청 720분
        assertThat(rows.get(1).workedMinutes()).isEqualTo(420); // 09:00~10:00 중복을 제외한 일정
        assertThat(rows.get(0).workedMinutes() + rows.get(1).workedMinutes()).isEqualTo(1620);
    }

    @Test
    void 다음_날짜에서는_앞_날짜의_휴게를_뺀_실근로_구간만_뺀다() {
        // 월 22:00~화 07:00(휴게 05:00~06:00) 야간조 다음 화 05:00~14:00(휴게 10:00~11:00) 주간조: 실제 겹친 근로는 06:00~07:00 뿐.
        LocalDate tue = MON.plusDays(1);
        WorkHoursCalculator.Interval monWork = new WorkHoursCalculator.Interval(MON.atTime(22, 0), tue.atTime(7, 0));
        List<WorkHoursCalculator.Interval> monBreaks = List.of(
                new WorkHoursCalculator.Interval(tue.atTime(5, 0), tue.atTime(6, 0)));
        List<WorkHoursCalculator.Interval> claimed = WorkHoursService.actualWork(List.of(monWork), monBreaks);

        List<WorkHoursCalculator.Interval> tueWork = WorkHoursService.excludeClaimedWork(
                List.of(new WorkHoursCalculator.Interval(tue.atTime(5, 0), tue.atTime(14, 0))), claimed);
        List<WorkHoursCalculator.Interval> tueActual = WorkHoursService.actualWork(tueWork,
                List.of(new WorkHoursCalculator.Interval(tue.atTime(10, 0), tue.atTime(11, 0))));

        java.util.function.ToLongFunction<List<WorkHoursCalculator.Interval>> minutes = l -> l.stream()
                .mapToLong(i -> java.time.Duration.between(i.start(), i.end()).toMinutes()).sum();
        assertThat(minutes.applyAsLong(claimed)).isEqualTo(480);
        assertThat(tueWork).containsExactly(
                new WorkHoursCalculator.Interval(tue.atTime(5, 0), tue.atTime(6, 0)),
                new WorkHoursCalculator.Interval(tue.atTime(7, 0), tue.atTime(14, 0)));
        assertThat(minutes.applyAsLong(claimed) + minutes.applyAsLong(tueActual)).isEqualTo(900);
    }

    @Test
    void 간주_정책에서_휴일근로_신청의_휴게는_구간_안의_근무유형_휴게와_중복_공제하지_않는다() {
        recordPolicyIs(d -> SCHEDULE);
        LocalDate sun = MON.plusDays(6);
        when(overtimes.approvedWork(ENTER, EMP, MON, MON.plusDays(6))).thenReturn(List.of(
                new ApprovedOvertimeProvider.ApprovedWork(sun, sun.atTime(9, 0), sun.atTime(18, 0), 60)));
        when(overtimes.approvedDates(ENTER, EMP, MON, MON.plusDays(6))).thenReturn(Set.of(sun));
        DailyWorkSummaryRow r = service.recalculate(ENTER, EMP, sun, sun, "hr1").get(6);
        // 09:00~18:00 540분 − 휴게 60분(근무유형 휴게 12:00~13:00 으로 충당) = 480분
        assertThat(r.workedMinutes()).isEqualTo(480);
        assertThat(r.breakMinutes()).isEqualTo(60);
        assertThat(r.holidayMinutes()).isEqualTo(480);
    }

    @Test
    void 신청_휴게는_구간_안의_기존_휴게를_먼저_치고_모자란_분만_앞쪽_틈에_둔다() {
        LocalDate d = MON;
        ApprovedOvertimeProvider.ApprovedWork w =
                new ApprovedOvertimeProvider.ApprovedWork(d, d.atTime(9, 0), d.atTime(18, 0), 90);
        List<WorkHoursCalculator.Interval> existing = List.of(
                new WorkHoursCalculator.Interval(d.atTime(8, 30), d.atTime(9, 30)),
                new WorkHoursCalculator.Interval(d.atTime(12, 0), d.atTime(13, 0)));
        // 구간 안 기존 휴게 30 + 60 = 90분이라 더 둘 게 없다
        assertThat(WorkHoursService.requestBreaks(w, existing)).isEmpty();
        ApprovedOvertimeProvider.ApprovedWork longer =
                new ApprovedOvertimeProvider.ApprovedWork(d, d.atTime(9, 0), d.atTime(18, 0), 120);
        assertThat(WorkHoursService.requestBreaks(longer, existing)).containsExactly(
                new WorkHoursCalculator.Interval(d.atTime(9, 30), d.atTime(10, 0)));
        assertThat(WorkHoursService.requestBreaks(longer, List.of())).containsExactly(
                new WorkHoursCalculator.Interval(d.atTime(9, 0), d.atTime(11, 0)));
    }

    private static AttendanceExceptionRequest approvedException(LocalDate d, AttendanceExceptionRequest.Kind kind,
            Integer minutes) {
        AttendanceExceptionRequest r = new AttendanceExceptionRequest(ENTER, EMP, d, kind, minutes, "사유",
                d.atStartOfDay());
        r.decide(AttendanceExceptionRequest.Status.APPROVED, d.atStartOfDay());
        return r;
    }

    @Test
    void 간주_정책에서_승인된_결근_지각_조퇴_신청을_근무일정에서_뺀다() {
        recordPolicyIs(d -> SCHEDULE);
        LocalDate tue = MON.plusDays(1);
        LocalDate wed = MON.plusDays(2);
        when(exceptions.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(ENTER, EMP, MON, MON.plusDays(6),
                List.of(AttendanceExceptionRequest.Status.APPROVED))).thenReturn(List.of(
                        approvedException(MON, AttendanceExceptionRequest.Kind.ABSENT, null),
                        approvedException(tue, AttendanceExceptionRequest.Kind.LATE, 30),
                        approvedException(wed, AttendanceExceptionRequest.Kind.LATE, 60),
                        approvedException(wed, AttendanceExceptionRequest.Kind.EARLY_LEAVE, 120)));
        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");
        assertThat(rows.get(0).workedMinutes()).isZero();
        assertThat(rows.get(0).issues()).isEqualTo(WorkHoursService.ISSUE_EXCEPTION_ABSENT);
        // 09:30~18:00, 휴게 60분 → 450분
        assertThat(rows.get(1).workedMinutes()).isEqualTo(450);
        assertThat(rows.get(1).issues()).isEqualTo(WorkHoursService.ISSUE_LATE);
        // 10:00~16:00, 휴게 60분 → 300분
        assertThat(rows.get(2).workedMinutes()).isEqualTo(300);
        assertThat(rows.get(2).issues()).contains(WorkHoursService.ISSUE_LATE, WorkHoursService.ISSUE_EARLY_LEAVE);
        assertThat(rows.get(3).workedMinutes()).isEqualTo(480);
    }

    // --- 근태 구분 신청(#374): 코드 속성의 근무 인정 방식대로 ---

    private static ApprovedWorkTypes.Day workType(String name, com.glassehr.code.WorkRecognition recognition,
            com.glassehr.code.WorkRecognition.Unit unit, AttendanceTypeRequest.HalfPart half, Integer startMin,
            Integer endMin, boolean recordExempt) {
        return new ApprovedWorkTypes.Day(1L, "T1", name, recognition, unit, half, startMin, endMin, recordExempt);
    }

    private void workTypesAre(Map<LocalDate, List<ApprovedWorkTypes.Day>> byDate) {
        when(workTypes.of(eq(ENTER), eq(EMP), any(), any())).thenReturn(byDate);
    }

    @Test
    void 출장_간주_종일_외근_기록대로_시간_반일_출장과_반일_근무가_섞인_주의_집계() {
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        LocalDate tue = MON.plusDays(1);
        LocalDate wed = MON.plusDays(2);
        LocalDate thu = MON.plusDays(3);
        LocalDate fri = MON.plusDays(4);
        punchesAre(
                // 화: 09:00~16:00 근무, 13:00~18:00 외근(기록대로) → 기록대로 09:00~16:00
                punch(AttendancePunch.Type.IN, tue.atTime(9, 0)), punch(AttendancePunch.Type.OUT, tue.atTime(16, 0)),
                // 수: 오전 반일 출장(간주) + 오후 14:00~18:00 근무
                punch(AttendancePunch.Type.IN, wed.atTime(14, 0)), punch(AttendancePunch.Type.OUT, wed.atTime(18, 0)),
                punch(AttendancePunch.Type.IN, fri.atTime(9, 0)), punch(AttendancePunch.Type.OUT, fri.atTime(18, 0)));
        workTypesAre(Map.of(
                MON, List.of(workType("출장", com.glassehr.code.WorkRecognition.SCHEDULE,
                        com.glassehr.code.WorkRecognition.Unit.DAY, null, null, null, true)),
                tue, List.of(workType("외근", com.glassehr.code.WorkRecognition.RECORD,
                        com.glassehr.code.WorkRecognition.Unit.HOUR, null, 13 * 60, 18 * 60, false)),
                wed, List.of(workType("출장", com.glassehr.code.WorkRecognition.SCHEDULE,
                        com.glassehr.code.WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.AM, null, null,
                        true)),
                // 목: 외근(기록대로) 종일인데 출퇴근 기록이 없으면 0
                thu, List.of(workType("외근", com.glassehr.code.WorkRecognition.RECORD,
                        com.glassehr.code.WorkRecognition.Unit.DAY, null, null, null, false))));

        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");

        // 월: 출장(간주·종일) 기록 없이 근무일정 09:00~18:00, 휴게 60분 → 480분
        assertThat(rows.get(0).workedMinutes()).isEqualTo(480);
        assertThat(rows.get(0).issues()).isEqualTo(WorkHoursService.ISSUE_WORK_TYPE_SCHEDULE);
        // 화: 09:00~16:00, 휴게 60분 → 360분
        assertThat(rows.get(1).workedMinutes()).isEqualTo(360);
        // 수: 반일 출장 09:00~14:00(휴게 제외 240분) + 근무 14:00~18:00 240분 → 480분, 지각 표시 없음
        assertThat(rows.get(2).workedMinutes()).isEqualTo(480);
        assertThat(rows.get(2).issues()).isEqualTo(WorkHoursService.ISSUE_WORK_TYPE_SCHEDULE);
        assertThat(rows.get(3).workedMinutes()).isZero();
        assertThat(rows.get(4).workedMinutes()).isEqualTo(480);
        assertThat(rows.stream().mapToInt(DailyWorkSummaryRow::workedMinutes).sum()).isEqualTo(480 * 3 + 360);
    }

    @Test
    void 근무로_보지_않는_근태_구분은_덮는_구간을_0으로_한다() {
        recordPolicyIs(d -> SCHEDULE);
        workTypesAre(Map.of(MON, List.of(workType("교육", com.glassehr.code.WorkRecognition.NONE,
                com.glassehr.code.WorkRecognition.Unit.HOUR, null, 14 * 60, 18 * 60, false))));
        // 09:00~14:00, 휴게 60분 → 240분
        assertThat(service.recalculate(ENTER, EMP, MON, MON, "hr1").get(0).workedMinutes()).isEqualTo(240);
    }

    @Test
    void 가져온_근무_아님_구분은_출퇴근_기록이_있어도_덮는_구간을_0으로_한다() {
        // #399 리뷰: 09~18시 출근 행에 종일 NONE 구분을 가져오면 실근로 0.
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        punchesAre(punch(AttendancePunch.Type.IN, MON.atTime(9, 0)), punch(AttendancePunch.Type.OUT, MON.atTime(18, 0)));
        when(mapper.findTypeUses(eq(ENTER), eq(EMP), any(), any())).thenReturn(List.of(
                new DailyWorkSummaryMapper.TypeUse(MON, "DAY", null, "NONE", "N")));
        assertThat(service.recalculate(ENTER, EMP, MON, MON, "hr1").get(0).workedMinutes()).isZero();
    }

    @Test
    void 간주_정책에서도_가져온_반일_근무_아님_구분을_뺀다() {
        recordPolicyIs(d -> SCHEDULE);
        when(mapper.findTypeUses(eq(ENTER), eq(EMP), any(), any())).thenReturn(List.of(
                new DailyWorkSummaryMapper.TypeUse(MON, "HALF_PM", null, "NONE", "N")));
        // 근무일정 480분 중 뒤 절반(240분)을 뺀다.
        assertThat(service.recalculate(ENTER, EMP, MON, MON, "hr1").get(0).workedMinutes()).isEqualTo(240);
    }

    @Test
    void 가져온_종일_간주_구분은_출퇴근_기록_없이_근무일정을_인정한다() {
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        when(mapper.findTypeUses(eq(ENTER), eq(EMP), any(), any())).thenReturn(List.of(
                new DailyWorkSummaryMapper.TypeUse(MON, "DAY", null, "SCHEDULE", "Y")));
        DailyWorkSummaryRow mon = service.recalculate(ENTER, EMP, MON, MON, "hr1").get(0);
        assertThat(mon.workedMinutes()).isEqualTo(480);
        assertThat(mon.issues()).isEqualTo(WorkHoursService.ISSUE_WORK_TYPE_SCHEDULE);
    }

    @Test
    void 시간_단위_간주는_소정근로_분까지만_인정한다() {
        // 근로기준법 제58조 제1항: 08:00~20:00 출장(간주) 신청이어도 소정근로 480분까지만(#397 리뷰).
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        workTypesAre(Map.of(MON, List.of(workType("출장", com.glassehr.code.WorkRecognition.SCHEDULE,
                com.glassehr.code.WorkRecognition.Unit.HOUR, null, 8 * 60, 20 * 60, true))));
        DailyWorkSummaryRow mon = service.recalculate(ENTER, EMP, MON, MON, "hr1").get(0);
        assertThat(mon.workedMinutes()).isEqualTo(480);
        assertThat(mon.overtimeMinutes() + mon.extraMinutes()).isZero();
    }

    @Test
    void 간주_상한은_휴게를_건너뛰고_앞에서부터_센다() {
        LocalDate d = MON;
        WorkHoursCalculator.Interval cov = new WorkHoursCalculator.Interval(d.atTime(8, 0), d.atTime(20, 0));
        List<WorkHoursCalculator.Interval> breaks = List.of(
                new WorkHoursCalculator.Interval(d.atTime(12, 0), d.atTime(13, 0)));
        // 08:00~12:00 240분 + 휴게 + 13:00~17:00 240분
        assertThat(WorkHoursService.capWork(cov, breaks, 480).end()).isEqualTo(d.atTime(17, 0));
        // 상한보다 짧으면 그대로
        assertThat(WorkHoursService.capWork(cov, breaks, 900)).isEqualTo(cov);
        assertThat(WorkHoursService.capWork(cov, breaks, 0)).isNull();
    }

    @Test
    void 기록대로_인정하는_종일_구분은_지각_조퇴_표시를_남기고_기록_면제면_뺀다() {
        LocalDate d = MON;
        WorkHoursCalculator.Interval schedule = new WorkHoursCalculator.Interval(d.atTime(9, 0), d.atTime(18, 0));
        WorkHoursService.Shift shift = new WorkHoursService.Shift(d.atTime(10, 0), d.atTime(17, 0));
        Set<String> issues = new java.util.HashSet<>(Set.of(WorkHoursService.ISSUE_LATE,
                WorkHoursService.ISSUE_EARLY_LEAVE));
        WorkHoursService.applyWorkTypes(new ArrayList<>(List.of(new WorkHoursCalculator.Interval(d.atTime(10, 0),
                d.atTime(17, 0)))), List.of(new WorkHoursService.TypeCover(schedule, schedule,
                        com.glassehr.code.WorkRecognition.RECORD, false)), shift, schedule, issues, null);
        assertThat(issues).contains(WorkHoursService.ISSUE_LATE, WorkHoursService.ISSUE_EARLY_LEAVE);

        WorkHoursService.applyWorkTypes(new ArrayList<>(), List.of(new WorkHoursService.TypeCover(schedule, schedule,
                com.glassehr.code.WorkRecognition.RECORD, true)), shift, schedule, issues, null);
        assertThat(issues).doesNotContain(WorkHoursService.ISSUE_LATE, WorkHoursService.ISSUE_EARLY_LEAVE);
    }

    @Test
    void 반일_기록_면제는_남은_근무_구간으로_지각_조퇴를_다시_판정한다() {
        // 09:00~18:00 일정, 앞 반일 출장 09:00~14:00(기록 면제), 실제 15:00~17:00 → 14:00 기준 지각, 18:00 기준 조퇴(#397 리뷰)
        LocalDate d = MON;
        WorkHoursCalculator.Interval schedule = new WorkHoursCalculator.Interval(d.atTime(9, 0), d.atTime(18, 0));
        WorkHoursCalculator.Interval am = new WorkHoursCalculator.Interval(d.atTime(9, 0), d.atTime(14, 0));
        WorkHoursService.Shift shift = new WorkHoursService.Shift(d.atTime(15, 0), d.atTime(17, 0));
        AttendanceRecordPolicyService.VersionView rules = recordPolicy(
                AttendanceRecordPolicyService.RecordMode.PUNCH, AttendanceRecordPolicyService.MissingPunch.ABSENT,
                true, 0, true, 0);
        Set<String> issues = new java.util.HashSet<>(Set.of(WorkHoursService.ISSUE_LATE,
                WorkHoursService.ISSUE_EARLY_LEAVE));
        WorkHoursService.applyWorkTypes(new ArrayList<>(List.of(new WorkHoursCalculator.Interval(d.atTime(15, 0),
                d.atTime(17, 0)))), List.of(new WorkHoursService.TypeCover(am, am,
                        com.glassehr.code.WorkRecognition.SCHEDULE, true)), shift, schedule, issues, rules);
        assertThat(issues).contains(WorkHoursService.ISSUE_LATE, WorkHoursService.ISSUE_EARLY_LEAVE);

        // 14:00 출근·18:00 퇴근이면 둘 다 없다
        Set<String> onTime = new java.util.HashSet<>(Set.of(WorkHoursService.ISSUE_LATE));
        WorkHoursService.applyWorkTypes(new ArrayList<>(), List.of(new WorkHoursService.TypeCover(am, am,
                com.glassehr.code.WorkRecognition.SCHEDULE, true)),
                new WorkHoursService.Shift(d.atTime(14, 0), d.atTime(18, 0)), schedule, onTime, rules);
        assertThat(onTime).doesNotContain(WorkHoursService.ISSUE_LATE, WorkHoursService.ISSUE_EARLY_LEAVE);

        // 뒤 반일 기록 면제면 퇴근 누락 표시는 빼고, 앞 반일 기록 면제면 남긴다
        WorkHoursCalculator.Interval pm = new WorkHoursCalculator.Interval(d.atTime(14, 0), d.atTime(18, 0));
        WorkHoursService.Shift inOnly = new WorkHoursService.Shift(d.atTime(9, 0), null);
        Set<String> pmIssues = new java.util.HashSet<>(Set.of(WorkHoursService.ISSUE_MISSING_OUT));
        WorkHoursService.applyWorkTypes(new ArrayList<>(), List.of(new WorkHoursService.TypeCover(pm, pm,
                com.glassehr.code.WorkRecognition.SCHEDULE, true)), inOnly, schedule, pmIssues, rules);
        assertThat(pmIssues).doesNotContain(WorkHoursService.ISSUE_MISSING_OUT);
        Set<String> amIssues = new java.util.HashSet<>(Set.of(WorkHoursService.ISSUE_MISSING_OUT));
        WorkHoursService.applyWorkTypes(new ArrayList<>(), List.of(new WorkHoursService.TypeCover(am, am,
                com.glassehr.code.WorkRecognition.SCHEDULE, true)), inOnly, schedule, amIssues, rules);
        assertThat(amIssues).contains(WorkHoursService.ISSUE_MISSING_OUT);
    }

    @Test
    void 간주_종일_출장과_승인된_외출이_겹치면_외출_차감을_유지한다() {
        // 09:00~18:00(휴게 60분) + 15:00~16:00 외출 + 종일 출장(간주) → 480 − 60 = 420분(#397 리뷰)
        recordPolicyIs(d -> SCHEDULE);
        AttendanceExceptionRequest outing = new AttendanceExceptionRequest(ENTER, EMP, MON, "OUTING",
                AttendanceExceptionRequest.Kind.OUTING, null, 15 * 60, 16 * 60, "사유", null, MON.atStartOfDay());
        outing.decide(AttendanceExceptionRequest.Status.APPROVED, MON.atStartOfDay());
        when(exceptions.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(any(), anyLong(), any(), any(), any()))
                .thenReturn(List.of(outing));
        workTypesAre(Map.of(MON, List.of(workType("출장", com.glassehr.code.WorkRecognition.SCHEDULE,
                com.glassehr.code.WorkRecognition.Unit.DAY, null, null, null, true))));
        DailyWorkSummaryRow mon = service.recalculate(ENTER, EMP, MON, MON, "hr1").get(0);
        assertThat(mon.workedMinutes()).isEqualTo(420);
        assertThat(mon.issues()).contains(WorkHoursService.ISSUE_OUTING);
    }

    @Test
    void 근태_구분_승인을_취소하면_집계가_원래대로_돌아온다() {
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        workTypesAre(Map.of(MON, List.of(workType("출장", com.glassehr.code.WorkRecognition.SCHEDULE,
                com.glassehr.code.WorkRecognition.Unit.DAY, null, null, null, true))));
        assertThat(service.recalculate(ENTER, EMP, MON, MON, "hr1").get(0).workedMinutes()).isEqualTo(480);

        // 취소 승인 후에는 승인된 근태 구분이 없다
        workTypesAre(Map.of());
        DailyWorkSummaryRow mon = service.recalculate(ENTER, EMP, MON, MON, "hr1").get(0);
        assertThat(mon.workedMinutes()).isZero();
        assertThat(mon.issues()).isNull();
    }

    @Test
    void 타각_정책인_날은_승인된_예외_신청을_반영하지_않는다() {
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(9, 0)), punch(AttendancePunch.Type.OUT, wed.atTime(18, 0)));
        when(exceptions.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(any(), anyLong(), any(), any(), any()))
                .thenReturn(List.of(approvedException(wed, AttendanceExceptionRequest.Kind.ABSENT, null)));
        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, wed, wed, "hr1").get(2);
        assertThat(w.workedMinutes()).isEqualTo(480);
        assertThat(w.issues()).isNull();
    }

    @Test
    void 타각_정책_미타각_출근_간주면_근무일정대로_채우고_표시한다() {
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.DEEM_PRESENT));
        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, MON, MON, "hr1").get(2);
        assertThat(w.workedMinutes()).isEqualTo(480);
        assertThat(w.issues()).isEqualTo(WorkHoursService.ISSUE_MISSING_PUNCH_DEEMED);
        assertThat(w.recordMode()).isEqualTo("PUNCH");
    }

    @Test
    void 타각_정책_미타각_출근_간주는_퇴직일_이후의_근로를_집계하지_않는다() {
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.DEEM_PRESENT));
        Employee employee = employees.findByEnterCdAndEmpId(ENTER, EMP).orElseThrow();
        when(employee.getRetireDate()).thenReturn(MON.plusDays(2));

        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");

        assertThat(rows.subList(0, 3)).extracting(DailyWorkSummaryRow::workedMinutes)
                .containsExactly(480, 480, 480);
        assertThat(rows.subList(3, 7)).extracting(DailyWorkSummaryRow::workedMinutes)
                .containsExactly(0, 0, 0, 0);
        assertThat(rows.subList(3, 7)).extracting(DailyWorkSummaryRow::issues)
                .containsOnlyNulls();
    }

    @Test
    void 타각_정책_미타각_확인_필요면_0분과_확인_표시() {
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.NEEDS_REVIEW));
        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");
        assertThat(rows.get(2).workedMinutes()).isZero();
        assertThat(rows.get(2).issues()).isEqualTo(WorkHoursService.ISSUE_MISSING_PUNCH_REVIEW);
        // 휴무일·주휴일에는 미타각 처리를 하지 않는다
        assertThat(rows.get(5).issues()).isNull();
        assertThat(rows.get(6).issues()).isNull();
    }

    @Test
    void 타각_정책_미타각_결근이면_0분이고_표시가_없다() {
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, MON, MON, "hr1").get(2);
        assertThat(w.workedMinutes()).isZero();
        assertThat(w.issues()).isNull();
    }

    @Test
    void 타각_정책_지각_조퇴_자동_판정은_허용_분을_넘으면_표시하고_실근로는_그대로() {
        recordPolicyIs(d -> recordPolicy(AttendanceRecordPolicyService.RecordMode.PUNCH,
                AttendanceRecordPolicyService.MissingPunch.ABSENT, true, 10, true, 5));
        LocalDate wed = MON.plusDays(2);
        LocalDate thu = MON.plusDays(3);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(9, 11)), punch(AttendancePunch.Type.OUT, wed.atTime(17, 54)),
                punch(AttendancePunch.Type.IN, thu.atTime(9, 10)), punch(AttendancePunch.Type.OUT, thu.atTime(17, 55)));
        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, wed, wed, "hr1");
        assertThat(rows.get(2).issues()).isEqualTo("LATE,EARLY_LEAVE");
        assertThat(rows.get(2).workedMinutes()).isEqualTo(463);
        assertThat(rows.get(3).issues()).isNull();
    }

    @Test
    void 같은_달_안에서_정책이_바뀌면_날짜별로_그날_방식으로_계산한다() {
        LocalDate wed = MON.plusDays(2);
        recordPolicyIs(d -> d.isBefore(wed) ? SCHEDULE
                : punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER, EMP, MON, MON, "hr1");
        assertThat(rows.get(1).workedMinutes()).isEqualTo(480);
        assertThat(rows.get(1).recordMode()).isEqualTo("SCHEDULE");
        assertThat(rows.get(2).workedMinutes()).isZero();
        assertThat(rows.get(2).recordMode()).isEqualTo("PUNCH");
    }

    @Test
    void 기존_법인_타각_결근_정책은_정책_도입_전과_같은_결과() {
        // V089 가 기존 법인에 만든 기본 정책(PUNCH·미타각 결근·지각 조퇴 판정 끔)은 #285 이전 결과를 바꾸지 않는다.
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, MON.atTime(8, 0)), punch(AttendancePunch.Type.OUT, MON.atTime(23, 0)),
                punch(AttendancePunch.Type.IN, wed.atTime(9, 30)));
        List<DailyWorkSummaryRow> before = service.recalculate(ENTER, EMP, MON, MON, "hr1");
        recordPolicyIs(d -> punchPolicy(AttendanceRecordPolicyService.MissingPunch.ABSENT));
        List<DailyWorkSummaryRow> after = service.recalculate(ENTER, EMP, MON, MON, "hr1");
        assertThat(after).hasSameSizeAs(before);
        for (int i = 0; i < before.size(); i++) {
            assertThat(after.get(i)).usingRecursiveComparison().ignoringFields("recordMode").isEqualTo(before.get(i));
            assertThat(after.get(i).recordMode()).isEqualTo("PUNCH");
            assertThat(before.get(i).recordMode()).isNull();
        }
    }

    @Test
    void 근태_월이_마감되면_그_월_재계산을_거부하고_집계를_지우지_않는다() {
        // docs/common-parts-design.md 5.2: 근태 CLOSED 면 그 월 일별 집계 수정 409.
        doThrow(new WorkPeriodException(HttpStatus.CONFLICT, "마감"))
                .when(periodGuard).requireOpen(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2099, 3));
        assertThatThrownBy(() -> service.recalculate(ENTER, EMP, MON, MON, "hr1"))
                .isInstanceOf(WorkPeriodException.class);
        verify(mapper, never()).deleteRange(any(), anyLong(), any(), any());
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 주로_넓힌_날_중_마감된_앞_월의_집계는_그대로_둔다() {
        // 2099-04-01(수) 재계산 → 주는 03-30~04-05. 3월이 마감이면 4월 행만 지우고 다시 넣는다.
        when(periodGuard.isLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2099, 3))).thenReturn(true);
        LocalDate apr1 = LocalDate.of(2099, 4, 1);
        service.recalculate(ENTER, EMP, apr1, apr1, "hr1");
        verify(mapper).deleteRange(ENTER, EMP, apr1, LocalDate.of(2099, 4, 5));
        verify(mapper, times(1)).deleteRange(any(), anyLong(), any(), any());
        ArgumentCaptor<DailyWorkSummaryRow> rows = ArgumentCaptor.forClass(DailyWorkSummaryRow.class);
        verify(mapper, times(5)).insert(eq(ENTER), rows.capture());
        assertThat(rows.getAllValues()).allMatch(r -> r.workDate().getMonthValue() == 4);
    }

    /** 근무유형 PATTERN 에 정책을 재정의한다(#159). */
    private void policyIs(WorkPolicyRules.Policy p) {
        when(policies.resolved(ENTER)).thenReturn(
                new WorkPolicyService.Resolved(WorkPolicyRules.SYSTEM_DEFAULT, Map.of(PATTERN, p)));
    }

    private static WorkPolicyRules.Policy policy(int unit, WorkPolicyRules.Rounding rounding,
            WorkPolicyRules.MissingOut missingOut) {
        WorkPolicyRules.Policy d = WorkPolicyRules.SYSTEM_DEFAULT;
        return new WorkPolicyRules.Policy(d.overtime(), d.night(), d.holiday(), true, unit, 0, rounding, 0, 0, true,
                missingOut, true);
    }

    @Test
    void 정책_단위_15분_올림이면_7분_연장을_15분으로_인정한다() {
        policyIs(policy(15, WorkPolicyRules.Rounding.UP, WorkPolicyRules.MissingOut.IN_ONLY));
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(9, 0)), punch(AttendancePunch.Type.OUT, wed.atTime(18, 7)));

        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, wed, wed, "hr1").get(2);
        assertThat(w.overtimeMinutes()).isEqualTo(15);
        assertThat(w.workedMinutes()).isEqualTo(487);
        assertThat(w.recognizedMinutes()).isEqualTo(495);
        assertThat(w.workEnd()).isEqualTo(wed.atTime(18, 7));
    }

    @Test
    void 퇴근_누락_정시_퇴근_처리면_종업_시각까지_인정한다() {
        policyIs(policy(1, WorkPolicyRules.Rounding.UP, WorkPolicyRules.MissingOut.SCHEDULED_END));
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(9, 0)));

        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, wed, wed, "hr1").get(2);
        assertThat(w.workedMinutes()).isEqualTo(480);
        assertThat(w.workEnd()).isNull();
        assertThat(w.issues()).isEqualTo("MISSING_OUT,OUT_SET_TO_SCHEDULE");
    }

    @Test
    void 퇴근_누락_출근만_남김이면_실근로_0분() {
        policyIs(policy(1, WorkPolicyRules.Rounding.UP, WorkPolicyRules.MissingOut.IN_ONLY));
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(9, 0)));

        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, wed, wed, "hr1").get(2);
        assertThat(w.workedMinutes()).isZero();
        assertThat(w.issues()).isEqualTo("MISSING_OUT");
    }

    @Test
    void 퇴근_누락_다음_날_확인_요청이면_0분과_확인_요청_표시() {
        policyIs(policy(1, WorkPolicyRules.Rounding.UP, WorkPolicyRules.MissingOut.CONFIRM_NEXT_DAY));
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(9, 0)));

        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, wed, wed, "hr1").get(2);
        assertThat(w.workedMinutes()).isZero();
        assertThat(w.issues()).isEqualTo("MISSING_OUT,OUT_CONFIRM_REQUESTED");
    }

    @Test
    void 실시간_기록을_끄면_계획_기준으로_인정하고_연장_허용_안_함은_표시만_한다() {
        WorkPolicyRules.Policy d = WorkPolicyRules.SYSTEM_DEFAULT;
        policyIs(new WorkPolicyRules.Policy(WorkPolicyRules.Allowance.DENY, d.night(), d.holiday(), true, 1, 0,
                WorkPolicyRules.Rounding.UP, 0, 0, true, WorkPolicyRules.MissingOut.IN_ONLY, false));
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(8, 0)), punch(AttendancePunch.Type.OUT, wed.atTime(20, 0)));
        DailyWorkSummaryRow w = service.recalculate(ENTER, EMP, wed, wed, "hr1").get(2);
        assertThat(w.workedMinutes()).isEqualTo(480);
        assertThat(w.overtimeMinutes()).isZero();

        policyIs(new WorkPolicyRules.Policy(WorkPolicyRules.Allowance.DENY, d.night(), d.holiday(), true, 1, 0,
                WorkPolicyRules.Rounding.UP, 0, 0, true, WorkPolicyRules.MissingOut.IN_ONLY, true));
        w = service.recalculate(ENTER, EMP, wed, wed, "hr1").get(2);
        assertThat(w.overtimeMinutes()).isEqualTo(180);
        assertThat(w.issues()).contains("OVERTIME_POLICY_DENIED");
    }

    private static final WorkHoursLegalRules.Applied APPLIED = new WorkHoursLegalRules.Applied(
            new WorkHoursCalculator.Rules(480, 2400, 480, 22 * 60, 6 * 60),
            new WorkHoursLegalRules.Rates(BigDecimal.valueOf(11), BigDecimal.valueOf(22), BigDecimal.valueOf(33),
                    BigDecimal.valueOf(44)));

    /** 09:00~18:00, 휴게 12:00 60분, 월~금 근무·토 휴무·일 주휴일. */
    private static WorkPattern dayPattern() {
        WorkPatternRules.Spec spec = new WorkPatternRules.Spec(9 * 60, 18 * 60, 12 * 60, 60, "WWWWWOH");
        WorkPattern p = new WorkPattern(ENTER, "DAY", "주간", spec, new WorkPatternRules.Result(480, 2400, List.of()),
                WorkerType.FULL_TIME, true, null, LocalDateTime.of(2099, 1, 1, 0, 0));
        // 저장된 근무유형처럼 ID 를 둔다(정책 재정의는 근무유형 ID 로 찾는다).
        org.springframework.test.util.ReflectionTestUtils.setField(p, "patternId", PATTERN);
        return p;
    }

    /** 근무일은 기록 시각의 날짜(V021 ck_punch_work_date_same). */
    private static PunchRecord punch(AttendancePunch.Type type, LocalDateTime at) {
        return new PunchRecord(type.name(), at, at.toLocalDate());
    }

    private void punchesAre(PunchRecord... list) {
        when(mapper.findPunches(eq(ENTER), eq(EMP), any(), any())).thenReturn(List.of(list));
    }

    @BeforeEach
    void setUp() {
        mapper = mock(DailyWorkSummaryMapper.class);
        assignments = mock(EmpWorkPatternRepository.class);
        patterns = mock(WorkPatternRepository.class);
        holidays = mock(HolidayService.class);
        leaves = mock(ApprovedLeaveProvider.class);
        overtimes = mock(ApprovedOvertimeProvider.class);
        legalRules = mock(WorkHoursLegalRules.class);
        employees = mock(EmployeeRepository.class);
        Clock clock = Clock.fixed(Instant.parse("2099-03-10T01:00:00Z"), WorkHoursService.SEOUL);
        policies = mock(WorkPolicyService.class);
        when(policies.resolved(ENTER)).thenReturn(WorkPolicyService.Resolved.NONE);
        periodGuard = mock(WorkPeriodGuard.class);
        recordPolicies = mock(AttendanceRecordPolicyService.class);
        exceptions = mock(AttendanceExceptionRequestRepository.class);
        service = new WorkHoursService(mapper, assignments, patterns, holidays, leaves, overtimes, legalRules,
                employees, policies, periodGuard, recordPolicies, exceptions,
                new WorkSummaryOverrideService(mock(WorkSummaryOverrideStore.class), mapper, employees, periodGuard),
                workTypes, new WeekStartService(com.glassehr.tenant.EnterSettingTestSupport.defaults(Map.of()),
                        assignments, patterns), clock);
        Employee employee = mock(Employee.class);
        when(employee.getHireDate()).thenReturn(LocalDate.of(2099, 1, 1));
        when(employees.findByEnterCdAndEmpId(ENTER, EMP)).thenReturn(Optional.of(employee));
        when(assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(ENTER, EMP)).thenReturn(List.of(
                new EmpWorkPattern(ENTER, EMP, PATTERN, LocalDate.of(2099, 1, 1), null, "hr1", LocalDateTime.now())));
        when(patterns.findByEnterCdAndPatternId(ENTER, PATTERN)).thenReturn(Optional.of(dayPattern()));
        when(holidays.holidayDates(eq(ENTER), any(), any())).thenReturn(Set.of());
        when(leaves.approvedLeaves(any(), anyLong(), any(), any())).thenReturn(Map.of());
        when(legalRules.asOf(any())).thenReturn(APPLIED);
    }

    @Test
    void 기간을_월요일부터_일요일까지_넓혀_지우고_다시_넣는다() {
        LocalDate wed = MON.plusDays(2);
        when(mapper.findPunches(ENTER, EMP, MON, MON.plusDays(8)))
                .thenReturn(List.of(punch(AttendancePunch.Type.IN, wed.atTime(9, 0)),
                        punch(AttendancePunch.Type.OUT, wed.atTime(20, 0))));

        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER,EMP, wed, wed, "hr1");

        verify(mapper).deleteRange(ENTER, EMP, MON, MON.plusDays(6));
        verify(mapper, times(7)).insert(eq(ENTER), any());
        assertThat(rows).hasSize(7);
        DailyWorkSummaryRow w = rows.get(2);
        assertThat(w.workDate()).isEqualTo(wed);
        assertThat(w.dayKind()).isEqualTo("WORKDAY");
        assertThat(w.contractMinutes()).isEqualTo(480);
        assertThat(w.breakMinutes()).isEqualTo(60);
        assertThat(w.workedMinutes()).isEqualTo(600);
        assertThat(w.overtimeMinutes()).isEqualTo(120);
        assertThat(w.overtimeRate()).isEqualByComparingTo("11");
        assertThat(w.holidayExcessRate()).isEqualByComparingTo("44");
        assertThat(w.calculatedBy()).isEqualTo("hr1");
        assertThat(w.calculatedAt()).isEqualTo(LocalDateTime.of(2099, 3, 10, 10, 0));
        assertThat(rows.get(5).dayKind()).isEqualTo("OFFDAY");
        assertThat(rows.get(6).dayKind()).isEqualTo("HOLIDAY");
        assertThat(rows.get(0).workedMinutes()).isZero();
    }

    @Test
    void 시작_요일_전환으로_생긴_7일_미만_주는_기준_미확인이라_집계를_저장하지_않는다() {
        // #355 리뷰: 짧은 주 1주 기준시간 적용 기준이 미확인(work-hours-week-start-transition-pending.csv)이라 409로 막는다.
        WeekStartService weekStarts = mock(WeekStartService.class);
        LocalDate wed = MON.plusDays(2);
        when(weekStarts.weeksCovering(ENTER, EMP, wed, wed))
                .thenReturn(List.of(new WeekBoundary.WeekRange(MON, MON.plusDays(2))));
        org.springframework.test.util.ReflectionTestUtils.setField(service, "weekStarts", weekStarts);

        assertThatThrownBy(() -> service.recalculate(ENTER, EMP, wed, wed, "hr1"))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.getMessage()).contains("7일 미만 주"));
        verify(mapper, never()).deleteRange(any(), anyLong(), any(), any());
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 연장근로_실적에_승인된_사전_신청이_없으면_확인_표시를_남긴다() {
        LocalDate wed = MON.plusDays(2);
        punchesAre(punch(AttendancePunch.Type.IN, wed.atTime(9, 0)), punch(AttendancePunch.Type.OUT, wed.atTime(20, 0)));

        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER,EMP, wed, wed, "hr1");
        assertThat(rows.get(2).overtimeMinutes()).isPositive();
        assertThat(rows.get(2).issues()).isEqualTo("OVERTIME_NOT_APPROVED");
        assertThat(rows.get(1).issues()).isNull();

        when(overtimes.approvedDates(ENTER, EMP, MON, MON.plusDays(6))).thenReturn(Set.of(wed));
        assertThat(service.recalculate(ENTER,EMP, wed, wed, "hr1").get(2).issues()).isNull();
    }

    @Test
    void 휴일_달력에_있는_소정근로일은_휴일이고_소정근로시간은_0() {
        when(holidays.holidayDates(eq(ENTER), any(), any())).thenReturn(Set.of(MON));
        punchesAre(punch(AttendancePunch.Type.IN, MON.atTime(9, 0)), punch(AttendancePunch.Type.OUT, MON.atTime(18, 0)));
        DailyWorkSummaryRow r = service.recalculate(ENTER,EMP, MON, MON, "hr1").get(0);
        assertThat(r.dayKind()).isEqualTo("HOLIDAY");
        assertThat(r.contractMinutes()).isZero();
        assertThat(r.holidayMinutes()).isEqualTo(480);
    }

    @Test
    void 승인된_반차를_입력으로_넣는다() {
        when(leaves.approvedLeaves(any(), anyLong(), any(), any())).thenReturn(
                Map.of(MON, new WorkHoursCalculator.Leave(WorkHoursCalculator.LeaveKind.HALF_DAY_AM, 240, true)));
        DailyWorkSummaryRow r = service.recalculate(ENTER,EMP, MON, MON, "hr1").get(0);
        assertThat(r.leaveKind()).isEqualTo("HALF_DAY_AM");
        assertThat(r.leaveMinutes()).isEqualTo(240);
    }

    @Test
    void 퇴근이_없거나_근무유형이_없으면_사유를_남긴다() {
        when(assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(ENTER, EMP)).thenReturn(List.of(
                new EmpWorkPattern(ENTER, EMP, PATTERN, MON.plusDays(1), null, "hr1", LocalDateTime.now())));
        punchesAre(punch(AttendancePunch.Type.IN, MON.atTime(9, 0)));
        List<DailyWorkSummaryRow> rows = service.recalculate(ENTER,EMP, MON, MON, "hr1");
        assertThat(rows.get(0).issues()).isEqualTo("NO_WORK_PATTERN,MISSING_OUT");
        assertThat(rows.get(0).workStart()).isEqualTo(MON.atTime(9, 0));
        assertThat(rows.get(0).workEnd()).isNull();
        assertThat(rows.get(0).patternId()).isNull();
        assertThat(rows.get(1).issues()).isNull();
    }

    @Test
    void 기준값이_없으면_지우지_않는다() {
        when(legalRules.asOf(any())).thenThrow(mock(LegalRateException.class));
        assertThatThrownBy(() -> service.recalculate(ENTER,EMP, MON, MON, "hr1")).isInstanceOf(LegalRateException.class);
        verify(mapper, never()).deleteRange(any(), anyLong(), any(), any());
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 없는_사원이나_잘못된_기간은_거부() {
        assertThatThrownBy(() -> service.recalculate(ENTER,99L, MON, MON, "hr1"))
                .isInstanceOf(AttendanceException.class).hasMessageContaining("사원이 없어요");
        assertThatThrownBy(() -> service.recalculate(ENTER,EMP, MON, MON.minusDays(1), "hr1"))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.find(ENTER, EMP, MON, MON.plusDays(WorkHoursService.MAX_RANGE_DAYS)))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 다른_법인_사원의_집계_조회는_404이고_집계_행을_읽지_않는다() {
        // C002 세션에는 EMP 사원이 없다(#126). 존재 여부를 드러내지 않는다.
        assertThatThrownBy(() -> service.find("C002", EMP, MON, MON))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.NOT_FOUND));
        verify(mapper, never()).findRange(any(), anyLong(), any(), any());
        service.find(ENTER, EMP, MON, MON);
        verify(mapper).findRange(ENTER, EMP, MON, MON);
    }

    @Test
    void 재계산을_두_번_해도_같은_결과() {
        punchesAre(punch(AttendancePunch.Type.IN, MON.atTime(8, 0)), punch(AttendancePunch.Type.OUT, MON.atTime(23, 0)));
        List<DailyWorkSummaryRow> a = service.recalculate(ENTER,EMP, MON, MON, "hr1");
        List<DailyWorkSummaryRow> b = service.recalculate(ENTER,EMP, MON.plusDays(3), MON.plusDays(3), "hr1");
        assertThat(b).isEqualTo(a);
        ArgumentCaptor<DailyWorkSummaryRow> rows = ArgumentCaptor.forClass(DailyWorkSummaryRow.class);
        verify(mapper, times(14)).insert(eq(ENTER), rows.capture());
        verify(mapper, times(2)).deleteRange(ENTER, EMP, MON, MON.plusDays(6));
    }

    // --- 근무 짝짓기 ---

    @Test
    void 자정을_넘는_퇴근은_전날_근무의_끝() {
        List<PunchRecord> list = List.of(punch(AttendancePunch.Type.IN, MON.atTime(22, 0)),
                punch(AttendancePunch.Type.OUT, MON.plusDays(1).atTime(7, 0)));
        assertThat(WorkHoursService.pairShift(list, MON)).isEqualTo(new Shift(MON.atTime(22, 0),
                MON.plusDays(1).atTime(7, 0)));
        assertThat(WorkHoursService.pairShift(list, MON.plusDays(1))).isEqualTo(new Shift(null, null));
    }

    @Test
    void 첫_출근과_마지막_퇴근을_쓰고_다음_근무일_출근_뒤의_퇴근은_쓰지_않는다() {
        List<PunchRecord> list = List.of(
                punch(AttendancePunch.Type.IN, MON.atTime(9, 0)),
                punch(AttendancePunch.Type.IN, MON.atTime(9, 5)),
                punch(AttendancePunch.Type.OUT, MON.atTime(18, 0)),
                punch(AttendancePunch.Type.OUT, MON.atTime(18, 10)),
                punch(AttendancePunch.Type.IN, MON.plusDays(1).atTime(9, 0)),
                punch(AttendancePunch.Type.OUT, MON.plusDays(1).atTime(18, 0)));
        assertThat(WorkHoursService.pairShift(list, MON)).isEqualTo(new Shift(MON.atTime(9, 0), MON.atTime(18, 10)));
        assertThat(WorkHoursService.pairShift(list, MON.plusDays(1)).end()).isEqualTo(MON.plusDays(1).atTime(18, 0));
    }

    @Test
    void 승인_정정이_있는_근무일은_원시_기록_대신_정정_시각을_쓴다() {
        // #32: 월요일 퇴근 누락 → 정정 09:00~18:00. 화요일 원시 기록은 그대로.
        List<PunchRecord> list = List.of(punch(AttendancePunch.Type.IN, MON.atTime(9, 3)),
                punch(AttendancePunch.Type.IN, MON.plusDays(1).atTime(9, 0)),
                punch(AttendancePunch.Type.OUT, MON.plusDays(1).atTime(18, 0)));
        Map<LocalDate, DailyWorkSummaryMapper.CorrectedShift> corrected = Map.of(MON,
                new DailyWorkSummaryMapper.CorrectedShift(MON, MON.atTime(9, 0), MON.atTime(18, 0)));
        assertThat(WorkHoursService.pairShift(list, corrected, MON))
                .isEqualTo(new Shift(MON.atTime(9, 0), MON.atTime(18, 0)));
        assertThat(WorkHoursService.pairShift(list, corrected, MON.plusDays(1)))
                .isEqualTo(new Shift(MON.plusDays(1).atTime(9, 0), MON.plusDays(1).atTime(18, 0)));
    }

    @Test
    void 다음_근무일_정정_출근이_앞_근무일_퇴근의_경계가_된다() {
        // 월 22:00 출근(원시), 화 출근을 06:00 으로 정정 → 월 근무의 퇴근은 화 06:00 전 것만.
        List<PunchRecord> list = List.of(punch(AttendancePunch.Type.IN, MON.atTime(22, 0)),
                punch(AttendancePunch.Type.OUT, MON.plusDays(1).atTime(5, 0)),
                punch(AttendancePunch.Type.OUT, MON.plusDays(1).atTime(7, 0)),
                punch(AttendancePunch.Type.IN, MON.plusDays(1).atTime(9, 0)));
        Map<LocalDate, DailyWorkSummaryMapper.CorrectedShift> corrected = Map.of(MON.plusDays(1),
                new DailyWorkSummaryMapper.CorrectedShift(MON.plusDays(1), MON.plusDays(1).atTime(6, 0),
                        MON.plusDays(1).atTime(15, 0)));
        assertThat(WorkHoursService.pairShift(list, corrected, MON).end()).isEqualTo(MON.plusDays(1).atTime(5, 0));
    }

    @Test
    void 정정_퇴근도_다음_근무일_출근을_넘지_않는다() {
        List<PunchRecord> list = List.of(punch(AttendancePunch.Type.IN, MON.plusDays(1).atTime(9, 0)),
                punch(AttendancePunch.Type.OUT, MON.plusDays(1).atTime(18, 0)));
        Map<LocalDate, DailyWorkSummaryMapper.CorrectedShift> corrected = Map.of(MON,
                new DailyWorkSummaryMapper.CorrectedShift(MON, MON.atTime(22, 0), MON.plusDays(1).atTime(10, 0)));

        assertThat(WorkHoursService.pairShift(list, corrected, MON))
                .isEqualTo(new Shift(MON.atTime(22, 0), MON.plusDays(1).atTime(9, 0)));
    }

    @Test
    void 출근_뒤_24시간을_넘은_퇴근은_짝짓지_않는다() {
        List<PunchRecord> list = List.of(punch(AttendancePunch.Type.IN, MON.atTime(9, 0)),
                punch(AttendancePunch.Type.OUT, MON.plusDays(1).atTime(9, 1)));
        assertThat(WorkHoursService.pairShift(list, MON).end()).isNull();
    }

    @Test
    void 야간조_휴게는_시업보다_이르면_다음_날() {
        WorkPatternRules.Spec night = new WorkPatternRules.Spec(22 * 60, 7 * 60, 2 * 60, 60, "WWWWWOH");
        assertThat(WorkHoursService.scheduledBreaks(night, MON)).containsExactly(
                new WorkHoursCalculator.Interval(MON.plusDays(1).atTime(2, 0), MON.plusDays(1).atTime(3, 0)));
        WorkPatternRules.Spec none = new WorkPatternRules.Spec(9 * 60, 13 * 60, null, 0, "WWWWWOH");
        assertThat(WorkHoursService.scheduledBreaks(none, MON)).isEmpty();
    }

    @Test
    void 요일_구분과_휴일_달력으로_날의_성격을_정한다() {
        Optional<WorkPattern> p = Optional.of(dayPattern());
        assertThat(WorkHoursService.dayKind(p, Set.of(), MON)).isEqualTo(DayKind.WORKDAY);
        assertThat(WorkHoursService.dayKind(p, Set.of(), MON.plusDays(5))).isEqualTo(DayKind.OFFDAY);
        assertThat(WorkHoursService.dayKind(p, Set.of(), MON.plusDays(6))).isEqualTo(DayKind.HOLIDAY);
        assertThat(WorkHoursService.dayKind(p, Set.of(MON.plusDays(5)), MON.plusDays(5))).isEqualTo(DayKind.HOLIDAY);
        assertThat(WorkHoursService.dayKind(Optional.empty(), Set.of(), MON)).isEqualTo(DayKind.WORKDAY);
    }
}
