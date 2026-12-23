package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AttendanceRecordPolicyService.Applied;
import com.glassehr.attendance.AttendanceRecordPolicyService.Coverage;
import com.glassehr.attendance.AttendanceRecordPolicyService.CoverageRequest;
import com.glassehr.attendance.AttendanceRecordPolicyService.PolicyCoverage;
import com.glassehr.attendance.AttendanceRecordPolicyService.MissingPunch;
import com.glassehr.attendance.AttendanceRecordPolicyService.PolicyRequest;
import com.glassehr.attendance.AttendanceRecordPolicyService.RecordMode;
import com.glassehr.attendance.AttendanceRecordPolicyService.EndCheck;
import com.glassehr.attendance.AttendanceRecordPolicyService.EndRequest;
import com.glassehr.attendance.AttendanceRecordPolicyService.Uncovered;
import com.glassehr.attendance.AttendanceRecordPolicyStore.PolicyEnd;
import com.glassehr.attendance.AttendanceRecordPolicyStore.VersionRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptHist;
import com.glassehr.org.OrgDeptHistRepository;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

/** 근태 실적 기준 정책(#284): 우선순위·대상 조건으로 직원별 적용 정책, 마감 달 이전 시작일 거부, 새 행으로 변경. */
class AttendanceRecordPolicyServiceTest {

