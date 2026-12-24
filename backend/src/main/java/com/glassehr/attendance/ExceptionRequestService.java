package com.glassehr.attendance;

import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.ExceptionRequestDtos.CancelRequest;
import com.glassehr.attendance.ExceptionRequestDtos.CodeOption;
import com.glassehr.attendance.ExceptionRequestDtos.CreateRequest;
import com.glassehr.attendance.ExceptionRequestDtos.ExceptionView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근태 예외 신청(결근·지각·조퇴·외출, #285·#286). 간주(SCHEDULE) 실적은 출퇴근 기록 없이 근무일정대로 출근한 것으로
 * 보므로 예외는 사원이 신청(또는 근태 담당자가 대리 등록)하고 공통 결재(ATTENDANCE_EXCEPTION)로 승인받는다. 승인되면
 * {@link ExceptionApprovalHandler}가 그 주 집계를 다시 계산하고 {@link WorkHoursService}가 실적에 반영한다.
 * 구분은 근태코드(ATTENDANCE_TYPE) 중 처리방식이 결근·지각·조퇴·외출인 코드다(로직은 처리방식만 본다).
 * 승인된 신청은 취소 결재(ATTENDANCE_EXCEPTION_CANCEL, {@link ExceptionCancelApprovalHandler})로 없앤다.
 * 타각(PUNCH) 직원은 출퇴근 기록과 근태 정정(#32)으로 처리하므로 신청을 받지 않는다.
 */
@Service
public class ExceptionRequestService {

    /** 신청 목록 최대 건수(운영 보호용, 법정 수치 아님). */
    static final int LIST_LIMIT = 200;
    static final List<AttendanceExceptionRequest.Status> ACTIVE =
            List.of(AttendanceExceptionRequest.Status.IN_PROGRESS, AttendanceExceptionRequest.Status.APPROVED);

    private final AttendanceExceptionRequestRepository requests;
    private final AttendanceExceptionCancelRepository cancels;
    private final CommonCodeRepository codes;
    private final EmployeeRepository employees;
    private final ApprovalService approvals;
    private final AttendanceRecordPolicyService recordPolicies;
    private final WorkPeriodGuard periods;
    private final AttendanceTypeRequestRepository typeRequests;
    private final Clock clock;

    @Autowired
    public ExceptionRequestService(AttendanceExceptionRequestRepository requests,
            AttendanceExceptionCancelRepository cancels, CommonCodeRepository codes, EmployeeRepository employees,
            ApprovalService approvals, AttendanceRecordPolicyService recordPolicies, WorkPeriodGuard periods,
            AttendanceTypeRequestRepository typeRequests) {
        this(requests, cancels, codes, employees, approvals, recordPolicies, periods, typeRequests,
                Clock.system(PunchDtos.SEOUL));
    }

    ExceptionRequestService(AttendanceExceptionRequestRepository requests,
            AttendanceExceptionCancelRepository cancels, CommonCodeRepository codes, EmployeeRepository employees,
            ApprovalService approvals, AttendanceRecordPolicyService recordPolicies, WorkPeriodGuard periods,
            AttendanceTypeRequestRepository typeRequests, Clock clock) {
        this.typeRequests = typeRequests;
        this.requests = requests;
        this.cancels = cancels;
        this.codes = codes;
        this.employees = employees;
        this.approvals = approvals;
        this.recordPolicies = recordPolicies;
        this.periods = periods;
        this.clock = clock;
    }

    /** 신청 화면에서 고를 수 있는 예외 근태코드(사용 중, 처리방식이 결근·지각·조퇴·외출). */
    @Transactional(readOnly = true)
    public List<CodeOption> codes(AuthUser user) {
        return codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(user.enterCd(), CodeGroups.ATTENDANCE_TYPE)
                .stream()
                .filter(CommonCode::isActive)
                .flatMap(c -> kindOf(c.getProcessType()).map(k -> new CodeOption(c.getCode(), c.getCodeName(), k))
                        .stream())
                .toList();
    }

    /** 본인 신청. 사원은 로그인 사용자다(요청의 empId 는 무시). */
    @Transactional
    public ExceptionView create(AuthUser user, CreateRequest req) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 신청할 수 있어요", List.of());
        }
        return submit(user.enterCd(), user.empId(), req, null);
    }

    /**
     * 근태 담당자(EMP_WRITE)의 대리 등록. 같은 법인 사원만 — 다른 법인 사원은 없는 사원과 같이 404. 결재는 대상 사원
     * 이름으로 올라가 그 사원의 결재선(부서장 등)을 탄다. 등록한 계정은 registered_by 에 남긴다.
     */
    @Transactional
    public ExceptionView createProxy(AuthUser user, CreateRequest req) {
        if (req.empId() == null) {
            throw AttendanceException.badRequest("대상 사원을 골라 주세요");
        }
        return submit(user.enterCd(), req.empId(), req, user.loginId());
    }

    private ExceptionView submit(String enterCd, long empId, CreateRequest req, String registeredBy) {
        CommonCode code = codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.ATTENDANCE_TYPE, req.code())
                .filter(CommonCode::isActive)
                .orElseThrow(() -> AttendanceException.badRequest("사용 중인 근태코드가 아니에요: " + req.code()));
        AttendanceExceptionRequest.Kind kind = kindOf(code.getProcessType())
                .orElseThrow(() -> AttendanceException.badRequest("예외 신청 구분이 아닌 근태코드예요: " + req.code()));
        boolean usesMinutes = kind == AttendanceExceptionRequest.Kind.LATE
                || kind == AttendanceExceptionRequest.Kind.EARLY_LEAVE;
        if (usesMinutes != (req.minutes() != null)) {
            throw AttendanceException.badRequest(usesMinutes ? "지각·조퇴 분을 입력해 주세요" : "지각·조퇴만 분을 적어요");
        }
        boolean outing = kind == AttendanceExceptionRequest.Kind.OUTING;
        boolean hasOuting = req.outingStartMin() != null || req.outingEndMin() != null;
        if (outing) {
            if (req.outingStartMin() == null || req.outingEndMin() == null) {
                throw AttendanceException.badRequest("외출 시작·끝 시각을 입력해 주세요");
            }
            // V103 ck_att_exc_req_outing: 끝 > 시작, 하루(1440분) 이내
            if (req.outingEndMin() <= req.outingStartMin() || req.outingEndMin() - req.outingStartMin() > 1440) {
                throw AttendanceException.badRequest("외출 끝 시각은 시작보다 늦고 하루 안이어야 해요");
            }
        } else if (hasOuting) {
            throw AttendanceException.badRequest("외출만 시작·끝 시각을 적어요");
        }
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty()) {
            throw AttendanceException.badRequest("사유를 입력해 주세요");
        }
        LocalDate workDate = req.workDate();
        // 근태 월 검토(REVIEW)부터 신청을 마감한다(근태 정정 #32 와 같다, docs/common-parts-design.md 5.2).
        requireOpen(enterCd, workDate, "예외 신청");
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
        boolean absent = kind == AttendanceExceptionRequest.Kind.ABSENT;
        for (AttendanceExceptionRequest r : requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(enterCd,
                empId, workDate, workDate, ACTIVE)) {
            if (absent || r.getKind() == AttendanceExceptionRequest.Kind.ABSENT) {
                throw AttendanceException.conflict("이 근무일에 결재 중이거나 승인된 같은(또는 결근) 신청이 있어요");
            }
            if (r.getKind() == kind && (!outing || overlaps(r, req))) {
                throw AttendanceException.conflict(outing ? "이 근무일에 결재 중이거나 승인된 외출 시각과 겹쳐요"
                        : "이 근무일에 결재 중이거나 승인된 같은(또는 결근) 신청이 있어요");
            }
        }
        // 결근은 근태 구분 신청(#374, 출장 등)과 같은 날 함께 둘 수 없다 — 근태 구분 쪽 검사와 짝(#397 리뷰).
        if (absent && !typeRequests.findOverlapping(enterCd, empId, workDate, workDate,
                AttendanceTypeRequestService.ACTIVE).isEmpty()) {
            throw AttendanceException.conflict("이 근무일에 결재 중이거나 승인된 근태 구분 신청(출장 등)이 있어요");
        }
        AttendanceExceptionRequest saved = requests.saveAndFlush(new AttendanceExceptionRequest(enterCd, empId,
                workDate, code.getCode(), kind, usesMinutes ? req.minutes() : null,
                outing ? req.outingStartMin() : null, outing ? req.outingEndMin() : null, reason, registeredBy,
                now()));
        long approvalId = approvals.submit(enterCd, ExceptionApprovalHandler.REQUEST_TYPE, saved.getRequestId(),
                title(saved), empId);
        return ExceptionView.of(saved, approvalId);
    }

    /**
     * 승인된 신청의 취소를 결재로 올린다. 본인 또는 근태 담당자(EMP_WRITE)만. 다른 법인 신청·남의 신청은 404.
     * 결재 중인 취소 요청이 있으면 409, 근태 월 검토·마감 단계면 409(마감 뒤에는 근태 정정 절차로).
     */
    @Transactional
    public ExceptionView cancel(AuthUser user, long requestId, CancelRequest req) {
        String enterCd = user.enterCd();
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty()) {
            throw AttendanceException.badRequest("취소 사유를 입력해 주세요");
        }
        AttendanceExceptionRequest r = requests.findForUpdate(enterCd, requestId)
                .filter(x -> user.has(Permission.EMP_WRITE) || user.isSelf(x.getEmpId()))
                .orElseThrow(() -> AttendanceException.notFound("근태 예외 신청을 찾을 수 없어요: " + requestId));
        if (r.getStatus() != AttendanceExceptionRequest.Status.APPROVED) {
            throw AttendanceException.conflict("승인된 신청만 취소를 요청할 수 있어요. 결재 중인 신청은 결재함에서 회수해 주세요");
        }
        if (cancels.existsByEnterCdAndRequestIdAndStatus(enterCd, requestId,
                AttendanceExceptionCancel.Status.IN_PROGRESS)) {
            throw AttendanceException.conflict("이미 결재 중인 취소 요청이 있어요");
        }
        requireOpen(enterCd, r.getWorkDate(), "예외 신청 취소");
        AttendanceExceptionCancel saved = cancels.saveAndFlush(
                new AttendanceExceptionCancel(enterCd, requestId, reason, user.loginId(), now()));
        approvals.submit(enterCd, ExceptionCancelApprovalHandler.REQUEST_TYPE, saved.getCancelId(),
                "취소: " + title(r), r.getEmpId());
        return view(enterCd, r, saved.getStatus());
    }

    /** 내 신청(근무일 최근 순). */
    @Transactional(readOnly = true)
    public List<ExceptionView> mine(AuthUser user) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 볼 수 있어요", List.of());
        }
        return list(user.enterCd(), user.empId());
    }

    /** 근태 담당자가 대리 등록·취소할 사원의 신청. 다른 법인 사원은 404. */
    @Transactional(readOnly = true)
    public List<ExceptionView> ofEmployee(AuthUser user, long empId) {
        if (employees.findByEnterCdAndEmpId(user.enterCd(), empId).isEmpty()) {
            throw AttendanceException.notFound("사원을 찾을 수 없어요: " + empId);
        }
        return list(user.enterCd(), empId);
    }

    private List<ExceptionView> list(String enterCd, long empId) {
        List<AttendanceExceptionRequest> rows = requests.findByEnterCdAndEmpIdOrderByWorkDateDescRequestIdDesc(
                enterCd, empId, PageRequest.of(0, LIST_LIMIT));
        Map<Long, AttendanceExceptionCancel.Status> lastCancel = new HashMap<>();
        if (!rows.isEmpty()) {
            for (AttendanceExceptionCancel c : cancels.findByEnterCdAndRequestIdInOrderByCancelIdAsc(enterCd,
                    rows.stream().map(AttendanceExceptionRequest::getRequestId).toList())) {
                lastCancel.put(c.getRequestId(), c.getStatus());
            }
        }
        return rows.stream().map(r -> view(enterCd, r, lastCancel.get(r.getRequestId()))).toList();
    }

    private ExceptionView view(String enterCd, AttendanceExceptionRequest r, AttendanceExceptionCancel.Status cancel) {
        ApprovalDoc d = approvals.findByRequest(enterCd, ExceptionApprovalHandler.REQUEST_TYPE, r.getRequestId());
        return ExceptionView.of(r, d == null ? null : d.getApprovalId(), cancel);
    }

    private void requireOpen(String enterCd, LocalDate workDate, String what) {
        periods.requireBefore(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(workDate), "REVIEW",
                YearMonth.from(workDate) + " 근태 월이 검토·마감 단계라 " + what + "을 받지 않아요."
                        + " 근태 담당자에게 근태 정정을 요청해 주세요");
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    private static boolean overlaps(AttendanceExceptionRequest r, CreateRequest req) {
        return r.getOutingStartMin() < req.outingEndMin() && req.outingStartMin() < r.getOutingEndMin();
    }

    /** 근태코드 처리방식 → 예외 신청 구분. 출장·외근 등 다른 처리방식이면 비어 있다. */
    static Optional<AttendanceExceptionRequest.Kind> kindOf(String processType) {
        return Arrays.stream(AttendanceExceptionRequest.Kind.values())
                .filter(k -> k.name().equals(processType)).findFirst();
    }

    static String title(AttendanceExceptionRequest r) {
        return switch (r.getKind()) {
            case ABSENT -> "결근 " + r.getWorkDate();
            case LATE -> "지각 " + r.getWorkDate() + " " + r.getMinutes() + "분";
            case EARLY_LEAVE -> "조퇴 " + r.getWorkDate() + " " + r.getMinutes() + "분";
            case OUTING -> "외출 " + r.getWorkDate() + " " + hm(r.getOutingStartMin()) + "~" + hm(r.getOutingEndMin());
        };
    }

    private static String hm(int minutes) {
        return (minutes >= 1440 ? "다음 날 " : "") + String.format("%02d:%02d", (minutes % 1440) / 60, minutes % 60);
    }
}
