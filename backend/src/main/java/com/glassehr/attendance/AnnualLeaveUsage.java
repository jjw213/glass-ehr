package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveAllocator.Day;
import com.glassehr.attendance.AnnualLeaveAllocator.Pool;
import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 연차 원장(#33)과 휴가 신청(#34)을 잇는다. 신청 서비스와 결재 핸들러가 함께 쓴다(결재 서비스에 의존하지 않는다 — 순환 방지).
 * 호출하는 쪽이 사원 행을 잠근 상태여야 한다.
 */
@Component
public class AnnualLeaveUsage {

    /** USE 행 근거. 근로기준법 제60조 제5항: 근로자가 청구한 시기에 주어야 한다. */
    static final String USE_BASIS = "근로기준법 제60조 제5항";

    private final AnnualLeaveLedgerMapper ledger;
    private final LeaveRequestRepository requests;
    private final LeaveRequestDayRepository days;

    public AnnualLeaveUsage(AnnualLeaveLedgerMapper ledger, LeaveRequestRepository requests,
            LeaveRequestDayRepository days) {
        this.ledger = ledger;
        this.requests = requests;
        this.days = days;
    }

    /** 원장 기준 발생분(사용·소멸 반영). */
    List<Pool> ledgerPools(String enterCd, long empId) {
        return AnnualLeaveAllocator.pools(ledger.findEntries(enterCd, empId));
    }

    /** 원장 기준 발생분에서 결재 중 연차 신청(신청 순)이 잡아 둔 일수까지 뺀 것. 결과는 pending 에 더한다. */
    List<Pool> poolsAfterPending(String enterCd, long empId) {
        List<Pool> pools = ledgerPools(enterCd, empId);
        for (LeaveRequest r : requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(enterCd, empId,
                LeaveRequest.ProcessType.ANNUAL, LeaveRequest.Status.IN_PROGRESS)) {
            // 결재 중 신청이 그 사이 소멸 등으로 모자라도 잡을 수 있는 만큼만 잡는다(승인할 때 다시 확인한다).
            AnnualLeaveAllocator.allocate(pools, daysOf(enterCd, r.getRequestId()));
        }
        return pools;
    }

    List<Day> daysOf(String enterCd, long requestId) {
        return days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(enterCd, requestId).stream()
                .map(d -> new Day(d.getLeaveDate(), new LeaveDays(d.getDaysNum(), d.getDaysDen())))
                .toList();
    }

    /**
     * 승인된 연차 신청의 휴가일을 원장 발생분에 나눠 USE 행으로 남긴다. 모자라면 아무것도 쓰지 않고 결과를 돌려준다.
     */
    AnnualLeaveAllocator.Result recordUse(LeaveRequest r, LocalDateTime now) {
        return recordUse(r, now, false);
    }

    /**
     * allowShort 가 true 면 모자라도 담을 수 있는 만큼은 USE 행으로 남긴다(외부 근태 가져오기의 '경고 후 확정 허용', #357).
     */
    AnnualLeaveAllocator.Result recordUse(LeaveRequest r, LocalDateTime now, boolean allowShort) {
        String enterCd = r.getEnterCd();
        List<Pool> pools = ledgerPools(enterCd, r.getEmpId());
        AnnualLeaveAllocator.Result result = null;
        for (LeaveRequest pending : requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(enterCd,
                r.getEmpId(), LeaveRequest.ProcessType.ANNUAL, LeaveRequest.Status.IN_PROGRESS)) {
            AnnualLeaveAllocator.Result allocated = AnnualLeaveAllocator.allocate(pools,
                    daysOf(enterCd, pending.getRequestId()));
            if (pending.getRequestId().equals(r.getRequestId())) {
                result = allocated;
                break;
            }
        }
        // 승인 트랜잭션에서는 현재 신청이 결재 중 목록에 포함된다. 단위 테스트나 상태 변경 순서가 다른 호출도 안전하게 처리한다.
        if (result == null) {
            result = AnnualLeaveAllocator.allocate(pools, daysOf(enterCd, r.getRequestId()));
        }
        if (!result.ok() && !allowShort) {
            return result;
        }
        for (AnnualLeaveAllocator.Use u : result.uses()) {
            Pool p = u.pool();
            ledger.insert(enterCd, new LedgerRow(null, r.getEmpId(), "USE", p.leaveBasis, p.accrualKind, p.grantDate,
                    u.date(), u.days().numerator(), u.days().denominator(), null, null, null, USE_BASIS, null,
                    "LEAVE-" + r.getRequestId(), now));
        }
        return result;
    }

    /**
     * 가져온 휴가를 되돌릴 때(#357) 그 신청의 USE 행마다 같은 발생분·일수의 사용 취소(USE_CANCEL) 행을 더한다.
     * 원장은 추가만 한다(V079). 호출 측이 사원 행을 잠근다. 더한 행 수.
     */
    /**
     * 확정 전 잔여 검사(#357): 다시 가져오면 되돌릴 신청 r 의 USE 행을 같은 발생분 잔여에 돌려놓는다({@link #cancelUse}와
     * 같은 행을 쓴다). 원장은 바꾸지 않는다.
     */
    void restoreUse(LeaveRequest r, List<Pool> pools) {
        String by = "LEAVE-" + r.getRequestId();
        for (LedgerRow u : ledger.findEntries(r.getEnterCd(), r.getEmpId())) {
            if ("USE".equals(u.entryType()) && by.equals(u.createdBy())) {
                for (Pool p : pools) {
                    if (p.accrualKind.equals(u.accrualKind()) && p.grantDate.equals(u.grantDate())) {
                        p.remaining = p.remaining.plus(new LeaveDays(u.daysNum(), u.daysDen()));
                        break;
                    }
                }
            }
        }
    }

    int cancelUse(LeaveRequest r, LocalDateTime now) {
        String by = "LEAVE-" + r.getRequestId();
        int n = 0;
        for (LedgerRow u : ledger.findEntries(r.getEnterCd(), r.getEmpId())) {
            if ("USE".equals(u.entryType()) && by.equals(u.createdBy())) {
                ledger.insert(r.getEnterCd(), new LedgerRow(null, r.getEmpId(), "USE_CANCEL", u.leaveBasis(),
                        u.accrualKind(), u.grantDate(), u.entryDate(), u.daysNum(), u.daysDen(), null, null, null,
                        USE_BASIS, "가져온 휴가 되돌리기", by, now));
                n++;
            }
        }
        return n;
    }
}
