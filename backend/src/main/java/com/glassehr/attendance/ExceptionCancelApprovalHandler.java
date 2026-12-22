package com.glassehr.attendance;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.approval.ApprovalException;
import com.glassehr.attendance.ExceptionRequestDtos.CancelView;
import com.glassehr.attendance.ExceptionRequestDtos.ExceptionView;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.workperiod.WorkPeriodGuard;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 승인된 근태 예외 신청의 취소 결재(#286) 결과를 반영한다. 결재 처리와 같은 트랜잭션에서 돈다. 승인되면 원 신청을
 * CANCELED 로 바꾸고 그 근무일이 든 주의 일별 집계를 다시 계산해 예외를 실적에서 뺀다. 근태 월이 마감됐거나 재계산이
 * 실패하면 예외로 승인을 되돌린다({@link ExceptionApprovalHandler}와 같다). 반려·회수는 취소 요청 상태만 바꾼다.
 */
@Component
public class ExceptionCancelApprovalHandler implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "ATTENDANCE_EXCEPTION_CANCEL";

    private final AttendanceExceptionCancelRepository cancels;
    private final AttendanceExceptionRequestRepository requests;
    private final WorkHoursService workHours;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public ExceptionCancelApprovalHandler(AttendanceExceptionCancelRepository cancels,
            AttendanceExceptionRequestRepository requests, WorkHoursService workHours, WorkPeriodGuard periods) {
        this(cancels, requests, workHours, periods, Clock.system(PunchDtos.SEOUL));
    }

    ExceptionCancelApprovalHandler(AttendanceExceptionCancelRepository cancels,
            AttendanceExceptionRequestRepository requests, WorkHoursService workHours, WorkPeriodGuard periods,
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
        return "근태 예외 취소";
    }

    @Override
    public CancelView requestDetail(String enterCd, long requestRef) {
        AttendanceExceptionCancel c = cancels.findByEnterCdAndCancelId(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("근태 예외 취소 요청이 없어요: " + requestRef));
        AttendanceExceptionRequest r = requests.findByEnterCdAndRequestId(enterCd, c.getRequestId())
                .orElseThrow(() -> new IllegalStateException("근태 예외 신청이 없어요: " + c.getRequestId()));
        return new CancelView(c.getCancelId(), c.getReason(), c.getStatus(), c.getRequestedBy(), c.getRequestedAt(),
                c.getDecidedAt(), ExceptionView.of(r, null));
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        AttendanceExceptionCancel c = lock(enterCd, requestRef);
        AttendanceExceptionRequest r = requests.findForUpdate(enterCd, c.getRequestId())
                .orElseThrow(() -> new IllegalStateException("근태 예외 신청이 없어요: " + c.getRequestId()));
        // 근태 월이 마감(CLOSED)되면 그 월 근무일 취소를 승인하지 않는다(docs/common-parts-design.md 5.2).
        LocalDate from = periods.lockAttendanceRecalculation(enterCd, r.getWorkDate());
        LocalDateTime now = now();
        c.decide(AttendanceExceptionCancel.Status.APPROVED, now);
        r.cancel(now);
        // 집계가 취소 상태를 보도록 먼저 DB에 쓴다.
        requests.saveAndFlush(r);
        cancels.saveAndFlush(c);
        try {
            workHours.recalculate(enterCd, r.getEmpId(), from, r.getWorkDate(),
                    "EXCEPTION-CANCEL-" + c.getCancelId());
        } catch (LegalRateException e) {
            throw new ApprovalException(HttpStatus.CONFLICT, "법령 기준값(" + e.itemCode() + ", " + e.asOfDate()
                    + " 적용)을 찾지 못해 근로시간을 다시 계산할 수 없어요. 관리자에게 기준값 입력을 요청해 주세요");
        }
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceExceptionCancel.Status.REJECTED, now());
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceExceptionCancel.Status.WITHDRAWN, now());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    private AttendanceExceptionCancel lock(String enterCd, long id) {
        return cancels.findForUpdate(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("근태 예외 취소 요청이 없어요: " + id));
    }
}
