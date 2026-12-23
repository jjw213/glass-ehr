package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AttendancePunch.Check;
import com.glassehr.attendance.AttendancePunch.Type;
import com.glassehr.attendance.PunchDtos.PunchRequest;
import com.glassehr.attendance.PunchDtos.PunchView;
import com.glassehr.attendance.PunchDtos.TodayView;
import com.glassehr.employee.Employee;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.EmpStatus;
import com.glassehr.employee.EmployeeRepository;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 출퇴근 기록 서비스. 사원·시각은 가짜 값(2099년). */
class PunchServiceTest {

    /** 2099-03-02 09:00:30 KST = 00:00:30 UTC */
    private static final Instant NOW = Instant.parse("2099-03-02T00:00:30Z");
    private static final LocalDate TODAY = LocalDate.of(2099, 3, 2);
    private static final String ENTER = "C001";

    private AttendancePunchRepository punches;
    private EmployeeRepository employees;
    private Employee emp;
    private AppointmentService assignments;
    private final List<AttendancePunch> stored = new ArrayList<>();
    private PunchService service;
    private final WorkPeriodGuard periodGuard = mock(WorkPeriodGuard.class);

    @Test
    void 다른_법인_사원의_오늘_기록은_비어_있고_GPS_정책을_조회하지_않는다() {
        MobileGpsService gps = mock(MobileGpsService.class);
        service = new PunchService(punches, employees, assignments, periodGuard, gps, Clock.fixed(NOW, ZoneOffset.UTC));
        TodayView result = service.today("C002", 5L);
        assertThat(result.punches()).isEmpty();
        assertThat(result.mobileGps().enabled()).isFalse();
        assertThat(result.mobileGps().consented()).isFalse();
        verify(gps, never()).status("C002", 5L, TODAY);
    }

    private static AttendanceRecordPolicyService.VersionView version(AttendanceRecordPolicyService.RecordMode mode) {
        return new AttendanceRecordPolicyService.VersionView(LocalDate.of(2099, 1, 1), "가짜 정책", 1, null,
                mode, null, false, 0, false, 0, false, true, null, "sys", null);
    }

