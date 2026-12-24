package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.WorkPatternDtos.AssignRequest;
import com.glassehr.attendance.WorkPatternDtos.AssignmentView;
import com.glassehr.attendance.WorkPatternDtos.WorkPatternRequest;
import com.glassehr.attendance.WorkPatternDtos.WorkPatternView;
import com.glassehr.code.CodeDtos.UsagePage;
import com.glassehr.code.CodeDtos.UsageSummary;
import com.glassehr.code.CodeDtos.UsageTable;
import com.glassehr.code.CodeReferences;
import com.glassehr.code.CodeUsageRepository;
import com.glassehr.employee.Employee;
import com.glassehr.setting.SettingReferences;
import com.glassehr.setting.SettingUsageService;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateException;
import java.lang.reflect.Field;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 근무유형 서비스. 검사 기준값은 {@link WorkPatternLegalLimits} 목으로 넣는 <b>임의 값이며 법령 수치가 아니다</b>.
 */
class WorkPatternServiceTest {

    private static final String ENTER = "C001";
    private static final ZoneId SEOUL =ZoneId.of("Asia/Seoul");
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 13);
    /** 임의 기준값(법령 수치 아님): 1일 7시간, 1주 30시간, 3시간→20분, 6시간→45분, 주휴일 1일. */
    private static final WorkPatternRules.Limits FAKE = new WorkPatternRules.Limits(420, 1800, 180, 20, 360, 45, 1);

    private WorkPatternRepository patterns;
    private EmpWorkPatternRepository assignments;
    private EmployeeRepository employees;
    private WorkPatternLegalLimits limits;
    private WorkPatternService service;
    private final List<EmpWorkPattern> saved = new ArrayList<>();

    @BeforeEach
    void setUp() {
        patterns = mock(WorkPatternRepository.class);
        assignments = mock(EmpWorkPatternRepository.class);
        employees = mock(EmployeeRepository.class);
        limits = mock(WorkPatternLegalLimits.class);
        when(limits.asOf(any())).thenReturn(FAKE);
        when(patterns.save(any())).thenAnswer(inv -> withId(inv.getArgument(0), "patternId", 10L));
        when(assignments.save(any())).thenAnswer(inv -> {
            EmpWorkPattern a = inv.getArgument(0);
            saved.add(a);
            return a;
        });
        workerTypes = mock(WorkerTypeService.class);
        when(workerTypes.classifyPattern(any(), any(), any(Integer.class), any())).thenReturn(WorkerType.PART_TIME);
        Clock clock = Clock.fixed(TODAY.atTime(9, 0).atZone(SEOUL).toInstant(), SEOUL);
        codeUsages = mock(CodeUsageRepository.class);
        service = new WorkPatternService(patterns, assignments, employees, limits, workerTypes,
                new SettingUsageService(codeUsages), clock);
    }

    private CodeUsageRepository codeUsages;

    private WorkerTypeService workerTypes;

    @Test
    void 저장할_때_적용_근로자_유형을_1주_소정근로시간으로_계산한다() {
        WorkPatternView v = service.create(ENTER, okReq("PT"));
        assertThat(v.workerType()).isEqualTo(WorkerType.PART_TIME);
        verify(workerTypes).classifyPattern(ENTER, null, 1800, TODAY);
    }

    @Test
    void 통상근로자_비교_기준은_기존_판정과_무관하게_통상으로_저장한다() {
        WorkPatternRequest req = new WorkPatternRequest("FT30", "주 30시간", 540, 945, 720, 45,
                "WWWWWOH", true, true, null);

        WorkPatternView v = service.create(ENTER, req);

        assertThat(v.fullTimeBaseline()).isTrue();
        assertThat(v.workerType()).isEqualTo(WorkerType.FULL_TIME);
        verify(workerTypes, never()).classifyPattern(any(), any(), any(Integer.class), any());
    }

    @Test
    void 시각을_바꾸면_자기_자신을_빼고_근로자_유형을_다시_계산한다() {
        WorkPattern p = pattern(7, true);
        when(patterns.findForUpdate(ENTER, 7)).thenReturn(Optional.of(p));
        WorkPatternRequest changed = new WorkPatternRequest("DAY", "주간", 540, 885, 720, 45, "WWWWWOH", true, null);
        WorkPatternView v = service.update(ENTER, 7, changed);
        assertThat(v.workerType()).isEqualTo(WorkerType.PART_TIME);
        verify(workerTypes).classifyPattern(ENTER, 7L, 1500, TODAY);
    }

    @Test
    void 통상근로자_비교_기준을_바꾸면_같은_법인의_기존_근무유형도_재판정한다() {
        WorkPattern baseline = pattern(7, true);
        WorkPattern existing = pattern(8, true);
        when(patterns.findForUpdate(ENTER, 7)).thenReturn(Optional.of(baseline));
        when(patterns.findByEnterCdOrderByPatternCodeAsc(ENTER)).thenReturn(List.of(baseline, existing));
        WorkPatternRequest req = new WorkPatternRequest("DAY", "주간", 540, 945, 720, 45,
                "WWWWWOH", true, true, null);

        service.update(ENTER, 7, req);

        assertThat(baseline.isFullTimeBaseline()).isTrue();
        assertThat(baseline.getWorkerType()).isEqualTo(WorkerType.FULL_TIME);
        assertThat(existing.getWorkerType()).isEqualTo(WorkerType.PART_TIME);
        verify(workerTypes).classifyPattern(ENTER, 8L, 1800, TODAY);
    }

    private static <T> T withId(T entity, String field, Object id) {
        try {
            Field f = entity.getClass().getDeclaredField(field);
            f.setAccessible(true);
            f.set(entity, id);
            return entity;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 09:00~16:45, 휴게 12:00부터 45분, 월~금 근무·토 휴무·일 주휴 → 1일 7시간, 1주 35시간(임의 한도 30시간 초과). */
    private static WorkPatternRequest req(String code, String days) {
        return new WorkPatternRequest(code, "주간", 540, 1005, 720, 45, days, null, null);
    }

    /** 1일 6시간(09:00~15:45, 휴게 45분) x 5일 = 30시간. */
    private static WorkPatternRequest okReq(String code) {
        return new WorkPatternRequest(code, "주간", 540, 945, 720, 45, "WWWWWOH", true, " 비고 ");
    }

    private static WorkPattern pattern(long id, boolean active) {
        WorkPatternRequest r = okReq("DAY");
        WorkPattern p = new WorkPattern(ENTER, "DAY","주간", r.spec(), new WorkPatternRules.Result(360, 1800, List.of()),
                WorkerType.FULL_TIME, active, null, LocalDateTime.of(2026, 1, 1, 0, 0));
        return withId(p, "patternId", id);
    }

    private static Employee employee(LocalDate hire, LocalDate retire) {
        Employee e = mock(Employee.class);
        when(e.getHireDate()).thenReturn(hire);
        when(e.getRetireDate()).thenReturn(retire);
        return e;
    }

    /** 사원 5번. 목 생성과 스터빙을 따로 해야 한다(thenReturn 안에서 스터빙하면 Mockito 오류). */
    private void givenEmployee(LocalDate hire, LocalDate retire) {
        Employee e = employee(hire, retire);
        when(employees.findForUpdate(ENTER, 5)).thenReturn(Optional.of(e));
    }

    @Test
    void 기준_안이면_소정근로시간을_계산해_저장한다() {
        WorkPatternView v = service.create(ENTER,okReq("DAY"));
        assertThat(v.patternId()).isEqualTo(10L);
        assertThat(v.dailyContractMinutes()).isEqualTo(360);
        assertThat(v.weeklyContractMinutes()).isEqualTo(1800);
        assertThat(v.note()).isEqualTo("비고");
        assertThat(v.active()).isTrue();
        verify(limits).asOf(TODAY);
    }

    @Test
    void 주_한도를_넘으면_422로_거부하고_저장하지_않는다() {
        assertThatThrownBy(() -> service.create(ENTER,req("DAY", "WWWWWOH")))
                .isInstanceOfSatisfying(AttendanceException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
                    assertThat(e.violations()).extracting(WorkPatternRules.Violation::code)
                            .contains(WorkPatternRules.Code.WEEKLY_LIMIT_EXCEEDED);
                });
        verify(patterns, never()).save(any());
    }

    @Test
    void 주휴일이_없으면_거부() {
        WorkPatternRequest r = new WorkPatternRequest("DAY", "주간", 540, 945, 720, 45, "WWWWWOO", null, null);
        assertThatThrownBy(() -> service.create(ENTER,r))
                .isInstanceOfSatisfying(AttendanceException.class, e -> assertThat(e.violations())
                        .extracting(WorkPatternRules.Violation::code)
                        .contains(WorkPatternRules.Code.WEEKLY_HOLIDAY_REQUIRED));
    }

    @Test
    void 기준값이_없으면_저장하지_않는다() {
        LegalRateException missing = mock(LegalRateException.class);
        when(limits.asOf(any())).thenThrow(missing);
        assertThatThrownBy(() -> service.create(ENTER,okReq("DAY"))).isSameAs(missing);
        verify(patterns, never()).save(any());
    }

    @Test
    void 코드가_겹치면_409() {
        when(patterns.existsByEnterCdAndPatternCode(ENTER, "DAY")).thenReturn(true);
        assertThatThrownBy(() -> service.create(ENTER,okReq("DAY")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 배정된_유형은_시각을_바꿀_수_없고_이름은_바꿀_수_있다() {
        WorkPattern p = pattern(3, true);
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(p));
        when(assignments.existsByEnterCdAndPatternId(ENTER, 3L)).thenReturn(true);

        WorkPatternRequest changed = new WorkPatternRequest("DAY", "주간", 600, 1005, 780, 45, "WWWWWOH", true, null);
        assertThatThrownBy(() -> service.update(ENTER,3, changed))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));

        WorkPatternRequest renamed = new WorkPatternRequest("DAY", "주간 A", 540, 945, 720, 45, "WWWWWOH", false, null);
        WorkPatternView v = service.update(ENTER,3, renamed);
        assertThat(v.patternName()).isEqualTo("주간 A");
        assertThat(v.active()).isFalse();
        assertThat(v.assigned()).isTrue();
    }

    @Test
    void 일주_시작_요일_덮어쓰기는_만들_때_저장하고_배정된_유형은_바꿀_수_없다() {
        // #355: 근무유형의 1주 시작 요일(7=일). 비우면 법인 기본값.
        WorkPatternRequest sun = new WorkPatternRequest("SUN", "일요일 시작", 540, 945, 720, 45,
                "HWWWWWO", null, true, null, 7);
        assertThat(service.create(ENTER, sun).weekStartDow()).isEqualTo(7);

        WorkPattern p = pattern(3, true);
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(p));
        WorkPatternRequest toSun = new WorkPatternRequest("DAY", "주간", 540, 945, 720, 45, "WWWWWOH", null, true,
                null, 7);
        when(assignments.existsByEnterCdAndPatternId(ENTER, 3L)).thenReturn(true);
        assertThatThrownBy(() -> service.update(ENTER, 3, toSun))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(p.getWeekStartDow()).isNull();

        when(assignments.existsByEnterCdAndPatternId(ENTER, 3L)).thenReturn(false);
        assertThat(service.update(ENTER, 3, toSun).weekStartDow()).isEqualTo(7);
    }

    @Test
    void 배정_안_된_유형은_시각을_바꾸면_다시_검사한다() {
        WorkPattern p = pattern(3, true);
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(p));
        assertThatThrownBy(() -> service.update(ENTER,3, req("DAY", "WWWWWOH")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));

        WorkPatternRequest shorter = new WorkPatternRequest("DAY", "주간", 540, 885, 720, 45, "WWWWWOH", true, null);
        WorkPatternView v = service.update(ENTER,3, shorter);
        assertThat(v.dailyContractMinutes()).isEqualTo(300);
        assertThat(v.weeklyContractMinutes()).isEqualTo(1500);
    }

    @Test
    void 코드는_바꿀_수_없다() {
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(pattern(3, true)));
        assertThatThrownBy(() -> service.update(ENTER,3, okReq("NIGHT")))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 배정은_적용_시작일_기준값으로_검사하고_이전_배정을_닫는다() {
        Employee e = employee(LocalDate.of(2026, 1, 2), null);
        when(employees.findForUpdate(ENTER, 5)).thenReturn(Optional.of(e));
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(pattern(3, true)));
        EmpWorkPattern prev = new EmpWorkPattern(ENTER, 5,3, LocalDate.of(2026, 1, 2), null, "hr", LocalDateTime.now());
        when(assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(ENTER, 5L)).thenReturn(List.of(prev));

        LocalDate from = LocalDate.of(2027, 1, 1);
        AssignmentView v = service.assign(ENTER,5, new AssignRequest(3L, from, "부서 이동"), "hr1");

        assertThat(prev.getValidTo()).isEqualTo(from);
        assertThat(v.validFrom()).isEqualTo(from);
        assertThat(v.validTo()).isNull();
        assertThat(v.patternCode()).isEqualTo("DAY");
        assertThat(saved).singleElement().satisfies(a -> {
            assertThat(a.getCreatedBy()).isEqualTo("hr1");
            assertThat(a.getAssignReason()).isEqualTo("부서 이동");
        });
        verify(limits).asOf(from);
    }

    @Test
    void 마지막_배정_시작일_이전이나_같은_날에는_배정할_수_없다() {
        givenEmployee(LocalDate.of(2026, 1, 2), null);
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(pattern(3, true)));
        EmpWorkPattern prev = new EmpWorkPattern(ENTER, 5,3, LocalDate.of(2026, 6, 1), null, "hr", LocalDateTime.now());
        when(assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(ENTER, 5L)).thenReturn(List.of(prev));

        for (LocalDate d : List.of(LocalDate.of(2026, 6, 1), LocalDate.of(2026, 5, 31))) {
            assertThatThrownBy(() -> service.assign(ENTER,5, new AssignRequest(3L, d, null), "hr"))
                    .as(d.toString()).isInstanceOfSatisfying(AttendanceException.class,
                            ex -> assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThat(prev.getValidTo()).isNull();
        assertThat(saved).isEmpty();
    }

    @Test
    void 가장_최근의_같은날_배정은_후속_근무유형으로_바꿀_수_있다() {
        givenEmployee(LocalDate.of(2026, 1, 2), null);
        WorkPattern replacement = pattern(3, true);
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(replacement));
        LocalDate from = LocalDate.of(2026, 6, 1);
        EmpWorkPattern latest = withId(new EmpWorkPattern(ENTER, 5,2, from, "복원", "hr", LocalDateTime.now()),
                "assignId", 9L);
        when(assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(ENTER, 5L)).thenReturn(List.of(latest));

        AssignmentView view = service.replaceLatest(ENTER, 5,9, new AssignRequest(3L, from, "후속 단축"));

        assertThat(latest.getPatternId()).isEqualTo(3);
        assertThat(view.assignId()).isEqualTo(9);
    }

    @Test
    void 입사일_전이나_퇴직일_뒤에는_배정할_수_없다() {
        givenEmployee(LocalDate.of(2026, 3, 2), LocalDate.of(2026, 9, 30));
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(pattern(3, true)));

        assertThatThrownBy(() -> service.assign(ENTER,5, new AssignRequest(3L, LocalDate.of(2026, 3, 1), null), "hr"))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.assign(ENTER,5, new AssignRequest(3L, LocalDate.of(2026, 10, 1), null), "hr"))
                .isInstanceOf(AttendanceException.class);
        // 입사일·퇴직일 당일은 된다
        assertThat(service.assign(ENTER,5, new AssignRequest(3L, LocalDate.of(2026, 3, 2), null), "hr").validFrom())
                .isEqualTo(LocalDate.of(2026, 3, 2));
    }

    @Test
    void 사용_중지된_유형이나_없는_사원은_배정할_수_없다() {
        givenEmployee(LocalDate.of(2026, 1, 2), null);
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(pattern(3, false)));
        assertThatThrownBy(() -> service.assign(ENTER,5, new AssignRequest(3L, TODAY, null), "hr"))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));

        when(employees.findForUpdate(eq(ENTER), anyLong())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.assign(ENTER,9, new AssignRequest(3L, TODAY, null), "hr"))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 배정_시점_기준값으로_위반이면_배정하지_않는다() {
        givenEmployee(LocalDate.of(2026, 1, 2), null);
        when(patterns.findForUpdate(ENTER, 3)).thenReturn(Optional.of(pattern(3, true)));
        LocalDate from = LocalDate.of(2027, 1, 1);
        // 임의로 더 엄격한 한도(1주 25시간)가 적용되는 날
        when(limits.asOf(from)).thenReturn(new WorkPatternRules.Limits(420, 1500, 180, 20, 360, 45, 1));
        assertThatThrownBy(() -> service.assign(ENTER,5, new AssignRequest(3L, from, null), "hr"))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY));
        assertThat(saved).isEmpty();
    }

    @Test
    void 기준일_배정을_찾는다() {
        Employee e = employee(LocalDate.of(2026, 1, 2), null);
        when(employees.findByEnterCdAndEmpId(ENTER, 5L)).thenReturn(Optional.of(e));
        when(patterns.findByEnterCdAndPatternId(ENTER, 3L)).thenReturn(Optional.of(pattern(3, true)));
        EmpWorkPattern a = new EmpWorkPattern(ENTER, 5,3, LocalDate.of(2026, 1, 2), null, "hr", LocalDateTime.now());
        a.closeAt(LocalDate.of(2026, 7, 1));
        EmpWorkPattern b = new EmpWorkPattern(ENTER, 5,3, LocalDate.of(2026, 7, 1), null, "hr", LocalDateTime.now());
        when(assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(ENTER, 5L)).thenReturn(List.of(a, b));

        assertThat(service.effective(ENTER,5, LocalDate.of(2026, 6, 30))).get()
                .extracting(AssignmentView::validTo).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(service.effective(ENTER,5, LocalDate.of(2026, 7, 1))).get()
                .extracting(AssignmentView::validFrom).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(service.effective(ENTER,5, LocalDate.of(2026, 1, 1))).isEmpty();
        assertThat(service.history(ENTER, 5)).hasSize(2);
    }

    @Test
    void 오늘은_서울_기준() {
        Clock utcLate = Clock.fixed(Instant.parse("2026-11-12T15:30:00Z"), ZoneId.of("UTC"));
        WorkPatternService s = new WorkPatternService(patterns, assignments, employees, limits, workerTypes,
                new SettingUsageService(codeUsages), utcLate);
        assertThat(s.today()).isEqualTo(LocalDate.of(2026, 11, 13));
    }

    // ---- 설정 대상 공통 규칙(#223, docs/common-parts-design.md 7.1·7.3)

    private static CodeReferences.Ref settingRef(String table) {
        return SettingReferences.find(SettingReferences.WORK_PATTERN, table).orElseThrow();
    }

    @Test
    void 참조_없는_근무유형은_물리_삭제한다() {
        WorkPattern p = pattern(7, true);
        when(patterns.findForUpdate(ENTER, 7)).thenReturn(Optional.of(p));

        service.delete(ENTER, 7);

        verify(patterns).delete(p);
    }

    @Test
    void 통상근로자_비교_기준을_삭제하면_삭제를_반영한_기준으로_나머지를_재판정한다() {
        WorkPattern baseline = pattern(7, true);
        baseline.changeFullTimeBaseline(true);
        WorkPattern existing = pattern(8, true);
        when(patterns.findForUpdate(ENTER, 7)).thenReturn(Optional.of(baseline));
        when(patterns.findByEnterCdOrderByPatternCodeAsc(ENTER)).thenReturn(List.of(existing));

        service.delete(ENTER, 7);

        verify(patterns).delete(baseline);
        verify(patterns).flush();
        verify(workerTypes).classifyPattern(ENTER, 8L, 1800, TODAY);
        assertThat(existing.getWorkerType()).isEqualTo(WorkerType.PART_TIME);
    }

    @Test
    void 배정_집계_정책이_참조하는_근무유형_삭제는_409이고_사용처_건수를_알려준다() {
        WorkPattern p = pattern(7, true);
        when(patterns.findForUpdate(ENTER, 7)).thenReturn(Optional.of(p));
        when(codeUsages.count(ENTER, settingRef("emp_work_pattern"), "7")).thenReturn(3L);
        when(codeUsages.count(ENTER, settingRef("attendance_daily_summary"), "7")).thenReturn(40L);
        when(codeUsages.count(ENTER, settingRef("work_policy"), "7")).thenReturn(1L);

        assertThatThrownBy(() -> service.delete(ENTER, 7))
                .isInstanceOfSatisfying(AttendanceException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).isEqualTo("사용 중이라 삭제할 수 없어요. 사용 안 함으로 바꿔 주세요"
                            + " (사원 근무유형 배정 3건, 일별 근로시간 집계 40건, 근무 정책 1건)");
                });
        verify(patterns, never()).delete(any());
    }

    @Test
    void 다른_법인_근무유형_삭제와_사용처는_404() {
        when(patterns.findForUpdate(ENTER, 99)).thenReturn(Optional.empty());
        when(patterns.findByEnterCdAndPatternId(ENTER, 99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.delete(ENTER, 99))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.usages(ENTER, 99, true))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 사용처는_테이블별_건수와_행_목록을_공통코드와_같은_모양으로_준다() {
        WorkPattern p = pattern(7, true);
        when(patterns.findByEnterCdAndPatternId(ENTER, 7L)).thenReturn(Optional.of(p));
        when(codeUsages.count(ENTER, settingRef("emp_work_pattern"), "7")).thenReturn(2L);
        when(codeUsages.rows(ENTER, settingRef("emp_work_pattern"), "7", 0, SettingUsageService.PAGE_SIZE))
                .thenReturn(List.of(new CodeUsageRepository.UsageRow("E001", "가짜사원", TODAY)));

        UsageSummary s = service.usages(ENTER, 7, false);
        assertThat(s.total()).isEqualTo(2);
        assertThat(s.tables()).extracting(UsageTable::label).containsExactly("사원 근무유형 배정");
        assertThat(s.rowsVisible()).isFalse();

        UsagePage page = service.usageRows(ENTER, 7, "emp_work_pattern", 0);
        assertThat(page.rows()).extracting(CodeUsageRepository.UsageRow::empNo).containsExactly("E001");
        assertThatThrownBy(() -> service.usageRows(ENTER, 7, "employee", 0))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 사용_안_함으로_숨긴_근무유형은_새로_배정할_수_없다() {
        Employee e = mock(Employee.class);
        when(e.getHireDate()).thenReturn(LocalDate.of(2020, 1, 1));
        when(employees.findForUpdate(ENTER, 1L)).thenReturn(Optional.of(e));
        when(patterns.findForUpdate(ENTER, 7)).thenReturn(Optional.of(pattern(7, false)));

        assertThatThrownBy(() -> service.assign(ENTER, 1L, new AssignRequest(7L, TODAY, null), "admin"))
                .isInstanceOfSatisfying(AttendanceException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(saved).isEmpty();
    }
}
