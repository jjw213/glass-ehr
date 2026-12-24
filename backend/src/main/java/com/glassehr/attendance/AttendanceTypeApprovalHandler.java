package com.glassehr.attendance;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.approval.ApprovalException;
import com.glassehr.attendance.AttendanceTypeRequestDtos.TypeRequestView;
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
 * 결재 결과를 근태 구분 신청(#374)에 반영한다. 결재 처리와 같은 트랜잭션에서 돈다. 승인되면 신청 기간이 든 주의 일별
 * 집계를 다시 계산해 코드 속성의 근무 인정 방식대로 넣는다. 기간 중 근태 월이 마감됐거나 재계산이 실패하면 예외로 승인을
 * 되돌린다(근태 예외 신청 {@link ExceptionApprovalHandler}와 같다).
 */
@Component
public class AttendanceTypeApprovalHandler implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "ATTENDANCE_TYPE_REQUEST";

    private final AttendanceTypeRequestRepository requests;
    private final WorkHoursService workHours;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public AttendanceTypeApprovalHandler(AttendanceTypeRequestRepository requests, WorkHoursService workHours,
            WorkPeriodGuard periods) {
        this(requests, workHours, periods, Clock.system(PunchDtos.SEOUL));
    }

    AttendanceTypeApprovalHandler(AttendanceTypeRequestRepository requests, WorkHoursService workHours,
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

    /** 근태 모듈 결재(#287). */
    @Override
    public String module() {
        return com.glassehr.tenant.TenantModules.ATTENDANCE;
    }

    @Override
    public String label() {
        return "근태 구분(출장·외근·재택·교육 등)";
    }

    @Override
    public TypeRequestView requestDetail(String enterCd, long requestRef) {
        AttendanceTypeRequest r = requests.findByEnterCdAndRequestId(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("근태 구분 신청이 없어요: " + requestRef));
        return TypeRequestView.of(r, null, null);
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        AttendanceTypeRequest r = lock(enterCd, requestRef);
        // 근태 월이 마감(CLOSED)되면 그 월 날짜가 든 신청을 승인하지 않는다(docs/common-parts-design.md 5.2).
        LocalDate from = lockRange(periods, enterCd, r.getFromDate(), r.getToDate());
        r.decide(AttendanceTypeRequest.Status.APPROVED, now());
        // 집계가 승인 상태를 보도록 먼저 DB에 쓴다.
        requests.saveAndFlush(r);
        recalculate(workHours, enterCd, r, from, "TYPE-" + r.getRequestId());
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceTypeRequest.Status.REJECTED, now());
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceTypeRequest.Status.WITHDRAWN, now());
    }

    /** 기간 시작·끝 달을 잠그고 재계산 시작일을 돌려준다(기간은 31일 이내라 두 달까지). */
    static LocalDate lockRange(WorkPeriodGuard periods, String enterCd, LocalDate from, LocalDate to) {
        LocalDate start = periods.lockAttendanceRecalculation(enterCd, from);
        if (!to.equals(from)) {
            periods.lockAttendanceRecalculation(enterCd, to);
        }
        return start;
    }

    static void recalculate(WorkHoursService workHours, String enterCd, AttendanceTypeRequest r, LocalDate from,
            String actor) {
        try {
            workHours.recalculate(enterCd, r.getEmpId(), from, r.getToDate(), actor);
        } catch (LegalRateException e) {
            throw new ApprovalException(HttpStatus.CONFLICT, "법령 기준값(" + e.itemCode() + ", " + e.asOfDate()
                    + " 적용)을 찾지 못해 근로시간을 다시 계산할 수 없어요. 관리자에게 기준값 입력을 요청해 주세요");
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    private AttendanceTypeRequest lock(String enterCd, long id) {
        return requests.findForUpdate(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("근태 구분 신청이 없어요: " + id));
    }
}
