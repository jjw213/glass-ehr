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

/** 승인된 근태 예외 신청의 취소 결재(#286). 사원·날짜는 가짜 값(2099년). */
class ExceptionCancelApprovalHandlerTest {

    private static final Instant NOW = Instant.parse("2099-03-03T01:00:00Z");
    private static final LocalDate DAY = LocalDate.of(2099, 2, 27);
    private static final String ENTER = "C001";

    private AttendanceExceptionRequestRepository requests;
    private AttendanceExceptionCancelRepository cancels;
    private WorkHoursService workHours;
    private WorkPeriodStore periodStore;
    private ExceptionCancelApprovalHandler handler;
    private AttendanceExceptionRequest approved;
    private AttendanceExceptionCancel cancel;

    @BeforeEach
    void setUp() {
        requests = mock(AttendanceExceptionRequestRepository.class);
        cancels = mock(AttendanceExceptionCancelRepository.class);
        workHours = mock(WorkHoursService.class);
        approved = new AttendanceExceptionRequest(ENTER, 5L, DAY, "OUTING", AttendanceExceptionRequest.Kind.OUTING,
                null, 600, 660, "은행", null, DAY.atTime(8, 0));
        ReflectionTestUtils.setField(approved, "requestId", 41L);
        approved.decide(AttendanceExceptionRequest.Status.APPROVED, DAY.atTime(9, 0));
        cancel = new AttendanceExceptionCancel(ENTER, 41L, "외출 안 함", "user5", DAY.atTime(10, 0));
        ReflectionTestUtils.setField(cancel, "cancelId", 7L);
        when(requests.findForUpdate(ENTER, 41L)).thenReturn(Optional.of(approved));
        when(requests.findByEnterCdAndRequestId(ENTER, 41L)).thenReturn(Optional.of(approved));
        when(cancels.findForUpdate(ENTER, 7L)).thenReturn(Optional.of(cancel));
        when(cancels.findByEnterCdAndCancelId(ENTER, 7L)).thenReturn(Optional.of(cancel));
        periodStore = mock(WorkPeriodStore.class);
        when(periodStore.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(periodStore.lockStage(any(), any(), any(), any())).thenReturn("OPEN");
        handler = new ExceptionCancelApprovalHandler(cancels, requests, workHours, new WorkPeriodGuard(periodStore),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    @Test
    void 승인되면_원_신청을_취소하고_그_주_집계를_다시_계산한다() {
        handler.onApproved(ENTER, 7L);
        assertThat(approved.getStatus()).isEqualTo(AttendanceExceptionRequest.Status.CANCELED);
        assertThat(cancel.getStatus()).isEqualTo(AttendanceExceptionCancel.Status.APPROVED);
        InOrder order = inOrder(requests, workHours);
        order.verify(requests).saveAndFlush(approved);
        order.verify(workHours).recalculate(ENTER, 5L, DAY.minusDays(1), DAY, "EXCEPTION-CANCEL-7");
    }

    @Test
    void 근태_월이_마감되면_취소_승인은_409이고_원_신청은_그대로다() {
        when(periodStore.stage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY)))
                .thenReturn(Optional.of("CLOSED"));
        when(periodStore.lockStage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(DAY), "work-period-guard"))
                .thenReturn("CLOSED");
        assertThatThrownBy(() -> handler.onApproved(ENTER, 7L))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(approved.getStatus()).isEqualTo(AttendanceExceptionRequest.Status.APPROVED);
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 반려_회수는_취소_요청_상태만_바꾸고_원_신청은_승인_그대로다() {
        handler.onRejected(ENTER, 7L);
        assertThat(cancel.getStatus()).isEqualTo(AttendanceExceptionCancel.Status.REJECTED);
        assertThat(approved.getStatus()).isEqualTo(AttendanceExceptionRequest.Status.APPROVED);
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
        assertThat(handler.requestType()).isEqualTo("ATTENDANCE_EXCEPTION_CANCEL");
    }

    @Test
    void 결재함_상세는_취소_사유와_원_신청을_보여_준다() {
        ExceptionRequestDtos.CancelView v = handler.requestDetail(ENTER, 7L);
        assertThat(v.reason()).isEqualTo("외출 안 함");
        assertThat(v.request().outingStartMin()).isEqualTo(600);
        assertThat(v.request().kind()).isEqualTo(AttendanceExceptionRequest.Kind.OUTING);
    }
}
