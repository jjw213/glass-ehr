package com.glassehr.attendance;

import com.glassehr.attendance.WorkHoursCalculator.Leave;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 승인된 휴가 신청(#34)을 근로시간 집계(#29)·일별 판정(#114)에 넘긴다. 휴가일 행(소정근로일만)의 휴가 종류(종일·반차)·
 * 휴가 분·유급 여부. 결재 중·반려·회수는 넣지 않는다. 신청 서비스(→ 집계 서비스)에 의존하지 않는다(순환 방지).
 */
@Component
public class LeaveRequestLeaveProvider implements ApprovedLeaveProvider {

    private final LeaveRequestRepository requests;
    private final LeaveRequestDayRepository days;

    public LeaveRequestLeaveProvider(LeaveRequestRepository requests, LeaveRequestDayRepository days) {
        this.requests = requests;
        this.days = days;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<LocalDate, Leave> approvedLeaves(String enterCd, long empId, LocalDate from, LocalDate to) {
        List<LeaveRequest> approved = requests.findOverlapping(enterCd, List.of(empId),
                Set.of(LeaveRequest.Status.APPROVED), from, to);
        if (approved.isEmpty()) {
            return Map.of();
        }
        Map<Long, LeaveRequest> byId = approved.stream()
                .collect(Collectors.toMap(LeaveRequest::getRequestId, Function.identity()));
        Map<LocalDate, Leave> result = new HashMap<>();
        for (LeaveRequestDay d : days.findDays(enterCd, byId.keySet(), from, to)) {
            Leave leave = new Leave(d.getLeaveKind(), d.getLeaveMinutes(), d.isPaid()); // 그날 유급 여부(V082, 법정휴가는 날마다 다름)
            // 같은 날 결재 중·승인 휴가는 신청 때 하나만 받는다(LeaveService, 사원 행 잠금).
            result.putIfAbsent(d.getLeaveDate(), leave);
        }
        return Map.copyOf(result);
    }
}
