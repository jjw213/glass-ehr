package com.glassehr.workperiod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

/** 작업 기간 단계 진행·되돌리기·잠금(docs/common-parts-design.md 5.1~5.3). 법인·사용자는 가짜 값. */
class WorkPeriodServiceTest {

    private static final String ENTER = "C001";
    private static final YearMonth MONTH = YearMonth.of(2099, 3);
    private static final WorkPeriodKind ATT = WorkPeriodKind.ATTENDANCE_MONTH;
    private static final WorkPeriodKind PAY = WorkPeriodKind.PAYROLL_MONTH;

    private WorkPeriodStore store;
    private WorkPeriodService service;
    private WorkPeriodGuard guard;

    private static AuthUser user(Permission... perms) {
        return new AuthUser("T001", ENTER, ENTER, "hr1", 100L, Set.of("HR"), Set.of(perms), Set.of(), "ip");
    }

    @BeforeEach
    void setUp() {
        store = mock(WorkPeriodStore.class);
        service = new WorkPeriodService(store);
        guard = new WorkPeriodGuard(store);
        when(store.history(any(), any(), any())).thenReturn(List.of());
        when(store.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(store.lockStage(any(), any(), any(), anyString())).thenAnswer(invocation -> {
            WorkPeriodKind kind = invocation.getArgument(1);
            return kind.firstStage();
        });
    }

    private static HttpStatus status(Throwable e) {
        return ((WorkPeriodException) e).status();
    }

    @Test
    void 기록이_없으면_첫_단계이고_잠기지_않는다() {
        assertThat(guard.stage(ENTER, ATT, MONTH)).isEqualTo("OPEN");
        assertThat(guard.isLocked(ENTER, ATT, MONTH)).isFalse();
        guard.requireOpen(ENTER, ATT, MONTH);
    }

    @Test
    void 잠긴_단계면_requireOpen이_409로_거부한다() {
        when(store.lockStage(ENTER, ATT, MONTH, "work-period-guard")).thenReturn("REVIEW");
        guard.requireOpen(ENTER, ATT, MONTH);
        when(store.lockStage(ENTER, ATT, MONTH, "work-period-guard")).thenReturn("CLOSED");
        assertThatThrownBy(() -> guard.requireOpen(ENTER, ATT, MONTH))
                .isInstanceOf(WorkPeriodException.class)
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));

