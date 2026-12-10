package com.glassehr.workperiod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodScheduleService.RunResult;
import com.glassehr.workperiod.WorkPeriodScheduleService.ScheduleRequest;
import com.glassehr.workperiod.WorkPeriodScheduleService.ScheduleView;
import com.glassehr.workperiod.WorkPeriodStore.ScheduleRow;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 법인별 근태 마감 기간(#220): 검토 시작일·마감일 설정과 기한 자동 진행. 법인·사용자는 가짜 값. */
class WorkPeriodScheduleServiceTest {

    private static final String ENTER = "C001";
    private static final String OTHER = "D001";
    private static final WorkPeriodKind ATT = WorkPeriodKind.ATTENDANCE_MONTH;
    private static final YearMonth NOV = YearMonth.of(2026, 11);

    private WorkPeriodStore store;
    private WorkPeriodService periods;
    private EnterCompanyGate companies;
    private TenantModuleResolver modules;
    private WorkPeriodScheduleService service;

    private static AuthUser user(Permission... perms) {
        return new AuthUser("T001", ENTER, ENTER, "hr1", 100L, Set.of("HR"), Set.of(perms), Set.of(), "ip");
    }

    private static ScheduleRow row(String enterCd, int review, int close) {
        return new ScheduleRow(enterCd, ATT, review, close, true, "hr1", null);
    }

    private static HttpStatus status(Throwable e) {
        return ((WorkPeriodException) e).status();
    }

    @BeforeEach
    void setUp() {
        store = mock(WorkPeriodStore.class);
        periods = mock(WorkPeriodService.class);
        companies = mock(EnterCompanyGate.class);
        modules = mock(TenantModuleResolver.class);
        service = new WorkPeriodScheduleService(store, periods, companies, modules);
        when(companies.allows(any())).thenReturn(true);
        when(companies.tenantOf(ENTER)).thenReturn("T001");
        when(companies.tenantOf(OTHER)).thenReturn("T002");
        when(companies.tenantUsable(any())).thenReturn(true);
        when(modules.enabledModules(any())).thenReturn(Set.of(TenantModules.ATTENDANCE));
        when(store.stage(any(), any(), any())).thenReturn(Optional.empty());
    }

    @Test
    void 일정은_세션_법인에_저장하고_귀속월의_기한은_다음_달_날짜다() {
        when(store.schedule(ENTER, ATT)).thenReturn(Optional.of(row(ENTER, 1, 5)));
        service.save(user(Permission.ATTENDANCE_CLOSE), ATT, new ScheduleRequest(1, 5, null));
        verify(store).saveSchedule(ENTER, ATT, 1, 5, true, "hr1");

        ScheduleView v = service.view(user(Permission.ATTENDANCE_CLOSE), ATT, YearMonth.of(2027, 1));
        assertThat(v.configured()).isTrue();
        assertThat(v.reviewFrom()).isEqualTo(LocalDate.of(2027, 2, 1));
        assertThat(v.closeOn()).isEqualTo(LocalDate.of(2027, 2, 5));
        // 12월 귀속분은 해를 넘겨 다음 해 1월이 기한이다.
        assertThat(service.view(user(Permission.ATTENDANCE_CLOSE), ATT, YearMonth.of(2026, 12)).closeOn())
                .isEqualTo(LocalDate.of(2027, 1, 5));
    }

    @Test
    void 일정이_없으면_담당자가_직접_진행한다() {
        when(store.schedule(ENTER, ATT)).thenReturn(Optional.empty());
        ScheduleView v = service.view(user(Permission.ATTENDANCE_CLOSE_REVERT), ATT, NOV);
        assertThat(v.configured()).isFalse();
        assertThat(v.closeOn()).isNull();
    }

    @Test
    void 날짜는_1에서_28일이고_검토_시작일은_마감일보다_늦을_수_없다() {
        AuthUser hr = user(Permission.ATTENDANCE_CLOSE);
        assertThatThrownBy(() -> service.save(hr, ATT, new ScheduleRequest(0, 5, true)))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.save(hr, ATT, new ScheduleRequest(1, 29, true)))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.save(hr, ATT, new ScheduleRequest(6, 5, true)))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.save(hr, ATT, new ScheduleRequest(null, 5, true)))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(store, never()).saveSchedule(any(), any(), anyInt(), anyInt(), anyBoolean(), anyString());
    }

    @Test
    void 일정은_근태_마감_권한으로_근태_월만_정한다() {
        assertThatThrownBy(() -> service.save(user(Permission.ATTENDANCE_CLOSE_REVERT), ATT,
                new ScheduleRequest(1, 5, true))).satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.save(user(Permission.PAYROLL_CLOSE), WorkPeriodKind.PAYROLL_MONTH,
                new ScheduleRequest(1, 5, true))).satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.view(user(), ATT, NOV))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.FORBIDDEN));
        verify(store, never()).saveSchedule(any(), any(), anyInt(), anyInt(), anyBoolean(), anyString());
    }

    @Test
    void 기한_전에는_진행하지_않는다() {
        when(store.autoSchedules(ATT)).thenReturn(List.of(row(ENTER, 3, 5)));
        RunResult r = service.runDue(LocalDate.of(2026, 12, 2));
        assertThat(r.advanced()).isZero();
        verify(periods, never()).advance(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 근태_모듈_구독이_끝난_고객사의_일정은_진행하지_않는다() {
        when(store.autoSchedules(ATT)).thenReturn(List.of(row(ENTER, 1, 1), row(OTHER, 1, 1)));
        when(modules.enabledModules("T001")).thenReturn(Set.of());
        when(periods.advance(OTHER, ATT, NOV, "OPEN", WorkPeriodScheduleService.ACTOR, null)).thenReturn("REVIEW");

        RunResult r = service.runDue(LocalDate.of(2026, 12, 9));

        assertThat(r.advanced()).isEqualTo(2);
        verify(periods, never()).advance(eq(ENTER), any(), any(), any(), any(), any());
        verify(periods).advance(OTHER, ATT, NOV, "OPEN", WorkPeriodScheduleService.ACTOR, null);
        verify(periods).advance(OTHER, ATT, NOV, "REVIEW", WorkPeriodScheduleService.ACTOR, null);
    }

    @Test
    void 이용할_수_없는_고객사의_일정은_진행하지_않는다() {
        when(store.autoSchedules(ATT)).thenReturn(List.of(row(ENTER, 1, 1), row(OTHER, 1, 1)));
        when(companies.tenantUsable("T001")).thenReturn(false);
        when(periods.advance(OTHER, ATT, NOV, "OPEN", WorkPeriodScheduleService.ACTOR, null)).thenReturn("REVIEW");

        RunResult r = service.runDue(LocalDate.of(2026, 12, 9));

        assertThat(r.advanced()).isEqualTo(2);
        verify(periods, never()).advance(eq(ENTER), any(), any(), any(), any(), any());
        verify(modules, never()).enabledModules("T001");
        verify(periods).advance(OTHER, ATT, NOV, "OPEN", WorkPeriodScheduleService.ACTOR, null);
        verify(periods).advance(OTHER, ATT, NOV, "REVIEW", WorkPeriodScheduleService.ACTOR, null);
    }

    @Test
    void 사용_중지된_법인의_일정은_진행하지_않는다() {
        when(store.autoSchedules(ATT)).thenReturn(List.of(row(ENTER, 1, 1), row(OTHER, 1, 1)));
        when(companies.allows(ENTER)).thenReturn(false);
        when(periods.advance(OTHER, ATT, NOV, "OPEN", WorkPeriodScheduleService.ACTOR, null)).thenReturn("REVIEW");

        RunResult r = service.runDue(LocalDate.of(2026, 12, 9));

        assertThat(r.advanced()).isEqualTo(2);
        verify(companies, never()).tenantOf(ENTER);
        verify(periods, never()).advance(eq(ENTER), any(), any(), any(), any(), any());
        verify(periods).advance(OTHER, ATT, NOV, "OPEN", WorkPeriodScheduleService.ACTOR, null);
        verify(periods).advance(OTHER, ATT, NOV, "REVIEW", WorkPeriodScheduleService.ACTOR, null);
    }

    @Test
    void 검토_시작일에는_지난달을_검토로_마감일에는_마감으로_진행한다() {
        when(store.autoSchedules(ATT)).thenReturn(List.of(row(ENTER, 3, 5)));
        service.runDue(LocalDate.of(2026, 12, 3));
        verify(periods).advance(ENTER, ATT, NOV, "OPEN", WorkPeriodScheduleService.ACTOR, null);
        verify(periods, never()).advance(ENTER, ATT, NOV, "REVIEW", WorkPeriodScheduleService.ACTOR, null);

        when(store.stage(ENTER, ATT, NOV)).thenReturn(Optional.of("REVIEW"));
        service.runDue(LocalDate.of(2026, 12, 5));
        verify(periods).advance(ENTER, ATT, NOV, "REVIEW", WorkPeriodScheduleService.ACTOR, null);
    }

    @Test
    void 배치가_늦게_돌면_검토와_마감을_각각_한_번씩_진행한다() {
        when(store.autoSchedules(ATT)).thenReturn(List.of(row(ENTER, 1, 1)));
        when(periods.advance(ENTER, ATT, NOV, "OPEN", WorkPeriodScheduleService.ACTOR, null)).thenReturn("REVIEW");
        RunResult r = service.runDue(LocalDate.of(2026, 12, 9));
        assertThat(r.advanced()).isEqualTo(2);
        verify(periods).advance(ENTER, ATT, NOV, "REVIEW", WorkPeriodScheduleService.ACTOR, null);
    }

    @Test
    void 이미_마감된_월은_건드리지_않는다() {
        when(store.autoSchedules(ATT)).thenReturn(List.of(row(ENTER, 1, 5)));
        when(store.stage(ENTER, ATT, NOV)).thenReturn(Optional.of("CLOSED"));
        assertThat(service.runDue(LocalDate.of(2026, 12, 20)).advanced()).isZero();
        verify(periods, never()).advance(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 마감이_거부된_법인은_검토에_머물고_다른_법인은_계속_진행한다() {
        when(store.autoSchedules(ATT)).thenReturn(List.of(row(ENTER, 1, 5), row(OTHER, 1, 5)));
        when(store.stage(any(), any(), any())).thenReturn(Optional.of("REVIEW"));
        when(periods.advance(ENTER, ATT, NOV, "REVIEW", WorkPeriodScheduleService.ACTOR, null))
                .thenThrow(WorkPeriodException.conflict("마감 전 처리할 항목이 1건 있어요"));
        RunResult r = service.runDue(LocalDate.of(2026, 12, 5));
        assertThat(r.refused()).isEqualTo(1);
        assertThat(r.advanced()).isEqualTo(1);
        verify(periods).advance(OTHER, ATT, NOV, "REVIEW", WorkPeriodScheduleService.ACTOR, null);
    }
}
