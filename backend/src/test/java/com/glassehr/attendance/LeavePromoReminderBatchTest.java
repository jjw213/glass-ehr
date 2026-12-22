package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApproverResolver;
import com.glassehr.attendance.AnnualLeavePromotionMapper.DesignatedRow;
import com.glassehr.attendance.AttendanceRecordPolicyService.Applied;
import com.glassehr.attendance.AttendanceRecordPolicyService.RecordMode;
import com.glassehr.attendance.AttendanceRecordPolicyService.VersionView;
import com.glassehr.auth.AuthUser;
import com.glassehr.message.MessageRepository;
import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

/** 간주 모드 사원 지정일 전날·당일 안내(#291). */
class LeavePromoReminderBatchTest {

    private static final String ENTER = "GLS";
    private static final LocalDate DAY = LocalDate.of(2026, 12, 23);
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 22, 18, 0);

    private AnnualLeavePromotionMapper promotions;
    private AttendanceRecordPolicyService policies;
    private MessageRepository messages;
    private LeavePromoRefusalRepository refusals;
    private ApproverResolver.Directory directory;
    private final EnterCompanyRepository enters = mock(EnterCompanyRepository.class);
    private final PlatformTransactionManager manager = mock(PlatformTransactionManager.class);
    private LeavePromoReminderBatch batch;

    @BeforeEach
    void setUp() {
        promotions = mock(AnnualLeavePromotionMapper.class);
        policies = mock(AttendanceRecordPolicyService.class);
        messages = mock(MessageRepository.class);
        refusals = mock(LeavePromoRefusalRepository.class);
        directory = mock(ApproverResolver.Directory.class);
        batch = new LeavePromoReminderBatch(enters, promotions, policies, messages,
                refusals, directory, manager, Clock.fixed(NOW.atZone(PunchDtos.SEOUL).toInstant(), PunchDtos.SEOUL));
        when(promotions.findDesignated(ENTER, null, DAY))
                .thenReturn(List.of(new DesignatedRow(1L, 77L), new DesignatedRow(2L, 78L)));
        mode(1L, RecordMode.SCHEDULE);
        mode(2L, RecordMode.PUNCH);
        when(directory.activeWithRole(ENTER, AuthUser.ROLE_HR)).thenReturn(Set.of(90L));
        when(messages.findOrCreateDirectThread(eq(ENTER), anyLong(), anyLong())).thenReturn(500L);
    }

    @Test
    void 전날_예약_발송이_실패하면_대화방_생성도_롤백한다() {
        EnterCompany company = mock(EnterCompany.class);
        when(company.getEnterCd()).thenReturn(ENTER);
        when(enters.findByActiveTrueOrderByEnterCdAsc()).thenReturn(List.of(company));
        TransactionStatus status = mock(TransactionStatus.class);
        when(manager.getTransaction(any())).thenReturn(status);
        when(messages.insertSystemMessage(ENTER, 500L, 90L, LeavePromoReminderBatch.text(DAY, true), NOW,
                LeavePromoReminderBatch.MSG_KIND, 77L)).thenThrow(new IllegalStateException());

        batch.eve();

        var order = org.mockito.Mockito.inOrder(manager, messages);
        order.verify(manager).getTransaction(any());
        order.verify(messages).findOrCreateDirectThread(ENTER, 1L, 90L);
        order.verify(manager).rollback(status);
        verify(manager, never()).commit(any());
    }

    private void mode(long empId, RecordMode m) {
        VersionView v = mock(VersionView.class);
        when(v.recordMode()).thenReturn(m);
        when(policies.resolve(ENTER, empId, DAY)).thenReturn(new Applied(empId, DAY, 1L, false, v));
    }

    @Test
    void 간주_모드_사원에게만_전날_안내를_보낸다() {
        assertThat(batch.remind(ENTER, DAY, true, NOW)).isEqualTo(1);
        verify(messages).findOrCreateDirectThread(ENTER, 1L, 90L);
        verify(messages).insertSystemMessage(ENTER, 500L, 90L, LeavePromoReminderBatch.text(DAY, true), NOW,
                LeavePromoReminderBatch.MSG_KIND, 77L);
        verify(messages, never()).findOrCreateDirectThread(ENTER, 2L, 90L);
        assertThat(LeavePromoReminderBatch.text(DAY, true)).contains("내일(2026-12-23)", "근로를 제공받지 않으니");
        assertThat(LeavePromoReminderBatch.text(DAY, false)).contains("오늘(2026-12-23)");
    }

    @Test
    void 이미_보낸_안내는_다시_보내지_않는다() {
        when(refusals.reminderSent(eq(ENTER), eq(500L), eq(LeavePromoReminderBatch.MSG_KIND), eq(77L), anyString()))
                .thenReturn(true);
        assertThat(batch.remind(ENTER, DAY, false, NOW)).isZero();
        verify(messages, never()).insertSystemMessage(anyString(), anyLong(), anyLong(), anyString(), any(),
                anyString(), anyLong());
    }

    @Test
    void 지정일이_없으면_아무것도_보내지_않는다() {
        when(promotions.findDesignated(ENTER, null, DAY)).thenReturn(List.of());
        assertThat(batch.remind(ENTER, DAY, true, NOW)).isZero();
        verify(messages, never()).findOrCreateDirectThread(anyString(), anyLong(), anyLong());
    }
}
