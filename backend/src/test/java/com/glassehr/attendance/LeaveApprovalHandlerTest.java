package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalDocRepository;
import com.glassehr.approval.ApprovalDocStep;
import com.glassehr.approval.ApprovalException;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodStore;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/** 휴가 결재 결과 반영(#34). 사원·날짜는 가짜 값(2099년), 연차 일수는 시험 값. */
class LeaveApprovalHandlerTest {

    private static final String ENTER = "C001";
    /** 2099-03-12 09:00 KST */
    private static final Instant NOW = Instant.parse("2099-03-12T00:00:00Z");
    private static final LocalDate MON = LocalDate.of(2099, 3, 9);

    private LeaveRequestRepository requests;
    private LeaveRequestDayRepository days;
    private AnnualLeaveLedgerMapper ledger;
    private ApprovalDocRepository docs;
    private WorkHoursService workHours;
    private LeaveApprovalHandler handler;
    private WorkPeriodStore store;
    private StatutoryLeaveLegalRates statutoryRates;
    private LeaveService leaveService;
    private EmployeeRepository employees;

    @BeforeEach
    void setUp() {
        requests = mock(LeaveRequestRepository.class);
        days = mock(LeaveRequestDayRepository.class);
        ledger = mock(AnnualLeaveLedgerMapper.class);
        docs = mock(ApprovalDocRepository.class);
        workHours = mock(WorkHoursService.class);
        statutoryRates = mock(StatutoryLeaveLegalRates.class);
        leaveService = mock(LeaveService.class);
        employees = mock(EmployeeRepository.class);
        when(employees.findForUpdate(ENTER, 5L)).thenReturn(Optional.of(mock(Employee.class)));
        store = mock(WorkPeriodStore.class);
        when(store.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(store.lockStage(any(), any(), any(), any())).thenReturn("OPEN");
        handler = new LeaveApprovalHandler(requests, days, new AnnualLeaveUsage(ledger, requests, days), employees,
                mock(CommonCodeRepository.class), docs, workHours, new WorkPeriodGuard(store),
                statutoryRates, mock(LeaveGrantService.class), leaveService, Clock.fixed(NOW, ZoneOffset.UTC));
        when(ledger.findEntries(ENTER, 5L)).thenReturn(List.of(new LedgerRow(1L, 5L, "ACCRUAL", "HIRE_DATE", "ANNUAL",
                LocalDate.of(2099, 1, 1), LocalDate.of(2099, 1, 1), 1, 1, LocalDate.of(2098, 1, 1),
                LocalDate.of(2098, 12, 31), LocalDate.of(2099, 12, 31), "test", null, "test", null)));
    }

    @Test
    void 선행_신청이_반려된_뒤_출산전후휴가_승인_시_유급_구간을_다시_배분한다() {
        LeaveRequest current = new LeaveRequest(ENTER, 5L, LeaveService.MATERNITY,
                LeaveRequest.ProcessType.STATUTORY, true, LeaveRequest.Unit.DAY, MON, MON.plusDays(79), 80, 1,
                null, null, "user5", MON.atStartOfDay());
        current.setBirthInfo(new LeaveRequest.BirthInfo(MON.plusDays(20), null, false, false, null));
        ReflectionTestUtils.setField(current, "requestId", 77L);
        when(requests.findForUpdate(ENTER, 77L)).thenReturn(Optional.of(current));
        when(statutoryRates.maternityPaidDays(MON.plusDays(20), false)).thenReturn(60);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq(LeaveService.MATERNITY), any(), any(), any()))
                .thenReturn(List.of(current));
        LeaveRequestDay day50 = new LeaveRequestDay(ENTER, 77L, MON.plusDays(49), LeaveKind.FULL_DAY, 480, 1, 1,
                false);
        LeaveRequestDay day60 = new LeaveRequestDay(ENTER, 77L, MON.plusDays(59), LeaveKind.FULL_DAY, 480, 1, 1,
                false);
        LeaveRequestDay day61 = new LeaveRequestDay(ENTER, 77L, MON.plusDays(60), LeaveKind.FULL_DAY, 480, 1, 1,
                false);
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 77L))
                .thenReturn(List.of(day50, day60, day61));

        handler.onApproved(ENTER, 77L);

        assertThat(day50.isPaid()).isTrue();
        assertThat(day60.isPaid()).isTrue();
        assertThat(day61.isPaid()).isFalse();
    }

    @Test
    void 앞선_출산전후휴가를_승인할_때_후속_구간은_선행_일수에서_제외한다() {
        LeaveRequest current = new LeaveRequest(ENTER, 5L, LeaveService.MATERNITY,
                LeaveRequest.ProcessType.STATUTORY, true, LeaveRequest.Unit.DAY, MON, MON.plusDays(9), 10, 1,
                null, null, "user5", MON.atStartOfDay());
        current.setBirthInfo(new LeaveRequest.BirthInfo(MON.plusDays(20), null, false, false, null));
        ReflectionTestUtils.setField(current, "requestId", 77L);
        LeaveRequest later = new LeaveRequest(ENTER, 5L, LeaveService.MATERNITY,
                LeaveRequest.ProcessType.STATUTORY, true, LeaveRequest.Unit.DAY, MON.plusDays(10), MON.plusDays(89),
                80, 1, null, null, "user5", MON.atStartOfDay());
        later.setBirthInfo(new LeaveRequest.BirthInfo(MON.plusDays(20), null, false, false, null));
        ReflectionTestUtils.setField(later, "requestId", 78L);
        when(requests.findForUpdate(ENTER, 77L)).thenReturn(Optional.of(current));
        when(statutoryRates.maternityPaidDays(MON.plusDays(20), false)).thenReturn(60);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq(LeaveService.MATERNITY), any(), any(), any()))
                .thenReturn(List.of(current, later));
        LeaveRequestDay day10 = new LeaveRequestDay(ENTER, 77L, MON.plusDays(9), LeaveKind.FULL_DAY, 480, 1, 1,
                false);
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 77L)).thenReturn(List.of(day10));

        handler.onApproved(ENTER, 77L);

        assertThat(day10.isPaid()).isTrue();
    }

    private LeaveRequest request(LeaveRequest.ProcessType process, LocalDate from, LocalDate to, long num) {
        LeaveRequest r = new LeaveRequest(ENTER, 5L, "AL", process, true, LeaveRequest.Unit.DAY, from, to, num, 1,
                null, null, "user5", MON.atStartOfDay());
        ReflectionTestUtils.setField(r, "requestId", 77L);
        when(requests.findForUpdate(ENTER, 77L)).thenReturn(Optional.of(r));
        return r;
    }

    @Test
    void 연차_승인은_원장에_USE_행을_쓰고_지난_날을_다시_계산한다() {
        LeaveRequest r = request(LeaveRequest.ProcessType.ANNUAL, MON, MON, 1);
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 77L)).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 77L, MON, LeaveKind.FULL_DAY, 480, 1, 1)));
        handler.onApproved(ENTER, 77L);
        ArgumentCaptor<LedgerRow> row = ArgumentCaptor.forClass(LedgerRow.class);
        verify(ledger).insert(eq(ENTER), row.capture());
        assertThat(row.getValue().entryType()).isEqualTo("USE");
        assertThat(row.getValue().grantDate()).isEqualTo(LocalDate.of(2099, 1, 1));
        assertThat(row.getValue().entryDate()).isEqualTo(MON);
        assertThat(row.getValue().createdBy()).isEqualTo("LEAVE-77");
        assertThat(r.getStatus()).isEqualTo(LeaveRequest.Status.APPROVED);
        verify(leaveService).checkConsecutive(r);
        verify(workHours).recalculate(ENTER, 5L, MON.minusDays(1), MON, "LEAVE-77");
    }

    @Test
    void 장기_법정휴가의_지난_기간은_93일씩_나누어_다시_계산한다() {
        LocalDate from = LocalDate.of(2098, 11, 1);
        request(LeaveRequest.ProcessType.STATUTORY, from, MON, 132);

        handler.onApproved(ENTER, 77L);

        verify(workHours).recalculate(ENTER, 5L, from.minusDays(1), LocalDate.of(2099, 1, 31), "LEAVE-77");
        verify(workHours).recalculate(ENTER, 5L, LocalDate.of(2099, 2, 1), MON, "LEAVE-77");
    }

    @Test
    void 연차가_모자라면_승인을_409로_되돌린다() {
        LeaveRequest r = request(LeaveRequest.ProcessType.ANNUAL, MON.plusDays(7), MON.plusDays(8), 2);
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 77L)).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 77L, MON.plusDays(7), LeaveKind.FULL_DAY, 480, 1, 1),
                new LeaveRequestDay(ENTER, 77L, MON.plusDays(8), LeaveKind.FULL_DAY, 480, 1, 1)));
        assertThatThrownBy(() -> handler.onApproved(ENTER, 77L)).isInstanceOf(ApprovalException.class);
        verify(ledger, never()).insert(anyString(), any());
        assertThat(r.getStatus()).isEqualTo(LeaveRequest.Status.IN_PROGRESS);
    }

    @Test
    void 나중_신청을_먼저_승인해도_앞선_신청이_예약한_발생분을_보존한다() {
        LeaveRequest current = request(LeaveRequest.ProcessType.ANNUAL, MON, MON, 1);
        LeaveRequest earlier = new LeaveRequest(ENTER, 5L, "AL", LeaveRequest.ProcessType.ANNUAL, true,
                LeaveRequest.Unit.DAY, LocalDate.of(2099, 2, 3), LocalDate.of(2099, 2, 3), 1, 1,
                null, null, "user5", LocalDate.of(2099, 2, 1).atStartOfDay());
        ReflectionTestUtils.setField(earlier, "requestId", 76L);
        when(requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(ENTER, 5L,
                LeaveRequest.ProcessType.ANNUAL, LeaveRequest.Status.IN_PROGRESS)).thenReturn(List.of(earlier, current));
        when(ledger.findEntries(ENTER, 5L)).thenReturn(List.of(
                new LedgerRow(1L, 5L, "ACCRUAL", "HIRE_DATE", "MONTHLY_FIRST_YEAR",
                        LocalDate.of(2099, 1, 1), LocalDate.of(2099, 1, 1), 1, 1, LocalDate.of(2098, 1, 1),
                        LocalDate.of(2098, 12, 31), LocalDate.of(2099, 12, 31), "test", null, "test", null),
                new LedgerRow(2L, 5L, "ACCRUAL", "HIRE_DATE", "MONTHLY_FIRST_YEAR",
                        LocalDate.of(2099, 3, 1), LocalDate.of(2099, 3, 1), 1, 1, LocalDate.of(2098, 1, 1),
                        LocalDate.of(2098, 12, 31), LocalDate.of(2099, 12, 31), "test", null, "test", null)));
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 76L)).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 76L, LocalDate.of(2099, 2, 3), LeaveKind.FULL_DAY, 480, 1, 1)));
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 77L)).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 77L, MON, LeaveKind.FULL_DAY, 480, 1, 1)));

        handler.onApproved(ENTER, 77L);

        ArgumentCaptor<LedgerRow> row = ArgumentCaptor.forClass(LedgerRow.class);
        verify(ledger).insert(eq(ENTER), row.capture());
        assertThat(row.getValue().grantDate()).isEqualTo(LocalDate.of(2099, 3, 1));
    }

    @Test
    void 앞으로의_약정휴가_승인은_원장과_집계를_건드리지_않는다() {
        LeaveRequest r = request(LeaveRequest.ProcessType.COMPANY, MON.plusDays(7), MON.plusDays(7), 1);
        handler.onApproved(ENTER, 77L);
        verify(ledger, never()).insert(anyString(), any());
        verify(workHours, never()).recalculate(anyString(), anyLong(), any(), any(), anyString());
        assertThat(r.getStatus()).isEqualTo(LeaveRequest.Status.APPROVED);
    }

    @Test
    void 미래_휴가도_근태_월이_마감되면_승인하지_않는다() {
        when(store.lockStage(eq(ENTER), eq(WorkPeriodKind.ATTENDANCE_MONTH), eq(YearMonth.of(2099, 4)), any()))
                .thenReturn("CLOSED");
        LeaveRequest r = request(LeaveRequest.ProcessType.ANNUAL, LocalDate.of(2099, 3, 31),
                LocalDate.of(2099, 4, 1), 2);
        assertThatThrownBy(() -> handler.onApproved(ENTER, 77L)).isInstanceOf(WorkPeriodException.class);
        verify(ledger, never()).insert(anyString(), any());
        verify(workHours, never()).recalculate(anyString(), anyLong(), any(), any(), anyString());
        assertThat(r.getStatus()).isEqualTo(LeaveRequest.Status.IN_PROGRESS);
    }

    @Test
    void 반려는_결재_반려_의견을_사유로_남긴다_시기변경권_기록() {
        LeaveRequest r = request(LeaveRequest.ProcessType.ANNUAL, MON.plusDays(7), MON.plusDays(7), 1);
        ApprovalDocStep step = mock(ApprovalDocStep.class);
        when(step.getStepStatus()).thenReturn(ApprovalDocStep.Status.REJECTED);
        when(step.getStepComment()).thenReturn("결산 기간이라 다음 주로 바꿔 주세요");
        ApprovalDoc doc = mock(ApprovalDoc.class);
        when(doc.getSteps()).thenReturn(List.of(step));
        when(docs.findByEnterCdAndRequestTypeAndRequestRef(ENTER, LeaveApprovalHandler.REQUEST_TYPE, 77L))
                .thenReturn(Optional.of(doc));
        handler.onRejected(ENTER, 77L);
        assertThat(r.getStatus()).isEqualTo(LeaveRequest.Status.REJECTED);
        assertThat(r.getRejectReason()).isEqualTo("결산 기간이라 다음 주로 바꿔 주세요");
        verify(leaveService).checkConsecutiveAfterRemoval(r);
    }

    @Test
    void 반려_사유가_없으면_반려하지_않는다() {
        LeaveRequest r = request(LeaveRequest.ProcessType.ANNUAL, MON.plusDays(7), MON.plusDays(7), 1);
        when(docs.findByEnterCdAndRequestTypeAndRequestRef(ENTER, LeaveApprovalHandler.REQUEST_TYPE, 77L))
                .thenReturn(Optional.empty());
        assertThatThrownBy(() -> handler.onRejected(ENTER, 77L)).isInstanceOf(ApprovalException.class);
        assertThat(r.getStatus()).isEqualTo(LeaveRequest.Status.IN_PROGRESS);
        handler.onWithdrawn(ENTER, 77L);
        assertThat(r.getStatus()).isEqualTo(LeaveRequest.Status.WITHDRAWN);
        verify(leaveService).checkConsecutiveAfterRemoval(r);
    }

    @Test
    void 승인할_때_최소_연속_사용_일수를_다시_검사한다() {
        LeaveRequest r = request(LeaveRequest.ProcessType.COMPANY, MON, MON, 1);
        org.mockito.Mockito.doThrow(AttendanceException.badRequest("2일 이상 이어서 써야 해요"))
                .when(leaveService).checkConsecutive(r);

        assertThatThrownBy(() -> handler.onApproved(ENTER, 77L))
                .isInstanceOf(ApprovalException.class)
                .hasMessageContaining("2일 이상");
        assertThat(r.getStatus()).isEqualTo(LeaveRequest.Status.IN_PROGRESS);
        verify(employees).findForUpdate(ENTER, 5L);
    }

    @Test
    void 승인은_근태_월_행을_사원_행보다_먼저_잠근다() {
        // 신청이 근태 월 → 사원 순서로 잠그므로 승인도 같은 순서를 지켜 교착 상태를 막는다.
        LeaveRequest r = request(LeaveRequest.ProcessType.COMPANY, MON, MON, 1);

        handler.onApproved(ENTER, 77L);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(requests, store, employees, leaveService);
        order.verify(requests).findForUpdate(ENTER, 77L);
        order.verify(store).lockStage(eq(ENTER), eq(WorkPeriodKind.ATTENDANCE_MONTH),
                eq(YearMonth.from(MON)), any());
        order.verify(employees).findForUpdate(ENTER, 5L);
        order.verify(leaveService).checkConsecutive(r);
    }

    @Test
    void 반려_회수는_사원_행을_잠근_뒤_연속_사용_일수를_다시_검사한다() {
        // 같은 사원의 양끝 신청을 동시에 회수해 가운데 1일만 남는 경쟁을 막으려면 재검증 전에 사원 단위로 줄 세운다.
        LeaveRequest r = request(LeaveRequest.ProcessType.COMPANY, MON, MON, 1);
        handler.onWithdrawn(ENTER, 77L);
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(requests, employees, leaveService);
        order.verify(requests).findForUpdate(ENTER, 77L);
        order.verify(employees).findForUpdate(ENTER, 5L);
        order.verify(leaveService).checkConsecutiveAfterRemoval(r);
    }
}
