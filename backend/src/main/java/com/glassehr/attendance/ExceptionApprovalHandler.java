package com.glassehr.attendance;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.approval.ApprovalException;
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
 * 결재 결과를 근태 예외 신청(#285)에 반영한다. 결재 처리와 같은 트랜잭션에서 돈다. 승인되면 그 근무일이 든 주의
 * 일별 집계를 다시 계산해 간주 실적에 결근·지각·조퇴를 넣는다. 근태 월이 마감됐거나 재계산이 실패하면 예외로 승인을
 * 되돌린다(근태 정정 {@link CorrectionApprovalHandler}와 같다).
 */
@Component
public class ExceptionApprovalHandler implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "ATTENDANCE_EXCEPTION";

    private final AttendanceExceptionRequestRepository requests;
    private final WorkHoursService workHours;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public ExceptionApprovalHandler(AttendanceExceptionRequestRepository requests, WorkHoursService workHours,
            WorkPeriodGuard periods) {
        this(requests, workHours, periods, Clock.system(PunchDtos.SEOUL));
    }

    ExceptionApprovalHandler(AttendanceExceptionRequestRepository requests, WorkHoursService workHours,
            WorkPeriodGuard periods, Clock clock) {
        this.requests = requests;
        this.workHours = workHours;
        this.periods = periods;
        this.clock = clock;
    }

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    /** 근태 모듈 결재(#287). 근태가 꺼진 고객사에서는 진행 중 문서를 조회만 한다. */
    @Override
    public String module() {
        return com.glassehr.tenant.TenantModules.ATTENDANCE;
    }

    @Override
    public String label() {
        return "근태 예외(결근·지각·조퇴·외출)";
    }

    @Override
    public ExceptionView requestDetail(String enterCd, long requestRef) {
        AttendanceExceptionRequest r = requests.findByEnterCdAndRequestId(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("근태 예외 신청이 없어요: " + requestRef));
        return ExceptionView.of(r, null);
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        AttendanceExceptionRequest r = lock(enterCd, requestRef);
        // 근태 월이 마감(CLOSED)되면 그 월 근무일 신청을 승인하지 않는다(docs/common-parts-design.md 5.2).
        LocalDate from = periods.lockAttendanceRecalculation(enterCd, r.getWorkDate());
        r.decide(AttendanceExceptionRequest.Status.APPROVED, now());
        // 집계가 승인 상태를 보도록 먼저 DB에 쓴다.
        requests.saveAndFlush(r);
        try {
            workHours.recalculate(enterCd, r.getEmpId(), from, r.getWorkDate(), "EXCEPTION-" + r.getRequestId());
        } catch (LegalRateException e) {
            throw new ApprovalException(HttpStatus.CONFLICT, "법령 기준값(" + e.itemCode() + ", " + e.asOfDate()
                    + " 적용)을 찾지 못해 근로시간을 다시 계산할 수 없어요. 관리자에게 기준값 입력을 요청해 주세요");
        }
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceExceptionRequest.Status.REJECTED, now());
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceExceptionRequest.Status.WITHDRAWN, now());
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    private AttendanceExceptionRequest lock(String enterCd, long id) {
        return requests.findForUpdate(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("근태 예외 신청이 없어요: " + id));
    }
}
