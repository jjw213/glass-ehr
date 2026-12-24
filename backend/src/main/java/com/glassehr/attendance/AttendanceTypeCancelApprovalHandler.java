package com.glassehr.attendance;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.attendance.AttendanceTypeRequestDtos.CancelView;
import com.glassehr.attendance.AttendanceTypeRequestDtos.TypeRequestView;
import com.glassehr.workperiod.WorkPeriodGuard;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 승인된 근태 구분 신청(#374)의 취소 결재 결과를 반영한다. 승인되면 원 신청을 CANCELED 로 바꾸고 그 기간 집계를 다시
 * 계산해 원래대로 돌린다. 근태 월이 마감됐거나 재계산이 실패하면 예외로 승인을 되돌린다. 반려·회수는 취소 요청 상태만 바꾼다.
 */
@Component
public class AttendanceTypeCancelApprovalHandler implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "ATTENDANCE_TYPE_CANCEL";

    private final AttendanceTypeCancelRepository cancels;
    private final AttendanceTypeRequestRepository requests;
    private final WorkHoursService workHours;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public AttendanceTypeCancelApprovalHandler(AttendanceTypeCancelRepository cancels,
            AttendanceTypeRequestRepository requests, WorkHoursService workHours, WorkPeriodGuard periods) {
        this(cancels, requests, workHours, periods, Clock.system(PunchDtos.SEOUL));
    }

    AttendanceTypeCancelApprovalHandler(AttendanceTypeCancelRepository cancels,
            AttendanceTypeRequestRepository requests, WorkHoursService workHours, WorkPeriodGuard periods,
            Clock clock) {
        this.cancels = cancels;
        this.requests = requests;
        this.workHours = workHours;
        this.periods = periods;
        this.clock = clock;
    }

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    /** 근태 모듈 결재(#287). */
    @Override
    public String module() {
        return com.glassehr.tenant.TenantModules.ATTENDANCE;
    }

    @Override
    public String label() {
        return "근태 구분 취소";
    }

    @Override
    public CancelView requestDetail(String enterCd, long requestRef) {
        AttendanceTypeCancel c = cancels.findByEnterCdAndCancelId(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("근태 구분 취소 요청이 없어요: " + requestRef));
        AttendanceTypeRequest r = requests.findByEnterCdAndRequestId(enterCd, c.getRequestId())
                .orElseThrow(() -> new IllegalStateException("근태 구분 신청이 없어요: " + c.getRequestId()));
        return new CancelView(c.getCancelId(), c.getReason(), c.getStatus(), c.getRequestedBy(), c.getRequestedAt(),
                c.getDecidedAt(), TypeRequestView.of(r, null, null));
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        AttendanceTypeCancel c = lock(enterCd, requestRef);
        AttendanceTypeRequest r = requests.findForUpdate(enterCd, c.getRequestId())
                .orElseThrow(() -> new IllegalStateException("근태 구분 신청이 없어요: " + c.getRequestId()));
        LocalDate from = AttendanceTypeApprovalHandler.lockRange(periods, enterCd, r.getFromDate(), r.getToDate());
        LocalDateTime now = now();
        c.decide(AttendanceTypeCancel.Status.APPROVED, now);
        r.cancel(now);
        // 집계가 취소 상태를 보도록 먼저 DB에 쓴다.
        requests.saveAndFlush(r);
        cancels.saveAndFlush(c);
        AttendanceTypeApprovalHandler.recalculate(workHours, enterCd, r, from, "TYPE-CANCEL-" + c.getCancelId());
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceTypeCancel.Status.REJECTED, now());
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceTypeCancel.Status.WITHDRAWN, now());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    private AttendanceTypeCancel lock(String enterCd, long id) {
        return cancels.findForUpdate(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("근태 구분 취소 요청이 없어요: " + id));
    }
}