    private static final String ENTER = "C001";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 11);
    private static final LocalDate OLD = LocalDate.of(2000, 1, 1);

    private final AttendanceRecordPolicyStore store = mock(AttendanceRecordPolicyStore.class);
    private final TargetEvaluator targets = mock(TargetEvaluator.class);
    private final WorkPeriodGuard periods = mock(WorkPeriodGuard.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final OrgDeptHistRepository depts = mock(OrgDeptHistRepository.class);
    private final AppointmentService appointments = mock(AppointmentService.class);
    private final AttendanceRecordPolicyService service = new AttendanceRecordPolicyService(store, targets, periods,
            employees, depts, appointments,
            Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(), ZoneId.of("Asia/Seoul")));
    private final AuthUser hr = new AuthUser("T001", ENTER, ENTER, "hr1", 1L, Set.of("HR"), Set.of(), Set.of(),
            "127.0.0.1");
    private final List<VersionRow> rows = new ArrayList<>();
    private final TargetRule ruleA = new TargetRule(1, List.of(), List.of(101L), List.of());
    private final TargetRule ruleB = new TargetRule(1, List.of(), List.of(102L), List.of());
    private final TargetRule allActiveEmployees = new TargetRule(1, List.of(), List.of(), List.of());

    @BeforeEach
    void setUp() {
        when(store.versions(ENTER)).thenReturn(rows);
        // 저장한 행은 다음 조회에 보인다(저장 후 화면 응답을 다시 읽으므로)
        doAnswer(inv -> rows.add(inv.getArgument(1))).when(store).insertVersion(eq(ENTER), any());
        when(employees.findByEnterCdAndEmpId(eq(ENTER), any())).thenReturn(Optional.of(mock(Employee.class)));
        when(periods.latestLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH)).thenReturn(Optional.empty());
        when(targets.fromJson("A")).thenReturn(ruleA);
        when(targets.fromJson("B")).thenReturn(ruleB);
        when(targets.matches(eq(ENTER), anyLong(), eq(allActiveEmployees), any(LocalDate.class))).thenReturn(true);
    }

    private static VersionRow row(long id, boolean def, LocalDate from, String name, Integer prio, String target,
            String mode, boolean active) {
        return new VersionRow(id, def, from, name, prio, target, mode, "PUNCH".equals(mode) ? "ABSENT" : null, false, 0,
                false, 0, false, active, null, "hr1", LocalDateTime.of(2026, 1, 1, 0, 0), null);
    }

    /** 정책 종료일(#310)을 붙인 같은 행. */
    private static VersionRow ended(VersionRow r, LocalDate to) {
        return new VersionRow(r.policyId(), r.defaultPolicy(), r.effectiveFrom(), r.name(), r.priority(), r.targetRule(),
                r.recordMode(), r.missingPunch(), r.lateAuto(), r.lateGraceMinutes(), r.earlyLeaveAuto(),
                r.earlyLeaveGraceMinutes(), r.mobileGps(), r.active(), r.changeReason(), r.createdBy(), r.createdAt(),
                new PolicyEnd(to, "폐지", "hr1", LocalDateTime.of(2026, 12, 1, 0, 0)));
    }

    private static PolicyRequest req(LocalDate from, RecordMode mode, MissingPunch missing) {
        return new PolicyRequest("현장직", 1, null, mode, missing, null, null, null, null, null, null, from, null);
    }

    @Test
    void 우선순위가_앞선_정책부터_대상_조건을_보고_안_걸리면_기본_정책() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));
        rows.add(row(2, false, OLD, "본사", 20, "A", "SCHEDULE", true));
        rows.add(row(3, false, OLD, "공장", 10, "B", "PUNCH", true));
        when(targets.matches(ENTER, 7L, ruleA, TODAY)).thenReturn(true);
        when(targets.matches(ENTER, 7L, ruleB, TODAY)).thenReturn(true);
        when(targets.matches(ENTER, 8L, ruleA, TODAY)).thenReturn(true);

        Applied both = service.resolve(ENTER, 7L, TODAY);
        assertThat(both.policyId()).isEqualTo(3); // 두 정책에 걸리면 우선순위 10 이 20 보다 먼저
        assertThat(both.version().recordMode()).isEqualTo(RecordMode.PUNCH);
        assertThat(both.defaultPolicy()).isFalse();
        assertThat(service.resolve(ENTER, 8L, TODAY).policyId()).isEqualTo(2);
        Applied none = service.resolve(ENTER, 9L, TODAY);
        assertThat(none.policyId()).isEqualTo(1);
        assertThat(none.defaultPolicy()).isTrue();
    }

    @Test
    void 기준일에_적용되는_행으로_보고_끈_정책은_건너뛴다() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "PUNCH", true));
        rows.add(row(1, true, LocalDate.of(2027, 1, 1), "기본 정책", null, null, "SCHEDULE", true));
        rows.add(row(2, false, OLD, "전체", 1, null, "PUNCH", true));
        rows.add(row(2, false, LocalDate.of(2026, 12, 1), "전체", 1, null, "PUNCH", false));
        rows.add(row(3, false, LocalDate.of(2027, 1, 1), "새 정책", 5, null, "PUNCH", true));

        Applied before = service.resolve(ENTER, 7L, LocalDate.of(2026, 11, 30));
        assertThat(before.policyId()).isEqualTo(2); // 대상 조건 없음 = 모든 재직 사원
        Applied off = service.resolve(ENTER, 7L, LocalDate.of(2026, 12, 31));
        assertThat(off.policyId()).isEqualTo(1);
        assertThat(off.version().recordMode()).isEqualTo(RecordMode.PUNCH);
        Applied next = service.resolve(ENTER, 7L, LocalDate.of(2027, 1, 1));
        assertThat(next.policyId()).isEqualTo(3); // 시작 전 정책은 시작일부터
    }

    @Test
    void 대상_조건이_없는_정책은_퇴직자를_명시한_후순위_정책을_가로채지_않는다() {
        LocalDate afterRetirement = LocalDate.of(2026, 11, 30);
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));
        rows.add(row(2, false, OLD, "모든 재직 사원", 1, null, "PUNCH", true));
        rows.add(row(3, false, OLD, "퇴직자 명시 포함", 2, "A", "SCHEDULE", true));
        when(targets.matches(ENTER, 7L, allActiveEmployees, afterRetirement)).thenReturn(false);
        when(targets.matches(ENTER, 7L, ruleA, afterRetirement)).thenReturn(true);

        Applied applied = service.resolve(ENTER, 7L, afterRetirement);

        assertThat(applied.policyId()).isEqualTo(3);
        verify(targets).matches(ENTER, 7L, allActiveEmployees, afterRetirement);
    }

    @Test
    void 다른_법인_사원은_404() {
        when(employees.findByEnterCdAndEmpId(ENTER, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.resolve(ENTER, 99L, TODAY)).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 적용_시작일은_마감된_달_이전이면_거부() {
        when(periods.latestLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH)).thenReturn(Optional.of(YearMonth.of(2026, 11)));
        assertThatThrownBy(() -> service.create(hr, req(LocalDate.of(2026, 11, 30), RecordMode.PUNCH, MissingPunch.ABSENT)))
                .isInstanceOfSatisfying(AttendanceException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("2026-12-01");
                });
        verify(store, never()).insertPolicy(anyString(), anyBoolean(), anyString());

        when(store.insertPolicy(ENTER, false, "hr1")).thenReturn(5L);
        service.create(hr, req(LocalDate.of(2026, 12, 1), RecordMode.PUNCH, MissingPunch.NEEDS_REVIEW));
        verify(store).insertVersion(eq(ENTER), any());
        assertThat(service.list(ENTER).minEffectiveFrom()).isEqualTo(LocalDate.of(2026, 12, 1));
    }

    @Test
    void 정책_저장은_근태_마감과_공통_잠금을_잡은_뒤_마감일을_검사한다() {
        when(store.insertPolicy(ENTER, false, "hr1")).thenReturn(5L);

        service.create(hr, req(LocalDate.of(2027, 1, 1), RecordMode.SCHEDULE, null));

        InOrder order = inOrder(periods, store);
        order.verify(periods).lockAttendancePolicyBoundary(ENTER);
        order.verify(periods).latestLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH);
        order.verify(store).insertPolicy(ENTER, false, "hr1");
        order.verify(store).insertVersion(eq(ENTER), any());
    }

    @Test
    void 변경은_새_행으로_남기고_같은_시작일은_409() {
        when(store.isDefault(ENTER, 2L)).thenReturn(Optional.of(false));
        LocalDate from = LocalDate.of(2027, 1, 1);
        service.change(hr, 2L, new PolicyRequest("현장직", 3, null, RecordMode.PUNCH, MissingPunch.DEEM_PRESENT, true, 10,
                true, 5, true, true, from, "지각 판정 시작"));
        verify(store).insertVersion(eq(ENTER), eq(new VersionRow(2L, false, from, "현장직", 3, null, "PUNCH",
                "DEEM_PRESENT", true, 10, true, 5, true, true, "지각 판정 시작", "hr1",
                TODAY.atStartOfDay(), null)));

        // #313 타각 정책에는 타각 시 바로 개인 집계를 켤 수 있다
        LocalDate later = LocalDate.of(2027, 2, 1);
        service.change(hr, 2L, new PolicyRequest("현장직", 3, null, RecordMode.PUNCH, MissingPunch.DEEM_PRESENT, null,
                null, null, null, null, true, later, null, null, null, true));
        verify(store).insertVersion(eq(ENTER), eq(new VersionRow(2L, false, later, "현장직", 3, null, "PUNCH",
                "DEEM_PRESENT", false, 0, false, 0, false, true, null, "hr1", TODAY.atStartOfDay(), null, true,
                AttendanceRecordPolicyService.DEFAULT_GPS_ACCURACY_LIMIT_M, true)));

        when(store.hasVersion(ENTER, 2L, from)).thenReturn(true);
        assertThatThrownBy(() -> service.change(hr, 2L, req(from, RecordMode.SCHEDULE, null)))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        when(store.isDefault(ENTER, 404L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.change(hr, 404L, req(from, RecordMode.SCHEDULE, null)))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 기본_정책_변경은_이전_기본_정책의_종료일보다_앞설_수_없다() {
        LocalDate previousEnd = LocalDate.of(2026, 12, 10);
        rows.add(ended(row(1, true, OLD, "이전 기본 정책", null, null, "SCHEDULE", true), previousEnd));
        rows.add(row(2, true, TODAY, "새 기본 정책", null, null, "SCHEDULE", true));
        when(store.isDefault(ENTER, 2L)).thenReturn(Optional.of(true));

        PolicyRequest backdated = new PolicyRequest("새 기본 정책", null, null, RecordMode.SCHEDULE, null, null, null,
                null, null, null, null, LocalDate.of(2026, 12, 1), null);

        assertBad(() -> service.change(hr, 2L, backdated));
        verify(store, never()).insertVersion(eq(ENTER), any());
    }

    @Test
    void 입력_검사() {
        LocalDate from = LocalDate.of(2027, 1, 1);
        // 타각 정책은 미타각 처리 필수
        assertBad(() -> service.create(hr, req(from, RecordMode.PUNCH, null)));
        // 간주 정책에는 미타각 처리·지각 자동 판정 없음
        assertBad(() -> service.create(hr, req(from, RecordMode.SCHEDULE, MissingPunch.ABSENT)));
        assertBad(() -> service.create(hr, new PolicyRequest("간주", 1, null, RecordMode.SCHEDULE, null, true, 10, null,
                null, null, null, from, null)));
        // 허용 분 범위, 우선순위 필수
        assertBad(() -> service.create(hr, new PolicyRequest("타각", 1, null, RecordMode.PUNCH, MissingPunch.ABSENT, true,
                241, null, null, null, null, from, null)));
        assertBad(() -> service.create(hr, new PolicyRequest("타각", null, null, RecordMode.PUNCH, MissingPunch.ABSENT,
                null, null, null, null, null, null, from, null)));
        // #313 타각 시 바로 개인 집계는 타각 정책만(간주 정책에 켜면 400)
        assertBad(() -> service.create(hr, new PolicyRequest("간주", 1, null, RecordMode.SCHEDULE, null, null, null,
                null, null, null, null, from, null, null, null, true)));
        // 기본 정책은 대상·우선순위 없이, 끌 수 없음
        when(store.isDefault(ENTER, 1L)).thenReturn(Optional.of(true));
        assertBad(() -> service.change(hr, 1L, req(from, RecordMode.SCHEDULE, null)));
        assertBad(() -> service.change(hr, 1L, new PolicyRequest("기본 정책", null, null, RecordMode.SCHEDULE, null, null,
                null, null, null, null, false, from, null)));
        service.change(hr, 1L, new PolicyRequest("기본 정책", null, null, RecordMode.SCHEDULE, null, null, null, null, null,
                true, null, from, null));
        verify(store).insertVersion(eq(ENTER), any());
    }

    private void coverageFixture() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));
        rows.add(row(2, false, OLD, "공장", 10, "B", "PUNCH", true));
        rows.add(row(3, false, OLD, "본사", 20, "A", "SCHEDULE", true));
        when(targets.targets(ENTER, allActiveEmployees, TODAY)).thenReturn(List.of(1L, 2L, 3L, 4L));
        when(targets.targets(ENTER, ruleB, TODAY)).thenReturn(List.of(1L, 2L));
        when(targets.targets(ENTER, ruleA, TODAY)).thenReturn(List.of(2L, 3L, 9L)); // 9 = 재직자 아님(명시 포함 퇴직자)
        Employee e2 = mock(Employee.class);
        when(e2.getEmpId()).thenReturn(2L);
        when(e2.getEmpNo()).thenReturn("E002");
        when(e2.getName()).thenReturn("예시사원02");
        when(employees.findByEnterCdAndEmpIdIn(eq(ENTER), any())).thenReturn(List.of(e2));
    }

    @Test
    void 겹침_인원은_앞선_정책이_가져가고_명단에_어디로_갔는지_보인다() {
        coverageFixture();

        Coverage c = service.coverage(ENTER, null);

        assertThat(c.employees()).isEqualTo(4);
        assertThat(c.uncovered()).isZero();
        assertThat(c.policies()).extracting(PolicyCoverage::policyId).containsExactly(2L, 3L, 1L);
        PolicyCoverage factory = c.policies().get(0);
        assertThat(factory.matched()).isEqualTo(2);
        assertThat(factory.applied()).isEqualTo(2);
        assertThat(factory.shadowedCount()).isZero();
        PolicyCoverage office = c.policies().get(1);
        assertThat(office.matched()).isEqualTo(2);      // 퇴직자 9는 세지 않음
        assertThat(office.applied()).isEqualTo(1);
        assertThat(office.shadowedCount()).isEqualTo(1);
        assertThat(office.shadowed().get(0).empNo()).isEqualTo("E002");
        assertThat(office.shadowed().get(0).policyId()).isEqualTo(2L);
        assertThat(office.shadowed().get(0).policyName()).isEqualTo("공장");
        PolicyCoverage def = c.policies().get(2);
        assertThat(def.defaultPolicy()).isTrue();
        assertThat(def.applied()).isEqualTo(1);         // 4번만 어느 정책에도 안 걸림
    }

    @Test
    void 저장_전_미리보기는_새_정책을_넣어_계산하고_같은_우선순위는_경고한다() {
        coverageFixture();
        PolicyRequest everyone = new PolicyRequest("전원 간주", 5, null, RecordMode.SCHEDULE, null, null, null, null, null,
                null, null, TODAY, null);

        Coverage c = service.coverage(ENTER, new CoverageRequest(null, null, false, everyone));

        assertThat(c.warnings()).isEmpty();
        PolicyCoverage draft = c.policies().get(0);
        assertThat(draft.draft()).isTrue();
        assertThat(draft.policyId()).isNull();
        assertThat(draft.applied()).isEqualTo(4);
        assertThat(c.policies().get(1).shadowedCount()).isEqualTo(2);
        verify(store, never()).insertVersion(anyString(), any());

        PolicyRequest same = new PolicyRequest("전원 간주", 10, null, RecordMode.SCHEDULE, null, null, null, null, null,
                null, null, TODAY, null);
        assertThat(service.coverage(ENTER, new CoverageRequest(null, null, false, same)).warnings())
                .singleElement().asString().contains("공장");
    }

    @Test
    void 새_기본_정책_미리보기는_우선순위_없이_검증한다() {
        coverageFixture();
        PolicyRequest draft = new PolicyRequest("새 기본 정책", null, null, RecordMode.SCHEDULE, null, null, null, null,
                null, null, null, TODAY, null);

        Coverage c = service.coverage(ENTER, new CoverageRequest(null, null, true, draft));

        assertThat(c.policies()).filteredOn(PolicyCoverage::draft).singleElement()
                .satisfies(p -> assertThat(p.defaultPolicy()).isTrue());
    }

    @Test
    void 같은_우선순위는_저장_거부_사용_안_하는_정책과_자기_자신은_괜찮다() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));
        rows.add(row(2, false, OLD, "공장", 10, "B", "PUNCH", true));
        rows.add(row(3, false, OLD, "예전", 30, null, "PUNCH", false));
        LocalDate from = LocalDate.of(2027, 1, 1);
        assertThatThrownBy(() -> service.create(hr, new PolicyRequest("본사", 10, null, RecordMode.SCHEDULE, null, null,
                null, null, null, null, null, from, null)))
                .isInstanceOfSatisfying(AttendanceException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("공장");
                });
        verify(store, never()).insertPolicy(anyString(), anyBoolean(), anyString());

        when(store.insertPolicy(ENTER, false, "hr1")).thenReturn(5L);
        service.create(hr, new PolicyRequest("본사", 30, null, RecordMode.SCHEDULE, null, null, null, null, null, null,
                null, from, null));
        when(store.isDefault(ENTER, 2L)).thenReturn(Optional.of(false));
        service.change(hr, 2L, new PolicyRequest("공장", 10, null, RecordMode.SCHEDULE, null, null, null, null, null, null,
                null, LocalDate.of(2027, 2, 1), null));
    }

    // ------------------------------------------------------------------ #310 종료·삭제

    private static final LocalDate NEXT = LocalDate.of(2027, 1, 1);

    @Test
    void 종료일_이후는_적용_안_하고_이전은_그대로_적용() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));
        rows.add(ended(row(2, false, OLD, "전체 타각", 1, null, "PUNCH", true), NEXT));

        assertThat(service.resolve(ENTER, 7L, NEXT.minusDays(1)).policyId()).isEqualTo(2L);
        Applied after = service.resolve(ENTER, 7L, NEXT);
        assertThat(after.policyId()).isEqualTo(1L);
        assertThat(after.defaultPolicy()).isTrue();
        var listed = service.list(ENTER).policies().stream().filter(p -> p.policyId() == 2L).findFirst().orElseThrow();
        assertThat(listed.effectiveTo()).isEqualTo(NEXT);
        assertThat(listed.current()).isNotNull(); // 오늘은 아직 종료 전
        assertThat(listed.applied()).isTrue();
    }

    @Test
    void 미적용_정책은_완전히_지우고_기록을_남기며_적용된_정책은_409() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));
        rows.add(row(2, false, NEXT, "내년 정책", 5, null, "PUNCH", true));
        rows.add(row(3, false, OLD, "지금 정책", 6, null, "PUNCH", true));
        assertThat(service.list(ENTER).policies()).filteredOn(p -> p.policyId() == 2L).singleElement()
                .satisfies(p -> assertThat(p.applied()).isFalse());

        service.delete(hr, 2L);
        InOrder order = inOrder(store);
        order.verify(store).insertLog(eq(ENTER), eq(2L), eq("DELETE"), eq("내년 정책"), eq(false), isNull(), isNull(),
                eq("hr1"), any());
        order.verify(store).delete(ENTER, 2L);

        assertConflict(() -> service.delete(hr, 3L));
        verify(store, never()).delete(ENTER, 3L);
        assertThatThrownBy(() -> service.delete(hr, 404L)).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 정책_종료는_종료일과_기록을_남기고_마감_월_이전_종료일은_400() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));
        rows.add(row(3, false, OLD, "지금 정책", 6, null, "PUNCH", true));
        rows.add(row(4, false, NEXT, "내년 정책", 7, null, "PUNCH", true));
        when(store.end(eq(ENTER), anyLong(), any())).thenReturn(1);
        when(periods.latestLocked(ENTER, WorkPeriodKind.ATTENDANCE_MONTH)).thenReturn(Optional.of(YearMonth.of(2026, 11)));

        assertBad(() -> service.end(hr, 3L, new EndRequest(LocalDate.of(2026, 11, 30), null)));
        assertBad(() -> service.end(hr, 3L, new EndRequest(null, null)));
        assertConflict(() -> service.end(hr, 4L, new EndRequest(NEXT.plusMonths(1), null))); // 적용 전이면 삭제로

        service.end(hr, 3L, new EndRequest(LocalDate.of(2026, 12, 1), " 폐지 "));
        verify(store).end(ENTER, 3L, new PolicyEnd(LocalDate.of(2026, 12, 1), "폐지", "hr1", TODAY.atStartOfDay()));
        verify(store).insertLog(ENTER, 3L, "END", "지금 정책", false, LocalDate.of(2026, 12, 1), "폐지", "hr1",
                TODAY.atStartOfDay());

        rows.set(1, ended(rows.get(1), NEXT));
        assertConflict(() -> service.end(hr, 3L, new EndRequest(NEXT, null)));       // 이미 종료
        when(store.isDefault(ENTER, 3L)).thenReturn(Optional.of(false));
        assertConflict(() -> service.change(hr, 3L, req(NEXT, RecordMode.SCHEDULE, null))); // 종료된 정책 변경
    }

    @Test
    void 정책이_하나뿐이면_기본_정책을_지울_수_없다() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));

        assertConflict(() -> service.end(hr, 1L, new EndRequest(NEXT, null)));
        EndCheck check = service.endCheck(ENTER, 1L, NEXT);
        assertThat(check.allowed()).isFalse();
        assertThat(check.message()).contains("하나뿐");
        verify(store, never()).end(anyString(), anyLong(), any());
    }

    @Test
    void 남은_정책에_안_걸리는_사원이_있으면_기본_정책_종료_거부와_명단() {
        rows.add(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true));
        rows.add(row(2, false, OLD, "공장", 10, "B", "PUNCH", true));
        when(targets.targets(ENTER, allActiveEmployees, NEXT)).thenReturn(List.of(1L, 2L, 3L));
        when(targets.targets(ENTER, ruleB, NEXT)).thenReturn(List.of(1L, 2L));
        Employee e3 = mock(Employee.class);
        when(e3.getEmpId()).thenReturn(3L);
        when(e3.getEmpNo()).thenReturn("E003");
        when(e3.getName()).thenReturn("예시사원03");
        when(employees.findByEnterCdAndEmpIdIn(ENTER, List.of(3L))).thenReturn(List.of(e3));
        when(appointments.assignmentsOn(ENTER, NEXT)).thenReturn(java.util.Map.of(3L,
                new AssignmentView(3L, NEXT, 10L, null, null, null)));
        OrgDeptHist dept = mock(OrgDeptHist.class);
        when(dept.getDeptId()).thenReturn(10L);
        when(dept.getDeptName()).thenReturn("예시본부");
        when(depts.findEffectiveOn(ENTER, NEXT)).thenReturn(List.of(dept));

        EndCheck check = service.endCheck(ENTER, 1L, NEXT);
        assertThat(check.allowed()).isFalse();
        assertThat(check.uncovered().count()).isEqualTo(1);
        assertThat(check.uncovered().people()).singleElement().satisfies(p -> {
            assertThat(p.empNo()).isEqualTo("E003");
            assertThat(p.name()).isEqualTo("예시사원03");
            assertThat(p.deptName()).isEqualTo("예시본부");
        });
        assertConflict(() -> service.end(hr, 1L, new EndRequest(NEXT, null)));
        verify(store, never()).end(anyString(), anyLong(), any());

        // 공장 정책이 모두를 받으면 허용
        when(targets.targets(ENTER, ruleB, NEXT)).thenReturn(List.of(1L, 2L, 3L));
        when(store.end(eq(ENTER), anyLong(), any())).thenReturn(1);
        assertThat(service.endCheck(ENTER, 1L, NEXT).allowed()).isTrue();
        service.end(hr, 1L, new EndRequest(NEXT, null));
        verify(store).end(eq(ENTER), eq(1L), any());
        verify(store).insertLog(eq(ENTER), eq(1L), eq("END"), eq("기본 정책"), eq(true), eq(NEXT), isNull(), eq("hr1"),
                any());
    }

    @Test
    void 기본_정책이_없으면_적용_정책_없음과_명단을_주고_다시_만들_수_있다() {
        rows.add(ended(row(1, true, OLD, "기본 정책", null, null, "SCHEDULE", true), LocalDate.of(2026, 12, 1)));
        rows.add(row(2, false, OLD, "공장", 10, "B", "PUNCH", true));
        when(targets.targets(ENTER, allActiveEmployees, TODAY)).thenReturn(List.of(1L, 2L, 9L));
        when(targets.targets(ENTER, ruleB, TODAY)).thenReturn(List.of(1L, 2L));
        when(employees.findByEnterCdAndEmpIdIn(ENTER, List.of(9L))).thenReturn(List.of());

        Applied none = service.resolve(ENTER, 9L, TODAY);
        assertThat(none.policyId()).isNull();
        assertThat(none.version()).isNull();
        Uncovered u = service.uncovered(ENTER, null);
        assertThat(u.count()).isEqualTo(1);
        assertThat(service.coverage(ENTER, null).uncovered()).isEqualTo(1);
        assertThat(service.list(ENTER).hasDefault()).isFalse();

        PolicyRequest def = new PolicyRequest("새 기본 정책", null, null, RecordMode.SCHEDULE, null, null, null, null, null,
                null, null, LocalDate.of(2026, 11, 30), null);
        assertBad(() -> service.createDefault(hr, def)); // 이전 기본 정책 종료일 전
        when(store.insertPolicy(ENTER, true, "hr1")).thenReturn(7L);
        service.createDefault(hr, new PolicyRequest("새 기본 정책", null, null, RecordMode.SCHEDULE, null, null, null, null,
                null, null, null, TODAY, null));
        verify(store).insertPolicy(ENTER, true, "hr1");
        assertThat(service.list(ENTER).hasDefault()).isTrue();
        assertConflict(() -> service.createDefault(hr, new PolicyRequest("또 기본", null, null, RecordMode.SCHEDULE, null,
                null, null, null, null, null, null, NEXT, null)));
    }

    private static void assertConflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    private static void assertBad(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOfSatisfying(AttendanceException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