    @Test
    void 간주_날이면_오늘_근무일정_구간과_휴게를_돌려준다() {
        WorkHoursService workHours = mock(WorkHoursService.class);
        AttendanceRecordPolicyService policies = mock(AttendanceRecordPolicyService.class);
        when(employees.findByEnterCdAndEmpId(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(policies.versionsByDate(ENTER, 5L, TODAY, TODAY)).thenReturn(
                java.util.Map.of(TODAY, version(AttendanceRecordPolicyService.RecordMode.SCHEDULE)));
        WorkHoursCalculator.Interval work = new WorkHoursCalculator.Interval(TODAY.atTime(9, 0), TODAY.atTime(18, 0));
        WorkHoursCalculator.Interval rest = new WorkHoursCalculator.Interval(TODAY.atTime(12, 0), TODAY.atTime(13, 0));
        when(workHours.workSpansByDate(ENTER, 5L, TODAY, TODAY)).thenReturn(java.util.Map.of(TODAY,
                new WorkHoursService.WorkSpan(List.of(work), List.of(rest), null, null, 480)));
        when(workHours.scheduledDays(ENTER, 5L, TODAY, TODAY)).thenReturn(List.of(
                new WorkHoursService.ScheduledDay(TODAY, WorkHoursCalculator.DayKind.WORKDAY, true, 480)));
        service = new PunchService(punches, employees, assignments, periodGuard, null, workHours, policies,
                Clock.fixed(NOW, ZoneOffset.UTC));

        PunchDtos.DeemedView d = service.today(ENTER, 5L).deemed();

        assertThat(d.workday()).isTrue();
        assertThat(d.contractMinutes()).isEqualTo(480);
        assertThat(d.works()).containsExactly(new PunchDtos.Span(OffsetDateTime.parse("2099-03-02T09:00+09:00"),
                OffsetDateTime.parse("2099-03-02T18:00+09:00")));
        assertThat(d.breaks()).containsExactly(new PunchDtos.Span(OffsetDateTime.parse("2099-03-02T12:00+09:00"),
                OffsetDateTime.parse("2099-03-02T13:00+09:00")));
    }

    @Test
    void 간주_휴일은_근무일_아님이고_타각_날과_다른_법인은_간주_구간이_없다() {
        WorkHoursService workHours = mock(WorkHoursService.class);
        AttendanceRecordPolicyService policies = mock(AttendanceRecordPolicyService.class);
        when(employees.findByEnterCdAndEmpId(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(policies.versionsByDate(ENTER, 5L, TODAY, TODAY)).thenReturn(
                java.util.Map.of(TODAY, version(AttendanceRecordPolicyService.RecordMode.SCHEDULE)));
        when(workHours.workSpansByDate(ENTER, 5L, TODAY, TODAY)).thenReturn(java.util.Map.of(TODAY,
                new WorkHoursService.WorkSpan(List.of(), List.of(), null, null, 480)));
        when(workHours.scheduledDays(ENTER, 5L, TODAY, TODAY)).thenReturn(List.of(
                new WorkHoursService.ScheduledDay(TODAY, WorkHoursCalculator.DayKind.HOLIDAY, true, 0)));
        service = new PunchService(punches, employees, assignments, periodGuard, null, workHours, policies,
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThat(service.today(ENTER, 5L).deemed().workday()).isFalse();

        // 휴일에도 승인된 근로 구간이 있으면 경과 시간을 계산한다.
        var approved = new WorkHoursCalculator.Interval(TODAY.atTime(10, 0), TODAY.atTime(12, 0));
        when(workHours.workSpansByDate(ENTER, 5L, TODAY, TODAY)).thenReturn(java.util.Map.of(TODAY,
                new WorkHoursService.WorkSpan(List.of(approved), List.of(), null, null, 0)));
        assertThat(service.today(ENTER, 5L).deemed().workday()).isTrue();

        when(policies.versionsByDate(ENTER, 5L, TODAY, TODAY)).thenReturn(
                java.util.Map.of(TODAY, version(AttendanceRecordPolicyService.RecordMode.PUNCH)));
        assertThat(service.today(ENTER, 5L).deemed()).isNull();

        assertThat(service.today("C002", 5L).deemed()).isNull();
        verify(policies, never()).versionsByDate("C002", 5L, TODAY, TODAY);
    }

    @Test
    void 타각_즉시_집계는_근무_시작일로_부르고_재집계가_실패해도_타각은_성공한다() {
        // #313: 출근·퇴근은 그날, 오늘 앞선 출근이 없는 새벽 퇴근은 전날(근무 시작일).
        WorkSummaryBatchService batch = mock(WorkSummaryBatchService.class);
        service = new PunchService(punches, employees, assignments, periodGuard, null, null, null, null, batch,
                Clock.fixed(NOW, ZoneOffset.UTC));
        service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.OUT, null));
        verify(batch).onPunch(ENTER, 5L, TODAY.minusDays(1), "emp1");
        service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null));
        service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.OUT, null));
        verify(batch, org.mockito.Mockito.times(2)).onPunch(ENTER, 5L, TODAY, "emp1");