        // 급여 월은 CONFIRMED 부터 잠긴다(CALCULATED 는 무효화 대상이지 잠금 아님).
        when(store.stage(ENTER, PAY, MONTH)).thenReturn(Optional.of("CALCULATED"));
        assertThat(guard.isLocked(ENTER, PAY, MONTH)).isFalse();
        when(store.stage(ENTER, PAY, MONTH)).thenReturn(Optional.of("CONFIRMED"));
        assertThat(guard.isLocked(ENTER, PAY, MONTH)).isTrue();
        when(store.stage(ENTER, PAY, MONTH)).thenReturn(Optional.of("PAID"));
        assertThat(guard.isLocked(ENTER, PAY, MONTH)).isTrue();
    }

    @Test
    void 저장_전_검사는_단계_변경과_같은_기간_행을_잠근다() {
        guard.requireOpen(ENTER, ATT, MONTH);

        verify(store).lockStage(ENTER, ATT, MONTH, "work-period-guard");
    }

    @Test
    void 월초_재계산은_전월과_당월을_순서대로_잠근다() {
        LocalDate first = LocalDate.of(2099, 3, 1);
        when(store.lockStage(ENTER, ATT, YearMonth.of(2099, 2), "work-period-guard")).thenReturn("OPEN");
        when(store.lockStage(ENTER, ATT, YearMonth.of(2099, 3), "work-period-guard")).thenReturn("OPEN");

        assertThat(guard.lockAttendanceRecalculation(ENTER, first)).isEqualTo(first.minusDays(1));

        InOrder order = inOrder(store);
        order.verify(store).lockStage(ENTER, ATT, YearMonth.of(2099, 2), "work-period-guard");
        order.verify(store).lockStage(ENTER, ATT, YearMonth.of(2099, 3), "work-period-guard");
    }

    @Test
    void 전월이_마감됐으면_월초_재계산을_당월부터_시작한다() {
        LocalDate first = LocalDate.of(2099, 3, 1);
        when(store.lockStage(ENTER, ATT, YearMonth.of(2099, 2), "work-period-guard")).thenReturn("CLOSED");

        assertThat(guard.lockAttendanceRecalculation(ENTER, first)).isEqualTo(first);
    }

    @Test
    void 근태_월을_한_단계씩_진행하고_이력을_남긴다() {
        when(store.lockStage(ENTER, ATT, MONTH, "hr1")).thenReturn("OPEN");
        service.advance(user(Permission.ATTENDANCE_CLOSE), ATT, MONTH, "OPEN");
        verify(store).changeStage(ENTER, ATT, MONTH, "ADVANCE", "OPEN", "REVIEW", null, "hr1", 100L);
        InOrder order = inOrder(store);
        order.verify(store).lockAttendancePolicyBoundary(ENTER);
        order.verify(store).lockStage(ENTER, ATT, MONTH, "hr1");
    }

    @Test
    void 진행은_권한과_현재_단계를_확인한다() {
        assertThatThrownBy(() -> service.advance(user(Permission.PAYROLL_CLOSE), ATT, MONTH, "OPEN"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.FORBIDDEN));
        when(store.lockStage(ENTER, ATT, MONTH, "hr1")).thenReturn("REVIEW");
        assertThatThrownBy(() -> service.advance(user(Permission.ATTENDANCE_CLOSE), ATT, MONTH, "OPEN"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        when(store.lockStage(ENTER, ATT, MONTH, "hr1")).thenReturn("CLOSED");
        assertThatThrownBy(() -> service.advance(user(Permission.ATTENDANCE_CLOSE), ATT, MONTH, "CLOSED"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        // 급여 월은 화면 API 로 진행하지 않는다(계산·확정 처리에서만).
        assertThatThrownBy(() -> service.advance(user(Permission.PAYROLL_CLOSE), PAY, MONTH, "INPUT"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).changeStage(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 급여_이력_저장은_법인_행을_잠근다() {
        guard.lockPayrollBoundary(ENTER);
        verify(store).lockPeriodBoundary(ENTER);
    }

    @Test
    void 급여_확정은_급여_월_전에_이력_저장과_같은_법인_행을_잠근다() {
        when(store.lockStage(ENTER, PAY, MONTH, "sys")).thenReturn("CALCULATED");
        service.advance(ENTER, PAY, MONTH, "CALCULATED", "sys", null);
        InOrder order = inOrder(store);
        order.verify(store).lockPeriodBoundary(ENTER);
        order.verify(store).lockStage(ENTER, PAY, MONTH, "sys");
        order.verify(store).changeStage(ENTER, PAY, MONTH, "ADVANCE", "CALCULATED", "CONFIRMED", null, "sys", null);
    }

    @Test
    void 급여_계산은_그_월_근태가_마감되어야_한다() {
        when(store.lockStage(ENTER, PAY, MONTH, "sys")).thenReturn("INPUT");
        when(store.stage(ENTER, ATT, MONTH)).thenReturn(Optional.of("REVIEW"));
        assertThatThrownBy(() -> service.advance(ENTER, PAY, MONTH, "INPUT", "sys", null))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        when(store.stage(ENTER, ATT, MONTH)).thenReturn(Optional.of("CLOSED"));
        assertThat(service.advance(ENTER, PAY, MONTH, "INPUT", "sys", null)).isEqualTo("CALCULATED");
    }

    @Test
    void 근태를_구독하지_않은_고객사는_근태_연계_없이_급여를_계산한다() {
        com.glassehr.tenant.EnterCompanyGate companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        service.setModuleLookup(companies, t -> Set.of("home", "hr", "payroll", "system", "settings"));
        when(store.lockStage(ENTER, PAY, MONTH, "sys")).thenReturn("INPUT");
        when(store.stage(ENTER, ATT, MONTH)).thenReturn(Optional.empty());
        assertThat(service.advance(ENTER, PAY, MONTH, "INPUT", "sys", null)).isEqualTo("CALCULATED");

        // 근태를 켠 고객사는 지금처럼 근태 월 마감이 먼저다
        service.setModuleLookup(companies, t -> Set.of("home", "hr", "attendance", "payroll", "system", "settings"));
        assertThatThrownBy(() -> service.advance(ENTER, PAY, MONTH, "INPUT", "sys", null))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
    }

    /** 근태만 중간 해지(#430)한 고객사 대역: 근태 켜짐 여부·읽기 전용·마지막 켜진 날·빈 기간을 정한다. */
    private record EndedAttendance(boolean on, boolean readOnly, LocalDate lastOn, List<com.glassehr.tenant.ModuleGap> gaps)
            implements com.glassehr.tenant.TenantModuleResolver {
        @Override
        public Set<String> enabledModules(String tenantId) {
            return on ? Set.of("home", "hr", "attendance", "payroll") : Set.of("home", "hr", "payroll");
        }

        @Override
        public java.util.Map<String, LocalDate> readOnlyModules(String tenantId) {
            return readOnly ? java.util.Map.of("attendance", lastOn.plusDays(30)) : java.util.Map.of();
        }

        @Override
        public LocalDate lastOnDay(String tenantId, String moduleId) {
            return lastOn;
        }

        @Override
        public List<com.glassehr.tenant.ModuleGap> gaps(String tenantId, String moduleId) {
            return gaps;
        }
    }

    @Test
    void 근태_월중_종료_마지막_달까지_연계하고_다음_달부터_연계_없음() {
        com.glassehr.tenant.EnterCompanyGate companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        LocalDate end = LocalDate.of(2099, 3, 15);
        YearMonth april = YearMonth.of(2099, 4);
        // 종료 예약(아직 켜짐): 종료일이 속한 3월은 연계, 4월부터 연계 없음(미리 그렇게 본다)
        service.setModuleLookup(companies, new EndedAttendance(true, false, end, List.of()));
        assertThat(service.attendanceLinked(ENTER, MONTH)).isTrue();
        assertThat(service.attendanceLinked(ENTER, april)).isFalse();

        // 종료 뒤 읽기 전용 기간: 3월 급여는 3월 근태 마감을 기다린다(마지막 달 마감 → 원장 → 급여 계산)
        service.setModuleLookup(companies, new EndedAttendance(false, true, end, List.of()));
        assertThat(service.attendanceLinked(ENTER, MONTH)).isTrue();
        when(store.lockStage(ENTER, PAY, MONTH, "sys")).thenReturn("INPUT");
        when(store.stage(ENTER, ATT, MONTH)).thenReturn(Optional.of("REVIEW"));
        assertThatThrownBy(() -> service.advance(ENTER, PAY, MONTH, "INPUT", "sys", null))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        when(store.stage(ENTER, ATT, MONTH)).thenReturn(Optional.of("CLOSED"));
        assertThat(service.advance(ENTER, PAY, MONTH, "INPUT", "sys", null)).isEqualTo("CALCULATED");
        // 4월 급여는 근태 마감 없이 계산한다(근태 연계 없음, 엑셀·수기 입력)
        when(store.lockStage(ENTER, PAY, april, "sys")).thenReturn("INPUT");
        assertThat(service.advance(ENTER, PAY, april, "INPUT", "sys", null)).isEqualTo("CALCULATED");

        // 읽기 전용 0일로 마감 못 하고 꺼짐: 3월 급여가 마감을 기다리며 막히지 않는다
        service.setModuleLookup(companies, new EndedAttendance(false, false, end, List.of()));
        when(store.stage(ENTER, ATT, MONTH)).thenReturn(Optional.empty());
        assertThat(service.attendanceLinked(ENTER, MONTH)).isFalse();
    }

    @Test
    void 재구독_전_빈_기간이_덮은_달은_근태_연계_없음() {
        com.glassehr.tenant.EnterCompanyGate companies = mock(com.glassehr.tenant.EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        // 3/16~5/31 비어 있다가 6/1 재구독: 4·5월은 연계 없음, 종료 달(3월)·재구독 달(6월)은 연계
        service.setModuleLookup(companies, new EndedAttendance(true, false, null,
                List.of(new com.glassehr.tenant.ModuleGap(LocalDate.of(2099, 3, 16), LocalDate.of(2099, 5, 31)))));
        assertThat(service.attendanceLinked(ENTER, MONTH)).isTrue();
        assertThat(service.attendanceLinked(ENTER, YearMonth.of(2099, 4))).isFalse();
        assertThat(service.attendanceLinked(ENTER, YearMonth.of(2099, 5))).isFalse();
        assertThat(service.attendanceLinked(ENTER, YearMonth.of(2099, 6))).isTrue();
    }

    @Test
    void 되돌리기는_감사_기록에_사유와_수행자를_남긴다() {
        when(store.lockStage(ENTER, ATT, MONTH, "hr1")).thenReturn("CLOSED");
        when(store.lockStage(ENTER, PAY, MONTH, "hr1")).thenReturn("INPUT");
        service.revert(user(Permission.ATTENDANCE_CLOSE_REVERT), ATT, MONTH, "CLOSED", "  출근 누락 정정  ");
        verify(store).changeStage(ENTER, ATT, MONTH, "REVERT", "CLOSED", "REVIEW", "출근 누락 정정", "hr1", 100L);
    }

    @Test
    void 되돌리기는_별도_권한과_사유가_필요하다() {
        // 진행 권한만으로는 되돌릴 수 없다(설계 5.3).
        assertThatThrownBy(() -> service.revert(user(Permission.ATTENDANCE_CLOSE), ATT, MONTH, "CLOSED", "사유"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.revert(user(Permission.ATTENDANCE_CLOSE_REVERT), ATT, MONTH, "CLOSED", " "))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.revert(user(Permission.ATTENDANCE_CLOSE_REVERT), ATT, MONTH, "CLOSED",
                "가".repeat(WorkPeriodService.REASON_MAX + 1)))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(store, never()).lockStage(anyString(), any(), any(), anyString());
    }

    @Test
    void 지급된_급여_월과_첫_단계는_되돌리지_않는다() {
        when(store.lockStage(ENTER, PAY, MONTH, "hr1")).thenReturn("PAID");
        assertThatThrownBy(() -> service.revert(user(Permission.PAYROLL_CLOSE_REVERT), PAY, MONTH, "PAID", "사유"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        when(store.lockStage(ENTER, ATT, MONTH, "hr1")).thenReturn("OPEN");
        assertThatThrownBy(() -> service.revert(user(Permission.ATTENDANCE_CLOSE_REVERT), ATT, MONTH, "OPEN", "사유"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).changeStage(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 근태_마감은_그_월_급여가_INPUT일_때만_되돌린다() {
        when(store.lockStage(ENTER, ATT, MONTH, "hr1")).thenReturn("CLOSED");
        when(store.lockStage(ENTER, PAY, MONTH, "hr1")).thenReturn("CALCULATED");
        assertThatThrownBy(() -> service.revert(user(Permission.ATTENDANCE_CLOSE_REVERT), ATT, MONTH, "CLOSED", "사유"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).changeStage(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 급여_월은_한_단계만_되돌린다() {
        when(store.lockStage(ENTER, PAY, MONTH, "hr1")).thenReturn("CONFIRMED");
        service.revert(user(Permission.PAYROLL_CLOSE_REVERT), PAY, MONTH, "CONFIRMED", "공제 오류");
        verify(store).changeStage(ENTER, PAY, MONTH, "REVERT", "CONFIRMED", "CALCULATED", "공제 오류", "hr1", 100L);
    }

    @Test
    void 근태만_구독하면_급여_월을_되돌릴_수_없다() {
        service.setModuleLookup(mock(com.glassehr.tenant.EnterCompanyGate.class), t -> Set.of("hr", "attendance"));
        assertThatThrownBy(() -> service.revert(user(Permission.PAYROLL_CLOSE_REVERT), PAY, MONTH, "CONFIRMED", "사유"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.FORBIDDEN));
    }
}
