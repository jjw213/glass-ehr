package com.glassehr.workperiod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.workperiod.PeriodCorrectionService.Resolution;
import com.glassehr.workperiod.WorkPeriodStore.CorrectionRow;
import java.time.YearMonth;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 마감 후 수정 요청(docs/common-parts-design.md 5.4). 사원·법인은 가짜 값. */
class PeriodCorrectionServiceTest {

    private static final String ENTER = "C001";
    private static final YearMonth MONTH = YearMonth.of(2099, 3);
    private static final WorkPeriodKind ATT = WorkPeriodKind.ATTENDANCE_MONTH;

    private WorkPeriodStore store;
    private WorkPeriodGuard guard;
    private ApprovalService approvals;
    private PeriodCorrectionService service;

    private static AuthUser user(Long empId, Permission... perms) {
        return new AuthUser("T001", ENTER, ENTER, "u" + empId, empId, Set.of("EMPLOYEE"), Set.of(perms), Set.of(),
                "ip");
    }

    private static CorrectionRow row(String status) {
        return new CorrectionRow(9L, ATT, MONTH, 5L, "예시사원", "u5", "출근 누락", status, null, null, null, null,
                null, null);
    }

    @BeforeEach
    void setUp() {
        store = mock(WorkPeriodStore.class);
        guard = mock(WorkPeriodGuard.class);
        approvals = mock(ApprovalService.class);
        service = new PeriodCorrectionService(store, guard, approvals);
    }

    private static HttpStatus status(Throwable e) {
        return ((WorkPeriodException) e).status();
    }

    @Test
    void 마감된_월에만_수정_요청을_내고_결재를_올린다() {
        when(guard.isLocked(ENTER, ATT, MONTH)).thenReturn(false);
        assertThatThrownBy(() -> service.submit(user(5L), ATT, MONTH, "출근 누락"))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).insertCorrection(any(), any(), any(), anyLong(), any(), any());

        when(guard.isLocked(ENTER, ATT, MONTH)).thenReturn(true);
        when(store.insertCorrection(ENTER, ATT, MONTH, 5L, "u5", "출근 누락")).thenReturn(9L);
        when(store.correction(ENTER, 9L)).thenReturn(Optional.of(row("PENDING")));
        assertThat(service.submit(user(5L), ATT, MONTH, " 출근 누락 ").status()).isEqualTo("PENDING");
        verify(approvals).submit(ENTER, PeriodCorrectionService.REQUEST_TYPE, 9L,
                "2099-03 근태 월 마감 후 수정 요청", 5L);
    }

    @Test
    void 내용이_없으면_거부한다() {
        assertThatThrownBy(() -> service.submit(user(5L), ATT, MONTH, "  "))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 승인돼도_자동_반영하지_않고_담당자_목록에_올린다() {
        when(store.decideCorrection(ENTER, 9L, "APPROVED")).thenReturn(1);
        service.onApproved(ENTER, 9L);
        verify(store).decideCorrection(ENTER, 9L, "APPROVED");
        verify(store, never()).changeStage(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 되돌리기로_처리하려면_먼저_마감을_되돌려야_한다() {
        when(store.correction(ENTER, 9L)).thenReturn(Optional.of(row("APPROVED")));
        when(guard.isLocked(ENTER, ATT, MONTH)).thenReturn(true);
        AuthUser hr = user(1L, Permission.ATTENDANCE_CLOSE);
        assertThatThrownBy(() -> service.resolve(hr, 9L, Resolution.REVERT, null))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));

        // 다음 월 소급은 잠긴 채로 처리한다.
        when(store.resolveCorrection(ENTER, 9L, "RETRO", "4월 소급", "u1")).thenReturn(1);
        service.resolve(hr, 9L, Resolution.RETRO, "4월 소급");
        verify(store).resolveCorrection(ENTER, 9L, "RETRO", "4월 소급", "u1");
    }

    @Test
    void 처리는_권한과_승인_상태를_확인하고_다른_법인_요청은_404() {
        when(store.correction(ENTER, 9L)).thenReturn(Optional.of(row("PENDING")));
        assertThatThrownBy(() -> service.resolve(user(1L, Permission.PAYROLL_CLOSE), 9L, Resolution.RETRO, null))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.resolve(user(1L, Permission.ATTENDANCE_CLOSE), 9L, Resolution.RETRO, null))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.CONFLICT));
        when(store.correction(ENTER, 10L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.resolve(user(1L, Permission.ATTENDANCE_CLOSE), 10L, Resolution.RETRO, null))
                .satisfies(e -> assertThat(status(e)).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).resolveCorrection(anyString(), anyLong(), any(), any(), any());
    }
}
