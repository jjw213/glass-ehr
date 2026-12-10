package com.glassehr.overtime;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.overtime.OvertimeDtos.RequestView;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 결재 결과를 연장·휴일근로 신청에 반영한다. 결재 처리와 같은 트랜잭션에서 돌고,
 * 승인 시 1주 연장근로 한도({@link OvertimeLimitChecker})를 넘으면 예외로 승인 자체를 되돌린다.
 */
@Component
public class OvertimeApprovalHandler implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "OVERTIME";

    private final OvertimeRequestRepository requests;
    private final EmployeeRepository employees;
    private final OvertimeLimitChecker limits;
    private final OvertimeCompensationService compensation;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public OvertimeApprovalHandler(OvertimeRequestRepository requests, EmployeeRepository employees,
            OvertimeLimitChecker limits, OvertimeCompensationService compensation, WorkPeriodGuard periods) {
        this(requests, employees, limits, compensation, periods, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    OvertimeApprovalHandler(OvertimeRequestRepository requests, EmployeeRepository employees,
            OvertimeLimitChecker limits, OvertimeCompensationService compensation, WorkPeriodGuard periods,
            Clock clock) {
        this.periods = periods;
        this.requests = requests;
        this.employees = employees;
        this.limits = limits;
        this.compensation = compensation;
        this.clock = clock;
    }

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    @Override
    public String label() {
        return "연장·휴일근로";
    }

    @Override
    public RequestView requestDetail(String enterCd, long requestRef) {
        OvertimeRequest r = requests.findByEnterCdAndRequestId(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("연장·휴일근로 신청이 없어요: " + requestRef));
        return view(r);
    }

    /** enterCd 는 결재 문서 법인. 신청·사원·집계·승인 합계 모두 이 법인 것만 본다(#126·#127). */
    @Override
    public void onApproved(String enterCd, long requestRef) {
        OvertimeRequest r = lock(enterCd, requestRef);
        // 근태 월이 마감(CLOSED)되면 그 월 근무일 대상 신청을 승인하지 않는다(docs/common-parts-design.md 5.2).
        periods.requireOpen(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(r.getWorkDate()));
        if (r.getCompMethod() == CompensationMethod.COMP_LEAVE) {
            // 보상휴가(근로기준법 제57조)는 급여 입력에서 신청 구간과 겹친 근무일(자정을 넘긴 전날 출근 근무 포함) 수당을
            // 뺀다(OvertimeCompensationService.compLeavePayrollDeductions). 그 근무일이 이미 마감된 월이면 원장에 반영되지
            // 않아 보상휴가와 수당이 겹치므로, 귀속될 수 있는 모든 월이 열려 있어야 승인한다.
            YearMonth last = YearMonth.from(r.getEndAt().toLocalDate());
            for (YearMonth m = YearMonth.from(r.getStartAt().toLocalDate().minusDays(1)); !m.isAfter(last);
                    m = m.plusMonths(1)) {
                periods.requireOpen(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m);
            }
        }
        // 같은 사원의 최종 승인들을 공통 사원 행 잠금으로 직렬화한 뒤 승인 합계를 조회한다.
        Employee emp = employees.findForUpdate(enterCd, r.getEmpId())
                .orElseThrow(() -> new IllegalStateException("사원이 없어요: " + r.getEmpId()));
        limits.check(enterCd, r);
        r.decide(OvertimeRequest.Status.APPROVED, LocalDateTime.now(clock));
        // #161: 보상휴가·휴일대체는 합의가 아직 유효한지 다시 보고(아니면 승인 되돌림), 보상휴가 발생 내역을 만든다.
        compensation.onApproved(enterCd, r, emp.getSiteCode());
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(OvertimeRequest.Status.REJECTED, LocalDateTime.now(clock));
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(OvertimeRequest.Status.WITHDRAWN, LocalDateTime.now(clock));
    }

    private OvertimeRequest lock(String enterCd, long id) {
        return requests.findForUpdate(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("연장·휴일근로 신청이 없어요: " + id));
    }

    private static RequestView view(OvertimeRequest r) {
        return new RequestView(r.getRequestId(), r.getEmpId(), r.getWorkKind(), r.getWorkDate(), r.getStartAt(),
                r.getEndAt(), r.getBreakMinutes(), r.getPlannedMinutes(), r.getReason(), r.getStatus(),
                r.getRequestedAt(), r.getDecidedAt(), null, r.getCompMethod());
    }
}
