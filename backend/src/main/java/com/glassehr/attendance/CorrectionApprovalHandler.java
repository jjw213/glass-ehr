package com.glassehr.attendance;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.approval.ApprovalException;
import com.glassehr.attendance.CorrectionDtos.CorrectionView;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 결재 결과를 근태 정정 요청(#32)에 반영한다. 결재 처리와 같은 트랜잭션에서 돈다.
 * 승인되면 정정을 확정하고 그 근무일이 든 주의 일별 집계를 다시 계산한다. 재계산이 실패하면(기준값 없음 등)
 * 예외로 승인 자체를 되돌린다.
 */
@Component
public class CorrectionApprovalHandler implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "ATTENDANCE_CORRECTION";

    private final AttendanceCorrectionRepository corrections;
    private final WorkHoursService workHours;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public CorrectionApprovalHandler(AttendanceCorrectionRepository corrections, WorkHoursService workHours,
            WorkPeriodGuard periods) {
        this(corrections, workHours, periods, Clock.system(PunchDtos.SEOUL));
    }

    CorrectionApprovalHandler(AttendanceCorrectionRepository corrections, WorkHoursService workHours,
            WorkPeriodGuard periods, Clock clock) {
        this.corrections = corrections;
        this.workHours = workHours;
        this.periods = periods;
        this.clock = clock;
    }

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    @Override
    public String label() {
        return "근태 정정";
    }

    @Override
    public CorrectionView requestDetail(String enterCd, long requestRef) {
        AttendanceCorrection c = corrections.findByEnterCdAndCorrectionId(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("근태 정정 요청이 없어요: " + requestRef));
        return CorrectionView.of(c, null);
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        AttendanceCorrection c = lock(enterCd, requestRef);
        // 근태 월이 마감(CLOSED)되면 그 월 근무일 대상 정정을 승인하지 않는다(docs/common-parts-design.md 5.2).
        // 검토(REVIEW) 단계에서는 결재 진행 중인 건 처리를 허용한다.
        periods.requireOpen(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(c.getWorkDate()));
        c.decide(AttendanceCorrection.Status.APPROVED, now());
        // 집계 SQL(MyBatis)이 승인 상태를 보도록 먼저 DB에 쓴다.
        corrections.saveAndFlush(c);
        recalculate(workHours, periods, c);
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceCorrection.Status.REJECTED, now());
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(AttendanceCorrection.Status.WITHDRAWN, now());
    }

    /** 확정된 정정의 전날부터 근무일 집계를 다시 계산한다(주 단위로 넓혀 계산). 계산자는 정정 번호로 남긴다. */
    static void recalculate(WorkHoursService workHours, WorkPeriodGuard periods, AttendanceCorrection c) {
        try {
            // 정정 출근은 전날 자정 넘김 근무의 퇴근 경계도 바꾸므로 전날이 속한 주까지 갱신한다.
            // 단, 전날이 마감된 앞 월이면 그 월은 건드리지 않는다(설계 5.2, 재계산은 마감 월 행을 그대로 둔다).
            LocalDate from = c.getWorkDate().minusDays(1);
            if (periods.isLocked(c.getEnterCd(), WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(from))) {
                from = c.getWorkDate();
            }
            workHours.recalculate(c.getEnterCd(), c.getEmpId(), from, c.getWorkDate(),
                    "CORRECTION-" + c.getCorrectionId());
        } catch (LegalRateException e) {
            throw new ApprovalException(HttpStatus.CONFLICT, "법령 기준값(" + e.itemCode() + ", " + e.asOfDate()
                    + " 적용)을 찾지 못해 근로시간을 다시 계산할 수 없어요. 관리자에게 기준값 입력을 요청해 주세요");
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    private AttendanceCorrection lock(String enterCd, long id) {
        return corrections.findForUpdate(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("근태 정정 요청이 없어요: " + id));
    }
}
