package com.glassehr.attendance;

import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.ExceptionRequestDtos.CreateRequest;
import com.glassehr.attendance.ExceptionRequestDtos.ExceptionView;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근태 예외 신청(결근·지각·조퇴, #285). 간주(SCHEDULE) 실적은 출퇴근 기록 없이 근무일정대로 출근한 것으로 보므로
 * 결근·지각·조퇴는 사원이 신청하고 공통 결재(ATTENDANCE_EXCEPTION)로 승인받는다. 승인되면
 * {@link ExceptionApprovalHandler}가 그 주 집계를 다시 계산하고 {@link WorkHoursService}가 실적에 반영한다.
 * 타각(PUNCH) 직원은 출퇴근 기록과 근태 정정(#32)으로 처리하므로 신청을 받지 않는다.
 */
@Service
public class ExceptionRequestService {

    /** 내 신청 목록 최대 건수(운영 보호용, 법정 수치 아님). */
    static final int LIST_LIMIT = 200;
    static final List<AttendanceExceptionRequest.Status> ACTIVE =
            List.of(AttendanceExceptionRequest.Status.IN_PROGRESS, AttendanceExceptionRequest.Status.APPROVED);

    private final AttendanceExceptionRequestRepository requests;
    private final EmployeeRepository employees;
    private final ApprovalService approvals;
    private final AttendanceRecordPolicyService recordPolicies;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public ExceptionRequestService(AttendanceExceptionRequestRepository requests, EmployeeRepository employees,
            ApprovalService approvals, AttendanceRecordPolicyService recordPolicies, WorkPeriodGuard periods) {
        this(requests, employees, approvals, recordPolicies, periods, Clock.system(PunchDtos.SEOUL));
    }

    ExceptionRequestService(AttendanceExceptionRequestRepository requests, EmployeeRepository employees,
            ApprovalService approvals, AttendanceRecordPolicyService recordPolicies, WorkPeriodGuard periods,
            Clock clock) {
        this.requests = requests;
        this.employees = employees;
        this.approvals = approvals;
        this.recordPolicies = recordPolicies;
        this.periods = periods;
        this.clock = clock;
    }

    /**
     * 본인 신청을 저장하고 결재로 올린다. 같은 근무일에 결재 중·승인된 같은 구분 신청이 있거나, 결근과 다른 구분이
     * 겹치면 409. 그날 적용 정책이 간주가 아니면 400.
     */
    @Transactional
    public ExceptionView create(AuthUser user, CreateRequest req) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 신청할 수 있어요", List.of());
        }
        boolean absent = req.kind() == AttendanceExceptionRequest.Kind.ABSENT;
        if (absent && req.minutes() != null) {
            throw AttendanceException.badRequest("결근은 분을 적지 않아요");
        }
        if (!absent && req.minutes() == null) {
            throw AttendanceException.badRequest("지각·조퇴 분을 입력해 주세요");
        }
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty()) {
            throw AttendanceException.badRequest("사유를 입력해 주세요");
        }
        String enterCd = user.enterCd();
        long empId = user.empId();
        LocalDate workDate = req.workDate();
        // 근태 월 검토(REVIEW)부터 사원 신청을 마감한다(근태 정정 #32 와 같다, docs/common-parts-design.md 5.2).
        periods.requireBefore(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(workDate), "REVIEW",
                YearMonth.from(workDate) + " 근태 월이 검토·마감 단계라 예외 신청을 받지 않아요."
                        + " 근태 담당자에게 문의해 주세요");
        // 같은 사원의 신청을 사원 행 잠금으로 줄 세운다. 다른 법인 사원은 없는 사원과 같이 404.
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원을 찾을 수 없어요: " + empId));
        if (e.getHireDate() != null && workDate.isBefore(e.getHireDate())) {
            throw AttendanceException.conflict("입사일(" + e.getHireDate() + ") 전 근무일은 신청할 수 없어요");
        }
        if (e.getRetireDate() != null && workDate.isAfter(e.getRetireDate())) {
            throw AttendanceException.conflict("퇴직일(" + e.getRetireDate() + ") 뒤 근무일은 신청할 수 없어요");
        }
        AttendanceRecordPolicyService.VersionView policy =
                recordPolicies.versionsByDate(enterCd, empId, workDate, workDate).get(workDate);
        if (policy == null || policy.recordMode() != AttendanceRecordPolicyService.RecordMode.SCHEDULE) {
            throw AttendanceException.badRequest(workDate + "은 출퇴근 기록으로 실적을 만드는 날이라 예외 신청 대신"
                    + " 출퇴근 기록·근태 정정으로 처리해요");
        }
        for (AttendanceExceptionRequest r : requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(enterCd,
                empId, workDate, workDate, ACTIVE)) {
            if (r.getKind() == req.kind() || absent || r.getKind() == AttendanceExceptionRequest.Kind.ABSENT) {
                throw AttendanceException.conflict("이 근무일에 결재 중이거나 승인된 같은(또는 결근) 신청이 있어요");
            }
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
        AttendanceExceptionRequest saved = requests.saveAndFlush(new AttendanceExceptionRequest(enterCd, empId,
                workDate, req.kind(), absent ? null : req.minutes(), reason, now));
        long approvalId = approvals.submit(enterCd, ExceptionApprovalHandler.REQUEST_TYPE, saved.getRequestId(),
                title(saved), empId);
        return ExceptionView.of(saved, approvalId);
    }

    /** 내 신청(근무일 최근 순). */
    @Transactional(readOnly = true)
    public List<ExceptionView> mine(AuthUser user) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 볼 수 있어요", List.of());
        }
        String enterCd = user.enterCd();
        return requests.findByEnterCdAndEmpIdOrderByWorkDateDescRequestIdDesc(enterCd, user.empId(),
                        PageRequest.of(0, LIST_LIMIT)).stream()
                .map(r -> {
                    ApprovalDoc d = approvals.findByRequest(enterCd, ExceptionApprovalHandler.REQUEST_TYPE,
                            r.getRequestId());
                    return ExceptionView.of(r, d == null ? null : d.getApprovalId());
                })
                .toList();
    }

    static String title(AttendanceExceptionRequest r) {
        return switch (r.getKind()) {
            case ABSENT -> "결근 " + r.getWorkDate();
            case LATE -> "지각 " + r.getWorkDate() + " " + r.getMinutes() + "분";
            case EARLY_LEAVE -> "조퇴 " + r.getWorkDate() + " " + r.getMinutes() + "분";
        };
    }
}
