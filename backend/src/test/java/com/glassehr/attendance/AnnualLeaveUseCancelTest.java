package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 외부 근태 가져오기 되돌리기(#357): 가져온 연차의 사용(USE)을 사용 취소(USE_CANCEL) 행으로 되돌리면 잔여가 원래대로
 * 돌아온다. 원장은 추가만 한다(V079). 날짜·일수는 가짜 값.
 */
class AnnualLeaveUseCancelTest {

    private static final String ENTER = "C001";
    private static final LocalDate LEAVE_DAY = LocalDate.of(2099, 6, 1);

    @Test
    void 가져온_연차를_되돌리면_잔여가_원래대로_돌아온다() {
        AnnualLeaveLedgerMapper ledger = mock(AnnualLeaveLedgerMapper.class);
        LeaveRequestRepository requests = mock(LeaveRequestRepository.class);
        LeaveRequestDayRepository days = mock(LeaveRequestDayRepository.class);
        List<LedgerRow> rows = new ArrayList<>(List.of(new LedgerRow(1L, 5L, "ACCRUAL", "HIRE_DATE", "ANNUAL",
                LocalDate.of(2099, 1, 1), LocalDate.of(2099, 1, 1), 1, 1, LocalDate.of(2098, 1, 1),
                LocalDate.of(2098, 12, 31), LocalDate.of(2099, 12, 31), "test", null, "test", null)));
        when(ledger.findEntries(ENTER, 5L)).thenAnswer(inv -> List.copyOf(rows));
        doAnswer(inv -> rows.add(inv.getArgument(1)) ? 1 : 0).when(ledger).insert(eq(ENTER), any());
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 9L)).thenReturn(List.of(new LeaveRequestDay(
                ENTER, 9L, LEAVE_DAY, WorkHoursCalculator.LeaveKind.FULL_DAY, 480, 1, 1, true)));
        LeaveRequest r = mock(LeaveRequest.class);
        when(r.getEnterCd()).thenReturn(ENTER);
        when(r.getEmpId()).thenReturn(5L);
        when(r.getRequestId()).thenReturn(9L);
        AnnualLeaveUsage usage = new AnnualLeaveUsage(ledger, requests, days);
        LocalDateTime now = LocalDateTime.of(2099, 6, 2, 9, 0);

        assertThat(usage.recordUse(r, now, false).ok()).isTrue();
        assertThat(remainingOk(usage)).as("1일을 다 써서 더 쓸 수 없다").isFalse();

        assertThat(usage.cancelUse(r, now)).isEqualTo(1);
        assertThat(rows).extracting(LedgerRow::entryType).containsExactly("ACCRUAL", "USE", "USE_CANCEL");
        assertThat(remainingOk(usage)).as("되돌리면 1일을 다시 쓸 수 있다").isTrue();
    }

    private static boolean remainingOk(AnnualLeaveUsage usage) {
        return AnnualLeaveAllocator.allocate(usage.ledgerPools(ENTER, 5L),
                List.of(new AnnualLeaveAllocator.Day(LEAVE_DAY, LeaveDays.of(1)))).ok();
    }
}