        // 실제 즉시 집계 서비스: 옵션 켠 타각 정책인데 재집계가 실패해도 타각은 저장·성공한다.
        AttendanceRecordPolicyService policies = mock(AttendanceRecordPolicyService.class);
        when(policies.resolve(ENTER, 5L, TODAY)).thenReturn(new AttendanceRecordPolicyService.Applied(5L, TODAY, 1L,
                false, new AttendanceRecordPolicyService.VersionView(LocalDate.of(2099, 1, 1), "타각", 1, null,
                        AttendanceRecordPolicyService.RecordMode.PUNCH,
                        AttendanceRecordPolicyService.MissingPunch.ABSENT, false, 0, false, 0, false, true, null,
                        "sys", null, true, 100, true)));
        WorkHoursService workHours = mock(WorkHoursService.class);
        when(workHours.recalculate(ENTER, 5L, TODAY, TODAY, "emp1")).thenThrow(new IllegalStateException("실패"));
        org.springframework.transaction.PlatformTransactionManager tm =
                mock(org.springframework.transaction.PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(mock(org.springframework.transaction.TransactionStatus.class));
        WorkSummaryBatchService real = new WorkSummaryBatchService(mock(WorkSummaryBatchStore.class),
                mock(DailySummaryBoardService.class), workHours, policies, periodGuard, tm, Clock.systemUTC());
        service = new PunchService(punches, employees, assignments, periodGuard, null, null, null, null, real,
                Clock.fixed(NOW, ZoneOffset.UTC));
        int before = stored.size();
        PunchView v = service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null));
        assertThat(v.workDate()).isEqualTo(TODAY);
        assertThat(stored).hasSize(before + 1);
        verify(workHours).recalculate(ENTER, 5L, TODAY, TODAY, "emp1");
    }

    @Test
    void 근태_월이_마감되면_그_월_출퇴근을_기록하지_않는다() {
        // docs/common-parts-design.md 5.2: 근태 CLOSED 면 그 월 출퇴근 기록 수정 409.
        when(periodGuard.lockPunchWindow(ENTER, YearMonth.of(2099, 3)))
                .thenReturn(Set.of(YearMonth.of(2099, 3)));
        doThrow(new WorkPeriodException(HttpStatus.CONFLICT, "마감"))
                .when(periodGuard).requirePunchMonthOpen(YearMonth.of(2099, 3), Set.of(YearMonth.of(2099, 3)));
        assertThatThrownBy(() -> service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null)))
                .isInstanceOf(WorkPeriodException.class)
                .satisfies(e -> assertThat(((WorkPeriodException) e).status()).isEqualTo(HttpStatus.CONFLICT));
        verify(punches, never()).save(any());
    }

    @BeforeEach
    void setUp() {
        punches = mock(AttendancePunchRepository.class);
        employees = mock(EmployeeRepository.class);
        emp = mock(Employee.class);
        assignments = mock(AppointmentService.class);
        when(assignments.assignmentOn(any(), org.mockito.ArgumentMatchers.anyLong(), any()))
                .thenReturn(new AssignmentView(5L, TODAY, null, "STAFF", null, EmpStatus.ACTIVE));
        when(emp.getEnterCd()).thenReturn("C001");
        when(emp.getHireDate()).thenReturn(LocalDate.of(2099, 1, 1));
        when(employees.findForUpdate(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(punches.findByEnterCdAndEmpIdAndWorkDateOrderByPunchedAtAscPunchIdAsc(any(), any(), any()))
                .thenAnswer(inv -> stored.stream()
                        .filter(p -> p.getEnterCd().equals(inv.getArgument(0))
                                && p.getEmpId().equals(inv.getArgument(1)) && p.getWorkDate().equals(inv.getArgument(2)))
                        .toList());
        when(punches.save(any())).thenAnswer(inv -> {
            AttendancePunch p = inv.getArgument(0);
            ReflectionTestUtils.setField(p, "punchId", (long) stored.size() + 1);
            stored.add(p);
            return p;
        });
        service = new PunchService(punches, employees, assignments, periodGuard, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void 서버_시각으로_기록하고_단말_시각은_참고로만_남긴다() {
        // 단말 시계가 하루 늦게 맞춰져 있어도 기록 시각·근무일은 서버 기준(Asia/Seoul)이다.
        OffsetDateTime client = OffsetDateTime.parse("2099-03-01T08:00:00+09:00");
        PunchView v = service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, client));
        assertThat(v.punchedAt()).isEqualTo(OffsetDateTime.parse("2099-03-02T09:00:30+09:00"));
        assertThat(v.workDate()).isEqualTo(TODAY);
        assertThat(v.check()).isNull();
        AttendancePunch saved = stored.get(0);
        assertThat(saved.getEnterCd()).isEqualTo(ENTER);
        assertThat(saved.getPunchedAt()).isEqualTo(LocalDateTime.of(2099, 3, 2, 9, 0, 30));
        assertThat(saved.getClientTime()).isEqualTo(LocalDateTime.of(2099, 3, 1, 8, 0));
        assertThat(saved.getCreatedBy()).isEqualTo("emp1");
        assertThat(saved.getSource()).isEqualTo(AttendancePunch.Source.WEB);
    }

    @Test
    void 자정_직전_UTC_시각도_서울_날짜로_근무일을_정한다() {
        // 2099-03-01T15:30Z = 2099-03-02 00:30 KST
        service = new PunchService(punches, employees, assignments, periodGuard, Clock.fixed(Instant.parse("2099-03-01T15:30:00Z"), ZoneOffset.UTC));
        assertThat(service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null)).workDate()).isEqualTo(TODAY);
    }

    @Test
    void 중복_출근도_저장하고_표시한다() {
        service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null));
        PunchView second = service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null));
        assertThat(second.check()).isEqualTo(Check.DUPLICATE_IN);
        assertThat(second.checkMessage()).contains("관리자 확인");
        assertThat(stored).hasSize(2);
    }

    @Test
    void 출근_없는_퇴근도_저장하고_표시한다() {
        PunchView v = service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.OUT, null));
        assertThat(v.check()).isEqualTo(Check.OUT_WITHOUT_IN);
        assertThat(stored).hasSize(1);
    }

    @Test
    void 기간_행과_사원_행을_순서대로_잠근_뒤_같은_날_기록을_읽는다() {
        service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null));
        InOrder o = inOrder(periodGuard, employees, punches);
        o.verify(periodGuard).lockPunchWindow(ENTER, YearMonth.of(2099, 3));
        o.verify(employees).findForUpdate(ENTER, 5L);
        o.verify(periodGuard).requirePunchMonthOpen(YearMonth.of(2099, 3), Set.of());
        o.verify(punches).findByEnterCdAndEmpIdAndWorkDateOrderByPunchedAtAscPunchIdAsc(ENTER, 5L, TODAY);
        o.verify(punches).save(any());
    }

    @Test
    void 잠금_대기_중_월이_바뀌면_실제_기록_월의_마감을_검사한다() {
        Clock crossingMonth = new Clock() {
            private int calls;

            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return calls++ == 0 ? Instant.parse("2099-02-28T23:59:59Z")
                        : Instant.parse("2099-03-01T00:00:01Z");
            }
        };
        service = new PunchService(punches, employees, assignments, periodGuard, crossingMonth);
        when(periodGuard.lockPunchWindow(ENTER, YearMonth.of(2099, 2)))
                .thenReturn(Set.of(YearMonth.of(2099, 3)));
        PunchView saved = service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null));

        assertThat(saved.workDate()).isEqualTo(LocalDate.of(2099, 3, 1));
        verify(periodGuard).requirePunchMonthOpen(YearMonth.of(2099, 3), Set.of(YearMonth.of(2099, 3)));
    }

    @Test
    void 사원과_연결되지_않은_계정은_403() {
        assertThatThrownBy(() -> service.punch(ENTER, null, "admin", new PunchRequest(Type.IN, null)))
                .isInstanceOfSatisfying(AttendanceException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.today(ENTER, null)).isInstanceOf(AttendanceException.class);
        verify(punches, never()).save(any());
    }

    @Test
    void 입사_전이나_퇴직일_다음_날부터는_기록하지_않는다() {
        when(emp.getEnterCd()).thenReturn("C001");
        when(emp.getHireDate()).thenReturn(TODAY.plusDays(1));
        assertThatThrownBy(() -> service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null)))
                .isInstanceOfSatisfying(AttendanceException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        when(emp.getEnterCd()).thenReturn("C001");
        when(emp.getHireDate()).thenReturn(TODAY);
        when(emp.getRetireDate()).thenReturn(TODAY.minusDays(1));
        assertThatThrownBy(() -> service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null)))
                .isInstanceOf(AttendanceException.class);
        verify(punches, never()).save(any());
        // 퇴직일 당일까지는 재직이다.
        when(emp.getRetireDate()).thenReturn(TODAY);
        assertThat(service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.OUT, null))).isNotNull();
    }

    @Test
    void 오늘_퇴직발령은_현재값_반영_배치_전에도_기록을_거부한다() {
        when(emp.getEmpStatus()).thenReturn("ACTIVE");
        when(assignments.assignmentOn("C001", 5L, TODAY))
                .thenReturn(new AssignmentView(5L, TODAY, null, "STAFF", null, EmpStatus.RETIRED));
        assertThatThrownBy(() -> service.punch(ENTER, 5L, "emp1", new PunchRequest(Type.IN, null)))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(punches, never()).save(any());
    }

    @Test
    void 없는_사원은_404() {
        assertThatThrownBy(() -> service.punch(ENTER, 9L, "x", new PunchRequest(Type.IN, null)))
                .isInstanceOfSatisfying(AttendanceException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 다른_법인_세션은_사원을_찾지_못해_404이고_기록을_남기지_않는다() {
        // 그룹 관리자가 C002 로 전환한 세션: 본인 사원(C001)은 그 법인에 없다(#126).
        assertThatThrownBy(() -> service.punch("C002", 5L, "emp1", new PunchRequest(Type.IN, null)))
                .isInstanceOfSatisfying(AttendanceException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(punches, never()).save(any());
    }

    @Test
    void 오늘_요약은_첫_출근_시각과_경과_시간을_준다() {
        stored.add(new AttendancePunch(ENTER, 5L, Type.IN, LocalDateTime.of(2099, 3, 2, 7, 30), null, null,
                AttendancePunch.Source.WEB, "emp1"));
        ReflectionTestUtils.setField(stored.get(0), "punchId", 1L);
        stored.add(new AttendancePunch(ENTER, 5L, Type.IN, LocalDateTime.of(2099, 3, 1, 9, 0), null, null,
                AttendancePunch.Source.WEB, "emp1"));
        TodayView t = service.today(ENTER, 5L);
        assertThat(t.serverNow()).isEqualTo(OffsetDateTime.parse("2099-03-02T09:00:30+09:00"));
        assertThat(t.workDate()).isEqualTo(TODAY);
        assertThat(t.firstInAt()).isEqualTo(OffsetDateTime.parse("2099-03-02T07:30:00+09:00"));
        assertThat(t.working()).isTrue();
        assertThat(t.elapsedMinutes()).isEqualTo(90L);
        assertThat(t.punches()).hasSize(1);
        // 다른 법인 세션에서는 이 기록이 보이지 않는다.
        assertThat(service.today("C002", 5L).punches()).isEmpty();
    }

    @Test
    void 원시_기록은_추가만_된다_저장소에_삭제가_없고_엔티티는_고칠_수_없다() {
        assertThat(Arrays.stream(AttendancePunchRepository.class.getMethods()).map(Method::getName))
                .containsExactlyInAnyOrder("save", "findByEnterCdAndEmpIdAndWorkDateOrderByPunchedAtAscPunchIdAsc")
                .noneMatch(n -> n.startsWith("delete"));
        assertThat(Arrays.stream(AttendancePunch.class.getDeclaredMethods())
                .filter(m -> Modifier.isPublic(m.getModifiers())).map(Method::getName))
                .noneMatch(n -> n.startsWith("set"));
        assertThat(Arrays.stream(AttendancePunch.class.getDeclaredFields())
                .map(f -> f.getAnnotation(jakarta.persistence.Column.class)))
                .allSatisfy(c -> assertThat(c.updatable()).isFalse());
    }
}
