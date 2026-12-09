package com.glassehr.attendance;

import java.time.LocalDate;
import java.util.Map;

/**
 * 승인된 휴가가 없는 구현. 휴가 신청(#34)의 {@link LeaveRequestLeaveProvider}가 실제 구현이고,
 * 이 클래스는 휴가 입력이 필요 없는 단위 테스트에서만 쓴다(빈으로 등록하지 않는다).
 */
public class NoApprovedLeaveProvider implements ApprovedLeaveProvider {

    @Override
    public Map<LocalDate, WorkHoursCalculator.Leave> approvedLeaves(String enterCd, long empId, LocalDate from,
            LocalDate to) {
        return Map.of();
    }
}
