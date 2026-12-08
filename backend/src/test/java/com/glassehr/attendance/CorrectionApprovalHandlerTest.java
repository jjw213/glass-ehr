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

import com.glassehr.approval.ApprovalException;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 결재 결과를 근태 정정에 반영(#32). */
class CorrectionApprovalHandlerTest {

    private static final Instant NOW = Instant.parse("2099-03-03T01:00:00Z"); // 10:00 KST
    private static final LocalDate DAY = LocalDate.of(2099, 2, 27);
    private static final String ENTER = "C001";

    private AttendanceCorrectionRepository corrections;
    private WorkHoursService workHours;
    private CorrectionApprovalHandler handler;
    private AttendanceCorrection pending;

    @BeforeEach
    void setUp() {
        corrections = mock(AttendanceCorrectionRepository.class);
        workHours = mock(WorkHoursService.class);
        pending = new AttendanceCorrection(ENTER, 5L, DAY, null, null, DAY.atTime(9, 0), DAY.atTime(18, 0), "누락",
                AttendanceCorrection.Origin.REQUEST, "user5", DAY.atTime(20, 0));
        ReflectionTestUtils.setField(pending, "correctionId", 77L);
        when(corrections.findForUpdate(ENTER, 77L)).thenReturn(Optional.of(pending));
        periodStore = mock(WorkPeriodStore.class);
        when(periodStore.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(periodStore.lockStage(any(), any(), any(), any())).thenReturn("OPEN");
        handler = new CorrectionApprovalHandler(corrections, workHours, new WorkPeriodGuard(periodStore),
                Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private WorkPeriodStore periodStore;

    private void attendanceStage(YearMonth month, String stage) {
        when(periodStore.stage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, month)).thenReturn(Optional.of(stage));
        when(periodStore.lockStage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, month, "work-period-guard"))
                .thenReturn(stage);
    }

    @Test
    void 근태_월이_마감되면_그_월_정정_승인은_409이고_상태와_집계를_바꾸지_않는다() {
        // #219 설계 5.2: 근태 CLOSED 는 그 월 근무일 대상 신청 승인 잠금.
        attendanceStage(YearMonth.from(DAY), "CLOSED");
        assertThatThrownBy(() -> handler.onApproved(ENTER, 77L))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(pending.getStatus()).isEqualTo(AttendanceCorrection.Status.IN_PROGRESS);
        verify(corrections, never()).saveAndFlush(any());
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());
    }

    @Test
    void 검토_단계에서는_결재_진행_중인_정정을_승인할_수_있다() {
        attendanceStage(YearMonth.from(DAY), "REVIEW");
        handler.onApproved(ENTER, 77L);
        assertThat(pending.getStatus()).isEqualTo(AttendanceCorrection.Status.APPROVED);
    }

    @Test
    void 월_첫날_정정은_앞_월이_마감됐으면_그날부터만_다시_계산한다() {
        LocalDate first = LocalDate.of(2099, 3, 1);
        AttendanceCorrection c = new AttendanceCorrection(ENTER, 5L, first, null, null, first.atTime(9, 0),
                first.atTime(18, 0), "누락", AttendanceCorrection.Origin.REQUEST, "user5", first.atTime(20, 0));
        ReflectionTestUtils.setField(c, "correctionId", 79L);
        when(corrections.findForUpdate(ENTER, 79L)).thenReturn(Optional.of(c));
        attendanceStage(YearMonth.of(2099, 2), "CLOSED");
        handler.onApproved(ENTER, 79L);
        verify(workHours).recalculate(ENTER, 5L, first, first, "CORRECTION-79");
    }

    @Test
    void 승인되면_확정을_먼저_DB에_쓰고_그날_집계를_다시_계산한다() {
        handler.onApproved(ENTER, 77L);
        assertThat(pending.getStatus()).isEqualTo(AttendanceCorrection.Status.APPROVED);
        assertThat(pending.getDecidedAt()).isEqualTo(LocalDateTime.of(2099, 3, 3, 10, 0));
        InOrder order = inOrder(corrections, workHours);
        order.verify(corrections).saveAndFlush(pending);
        order.verify(workHours).recalculate(ENTER, 5L, DAY.minusDays(1), DAY, "CORRECTION-77");
    }

    @Test
    void 반려_회수는_상태만_바꾸고_재계산하지_않는다() {
        handler.onRejected(ENTER, 77L);
        assertThat(pending.getStatus()).isEqualTo(AttendanceCorrection.Status.REJECTED);
        assertThat(pending.getDecidedAt()).isNotNull();
        verify(workHours, never()).recalculate(any(), anyLong(), any(), any(), any());

        AttendanceCorrection other = new AttendanceCorrection(ENTER, 5L, DAY, null, null, DAY.atTime(9, 0),
                DAY.atTime(18, 0), "누락", AttendanceCorrection.Origin.REQUEST, "user5", DAY.atTime(20, 0));
        when(corrections.findForUpdate(ENTER, 78L)).thenReturn(Optional.of(other));
        handler.onWithdrawn(ENTER, 78L);
        assertThat(other.getStatus()).isEqualTo(AttendanceCorrection.Status.WITHDRAWN);
    }

    @Test
    void 이미_처리된_정정은_다시_바꾸지_않는다() {
        handler.onRejected(ENTER, 77L);
        assertThatThrownBy(() -> handler.onApproved(ENTER, 77L)).isInstanceOf(IllegalStateException.class);
        assertThat(pending.getStatus()).isEqualTo(AttendanceCorrection.Status.REJECTED);
    }

    @Test
    void 기준값이_없어_재계산할_수_없으면_승인을_되돌리도록_409() {
        LegalRateException missing = mock(LegalRateException.class);
        when(missing.itemCode()).thenReturn("OVERTIME_RATE");
        when(missing.asOfDate()).thenReturn(DAY);
        when(workHours.recalculate(any(), anyLong(), any(), any(), any())).thenThrow(missing);
        assertThatThrownBy(() -> handler.onApproved(ENTER, 77L))
                .isInstanceOfSatisfying(ApprovalException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 결재_상세에_정정_내용을_보여준다() {
        when(corrections.findByEnterCdAndCorrectionId(ENTER, 77L)).thenReturn(Optional.of(pending));
        assertThat(handler.requestDetail(ENTER, 77L).reason()).isEqualTo("누락");
        assertThat(handler.requestType()).isEqualTo("ATTENDANCE_CORRECTION");
    }
}
