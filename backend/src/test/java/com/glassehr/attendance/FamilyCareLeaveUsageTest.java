package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class FamilyCareLeaveUsageTest {

    @Test
    void 결재중과_승인된_가족돌봄휴가의_해당연도_사용일을_센다() {
        LeaveRequestRepository requests = mock(LeaveRequestRepository.class);
        LeaveRequestDayRepository days = mock(LeaveRequestDayRepository.class);
        LeaveRequest request = mock(LeaveRequest.class);
        when(request.getRequestId()).thenReturn(7L);
        when(requests.findByTypeOverlapping(eq("C001"), eq(5L), eq("FAMILY_CARE"), anyCollection(),
                eq(LocalDate.of(2099, 1, 1)), eq(LocalDate.of(2099, 12, 31)))).thenReturn(List.of(request));
        when(days.findDays("C001", List.of(7L), LocalDate.of(2099, 1, 1), LocalDate.of(2099, 12, 31)))
                .thenReturn(List.of(
                        new LeaveRequestDay("C001", 7L, LocalDate.of(2099, 3, 1), LeaveKind.FULL_DAY, 480, 1, 1),
                        new LeaveRequestDay("C001", 7L, LocalDate.of(2099, 3, 2), LeaveKind.FULL_DAY, 480, 1, 1)));

        assertThat(new FamilyCareLeaveUsage(requests, days).activeDaysInYear("C001", 5L, 2099)).isEqualTo(2);
    }
}
