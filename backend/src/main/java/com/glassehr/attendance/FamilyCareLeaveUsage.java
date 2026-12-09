package com.glassehr.attendance;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 가족돌봄휴직의 합산 한도 검사에 제공하는 결재 중·승인 가족돌봄휴가 사용 일수. */
@Component
public class FamilyCareLeaveUsage {

    private static final String FAMILY_CARE = "FAMILY_CARE";
    private static final Set<LeaveRequest.Status> ACTIVE = Set.of(LeaveRequest.Status.IN_PROGRESS,
            LeaveRequest.Status.APPROVED);

    private final LeaveRequestRepository requests;
    private final LeaveRequestDayRepository days;

    public FamilyCareLeaveUsage(LeaveRequestRepository requests, LeaveRequestDayRepository days) {
        this.requests = requests;
        this.days = days;
    }

    /** 남녀고용평등법 제22조의2 제4항 제3호: 그해 가족돌봄휴가는 가족돌봄휴직 기간에 포함한다. */
    public int activeDaysInYear(String enterCd, long empId, int year) {
        LocalDate from = LocalDate.of(year, 1, 1);
        LocalDate to = LocalDate.of(year, 12, 31);
        List<Long> ids = requests.findByTypeOverlapping(enterCd, empId, FAMILY_CARE, ACTIVE, from, to).stream()
                .map(LeaveRequest::getRequestId).toList();
        if (ids.isEmpty()) {
            return 0;
        }
        return days.findDays(enterCd, ids, from, to).stream().mapToInt(d -> d.getDaysNum() == d.getDaysDen() ? 1 : 0)
                .sum();
    }
}
