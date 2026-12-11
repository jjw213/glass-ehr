package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 결재 결과를 근태 예외 신청에 반영(#285). */
class ExceptionApprovalHandlerTest {

    private static final Instant NOW = Instant.parse("2099-03-03T01:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2099, 2, 27);
    private static final String ENTER = "C001";

    private AttendanceExceptionRequestRepository requests;
    private WorkHoursService workHours;
    private WorkPeriodStore periodStore;
    private ExceptionApprovalHandler handler;
    private AttendanceExceptionRequest pending;

    @BeforeEach
    void setUp() {
        requests = mock(AttendanceExceptionRequestRepository.class);
        workHours = mock(WorkHoursService.class);
        pending = new AttendanceExceptionRequest(ENTER, 5L, DAY, AttendanceExceptionRequest.Kind.ABSENT, null,
                "개인 사정", DAY.atTime(8, 0));
        ReflectionTestUtils.setField(pending, "requestId", 41L);
        when(requests.findForUpdate(ENTER, 41L)).thenReturn(Optional.of(pending));
        periodStore = mock(WorkPeriodStore.class);
        when(periodStore.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(periodStore.lockStage(any(), any(), any(), any())).thenReturn("OPEN");
        handler = new ExceptionApprovalHandler(requests, workHours, new WorkPeriodGuard(periodStore),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void 승인되면_상태를_먼저_DB에_쓰고_그_주_집계를_다시_계산한다() {
        handler.onApproved(ENTER, 41L);
        assertThat(pending.getStatus()).isEqualTo(AttendanceExceptionRequest.Status.APPROVED);
        InOrder order = inOrder(requests, workHours);
        order.verify(requests).saveAndFlush(pending);
        order.verify(workHours).recalculate(ENTER, 5L, DAY.minusDays(1), DAY, "EXCEPTION-41");
    }

    @Test
    void 근태_월이_마감되면_승인은_409이고_다시_계산하지_않는다() {
        when(periodStore.stage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY)))
                .thenReturn(Optional.of("CLOSED"));
        when(periodStore.lockStage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY), "work-period-guard"))
                .thenReturn("CLOSED");
        assertThatThrownBy(() -> handler.onApproved(ENTER, 41L))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(pending.getStatus()).isEqualTo(AttendanceExceptionRequest.Status.IN_PROGRESS);
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 반려_회수는_상태만_바꾼다() {
        handler.onRejected(ENTER, 41L);
        assertThat(pending.getStatus()).isEqualTo(AttendanceExceptionRequest.Status.REJECTED);
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
        assertThat(handler.requestType()).isEqualTo("ATTENDANCE_EXCEPTION");
    }
}
