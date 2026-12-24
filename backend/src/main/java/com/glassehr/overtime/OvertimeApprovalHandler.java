package com.glassehr.overtime;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.attendance.LeavePromoRefusalService;
import com.glassehr.attendance.WorkHoursService;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.overtime.OvertimeDtos.RequestView;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.SortedSet;
import java.util.TreeSet;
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
    private final WorkHoursService workHours;
    /** 연차 촉진 지정일 경고(#291). null 이면 경고 없음(기존 단위 테스트용 생성자). */
    private final LeavePromoRefusalService designated;
    private final Clock clock;

    @Autowired
    public OvertimeApprovalHandler(OvertimeRequestRepository requests, EmployeeRepository employees,
            OvertimeLimitChecker limits, OvertimeCompensationService compensation, WorkPeriodGuard periods,
            WorkHoursService workHours, LeavePromoRefusalService designated) {
        this(requests, employees, limits, compensation, periods, workHours, designated,
                Clock.system(ZoneId.of("Asia/Seoul")));
    }

    OvertimeApprovalHandler(OvertimeRequestRepository requests, EmployeeRepository employees,
            OvertimeLimitChecker limits, OvertimeCompensationService compensation, WorkPeriodGuard periods,
            WorkHoursService workHours, Clock clock) {
        this(requests, employees, limits, compensation, periods, workHours, null, clock);
    }

    OvertimeApprovalHandler(OvertimeRequestRepository requests, EmployeeRepository employees,
            OvertimeLimitChecker limits, OvertimeCompensationService compensation, WorkPeriodGuard periods,
            WorkHoursService workHours, LeavePromoRefusalService designated, Clock clock) {
        this.designated = designated;
        this.periods = periods;
        this.workHours = workHours;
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

    /** 근태 모듈 결재(#287). 근태가 꺼진 고객사에서는 진행 중 문서를 조회만 한다. */
    @Override
    public String module() {
        return com.glassehr.tenant.TenantModules.ATTENDANCE;
    }

    @Override
    public String label() {
        return "연장·휴일근로";
    }

    @Override
    public RequestView requestDetail(String enterCd, long requestRef) {
        OvertimeRequest r = requests.findByEnterCdAndRequestId(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("연장·휴일근로 신청이 없어요: " + requestRef));
        RequestView v = RequestView.of(r, null);
        String warn = warning(enterCd, r);
        return warn == null ? v : v.withWarning(warn);
    }

    /** #291: 근로일이 신청자의 연차 사용 시기 지정일이면 경고. 결재는 이 값이 있으면 승인 사유를 요구한다. */
    @Override
    public String approvalWarning(String enterCd, long requestRef) {
        return requests.findByEnterCdAndRequestId(enterCd, requestRef).map(r -> warning(enterCd, r)).orElse(null);
    }

    private String warning(String enterCd, OvertimeRequest r) {
        return designated == null ? null : designated.warning(enterCd, r.getEmpId(), r.getWorkDate());
    }

    /** enterCd 는 결재 문서 법인. 신청·사원·집계·승인 합계 모두 이 법인 것만 본다(#126·#127). */
    @Override
    public void onApproved(String enterCd, long requestRef) {
        OvertimeRequest r = lock(enterCd, requestRef);
        // 근태 월이 마감(CLOSED)되면 그 월 근무일 대상 신청을 승인하지 않는다(docs/common-parts-design.md 5.2).
        SortedSet<YearMonth> affectedMonths = new TreeSet<>();
        affectedMonths.add(YearMonth.from(r.getWorkDate()));
        if (r.getCompMethod() == CompensationMethod.COMP_LEAVE) {
            // 보상휴가(근로기준법 제57조)는 급여 입력에서 신청 구간과 겹친 근무일(자정을 넘긴 전날 출근 근무 포함) 수당을
            // 뺀다(OvertimeCompensationService.compLeavePayrollDeductions). 그 근무일이 이미 마감된 월이면 원장에 반영되지
            // 않아 보상휴가와 수당이 겹치므로, 귀속될 수 있는 모든 월이 열려 있어야 승인한다.
            YearMonth first = YearMonth.from(r.getStartAt().toLocalDate());
            YearMonth last = YearMonth.from(r.getEndAt().toLocalDate());
            for (YearMonth m = first; !m.isAfter(last); m = m.plusMonths(1)) {
                affectedMonths.add(m);
            }
            // 신청 시작 전날이 전월이면 그 날 근무가 신청 구간과 실제로 겹칠 때만 전월 원장에 귀속되므로 그때만 전월을 본다.
            // 전월 근무와 무관한 월초 신청까지 막으면 당월 승인을 위해 전월 마감을 풀어야 한다.
            LocalDate prev = r.getStartAt().toLocalDate().minusDays(1);
            if (YearMonth.from(prev).isBefore(first) && overlapsWork(enterCd, r, prev)) {
                affectedMonths.add(YearMonth.from(prev));
            }
        }
        // 근태 정정 경로와 같은 월순으로 잠가 서로 전월·당월 잠금을 반대로 기다리는 교착상태를 피한다.
        for (YearMonth month : affectedMonths) {
            periods.requireOpen(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, month);
        }
        // 같은 사원의 최종 승인들을 공통 사원 행 잠금으로 직렬화한 뒤 승인 합계를 조회한다.
        Employee emp = employees.findForUpdate(enterCd, r.getEmpId())
                .orElseThrow(() -> new IllegalStateException("사원이 없어요: " + r.getEmpId()));
        if (r.isPost()) {
            // #372 리뷰: 사후 신청은 타각 즉시 집계가 꺼져 있거나 배치 전이면 저장된 집계에 실근로가 빠져 있을 수 있다.
            // 1주 한도(근로기준법 제53조 제1항)를 최신 실근로로 검사하도록 그 주를 먼저 다시 계산한다.
            recalculate(enterCd, r);
        }
        limits.check(enterCd, r);
        r.decide(OvertimeRequest.Status.APPROVED, LocalDateTime.now(clock));
        // #161: 보상휴가·휴일대체는 합의가 아직 유효한지 다시 보고(아니면 승인 되돌림), 보상휴가 발생 내역을 만든다.
        compensation.onApproved(enterCd, r, emp.getSiteCode());
        if (r.isPost()) {
            // #372: 승인된 연장근로(간주 방식은 승인 신청 구간이 실근로가 된다)를 반영하도록 그 날(주 단위로 넓혀)
            // 다시 계산한다. 근무일 월은 위에서 열려 있음을 확인했다.
            recalculate(enterCd, r);
        }
    }

    private void recalculate(String enterCd, OvertimeRequest r) {
        try {
            workHours.recalculate(enterCd, r.getEmpId(), r.getWorkDate(), r.getWorkDate(),
                    "OVERTIME-" + r.getRequestId());
        } catch (com.glassehr.legalrate.LegalRateException e) {
            throw new com.glassehr.approval.ApprovalException(org.springframework.http.HttpStatus.CONFLICT,
                    "법령 기준값(" + e.itemCode() + ", " + e.asOfDate() + " 적용)을 찾지 못해 근로시간을 다시 계산할 수 없어요."
                            + " 관리자에게 기준값 입력을 요청해 주세요");
        }
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(OvertimeRequest.Status.REJECTED, LocalDateTime.now(clock));
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        lock(enterCd, requestRef).decide(OvertimeRequest.Status.WITHDRAWN, LocalDateTime.now(clock));
    }

    /** 근태 집계가 근무일 d 에 실근로로 본 구간(자정 넘긴 계속근로 포함)이 신청 구간과 겹치는지. 차감 귀속과 같은 기준이다. */
    private boolean overlapsWork(String enterCd, OvertimeRequest r, LocalDate d) {
        WorkHoursService.WorkSpan span = workHours.workSpansByDate(enterCd, r.getEmpId(), d, d).get(d);
        if (span == null || span.work() == null) {
            return false;
        }
        return span.work().start().isBefore(r.getEndAt()) && r.getStartAt().isBefore(span.work().end());
    }

    private OvertimeRequest lock(String enterCd, long id) {
        return requests.findForUpdate(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("연장·휴일근로 신청이 없어요: " + id));
    }
}
