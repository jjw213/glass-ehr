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
}
