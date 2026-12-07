package com.glassehr.attendance;

import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.CorrectionDtos.CorrectionView;
import com.glassehr.attendance.CorrectionDtos.CreateRequest;
import com.glassehr.attendance.CorrectionDtos.DirectRequest;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근태 정정 요청과 변경 이력(#32, docs/attendance-punch-design.md §10).
 *
 * <ul>
 *   <li>원시 출퇴근 기록은 고치지 않고 정정 행을 따로 쌓는다(#22·#28 기록 정책). 근로기준법 제48조(임금대장)·
 *       시행령 제27조의 근로시간수 기재 원자료이므로, 무엇을(정정 전·후 시각) 누가·언제 바꿨는지 남긴다.</li>
 *   <li>사원 요청: 사유 필수 → 공통 결재(ATTENDANCE_CORRECTION) → 승인되면 반영·집계 재계산
 *       ({@link CorrectionApprovalHandler}).</li>
 *   <li>인사담당 직권 정정: 결재 없이 바로 반영·재계산하고 같은 이력 테이블에 HR_DIRECT 로 남긴다.</li>
 *   <li>마감된 달 정정 금지는 월 근태 마감 이슈(#39)에서 붙인다.</li>
 * </ul>
 */
@Service
public class CorrectionService {

    /** 이력 조회 최대 일수(운영 보호용, 법정 수치 아님). */
    static final int MAX_HISTORY_DAYS = 366;
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final AttendanceCorrectionRepository corrections;
    private final EmployeeRepository employees;
    private final ApprovalService approvals;
    private final WorkHoursService workHours;
    private final Clock clock;

    @Autowired
    public CorrectionService(AttendanceCorrectionRepository corrections, EmployeeRepository employees,
            ApprovalService approvals, WorkHoursService workHours) {
        this(corrections, employees, approvals, workHours, Clock.system(PunchDtos.SEOUL));
    }

    CorrectionService(AttendanceCorrectionRepository corrections, EmployeeRepository employees,
            ApprovalService approvals, WorkHoursService workHours, Clock clock) {
        this.corrections = corrections;
        this.employees = employees;
        this.approvals = approvals;
        this.workHours = workHours;
        this.clock = clock;
    }

    /** 사원 본인 정정 요청을 저장하고 결재로 올린다. 같은 근무일에 결재 중 요청이 있으면 409. */
    @Transactional
    public CorrectionView request(AuthUser user, CreateRequest req) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 정정을 요청할 수 있어요", List.of());
        }
        AttendanceCorrection c = save(user, user.empId(), req.workDate(), req.inAt(), req.outAt(), req.reason(),
                AttendanceCorrection.Origin.REQUEST);
        String title = "근태 정정 " + c.getWorkDate() + " " + c.getInAt().format(HM) + "~" + c.getOutAt().format(HM);
        long approvalId = approvals.submit(c.getEnterCd(), CorrectionApprovalHandler.REQUEST_TYPE,
                c.getCorrectionId(), title, c.getEmpId());
        return CorrectionView.of(c, approvalId);
    }

    /** 인사담당 직권 정정. 결재 없이 확정하고 그 주 집계를 다시 계산한다. */
    @Transactional
    public CorrectionView direct(AuthUser user, DirectRequest req) {
        AttendanceCorrection c = save(user, req.empId(), req.workDate(), req.inAt(), req.outAt(), req.reason(),
                AttendanceCorrection.Origin.HR_DIRECT);
        CorrectionApprovalHandler.recalculate(workHours, c);
        return CorrectionView.of(c, null);
    }

    /** 한 사원의 [from, to] 정정 이력. 본인이거나 전체 조회 권한이 있어야 한다(아니면 403). */
    @Transactional(readOnly = true)
    public List<CorrectionView> history(AuthUser user, long empId, LocalDate from, LocalDate to) {
        if (!user.isSelf(empId) && !user.has(Permission.EMP_READ_ALL)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "다른 사원의 정정 이력을 볼 권한이 없어요", List.of());
        }
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_HISTORY_DAYS) {
            throw AttendanceException.badRequest("기간은 시작일부터 " + MAX_HISTORY_DAYS + "일 이내로 조회해 주세요");
        }
        String enterCd = user.enterCd();
        if (employees.findByEnterCdAndEmpId(enterCd, empId).isEmpty()) {
            throw AttendanceException.notFound("사원이 없어요: " + empId);
        }
        return corrections
                .findByEnterCdAndEmpIdAndWorkDateBetweenOrderByWorkDateDescRequestedAtDescCorrectionIdDesc(enterCd,
                        empId, from, to)
                .stream()
                .map(c -> CorrectionView.of(c, approvalId(c)))
                .toList();
    }

    private Long approvalId(AttendanceCorrection c) {
        if (c.getOrigin() != AttendanceCorrection.Origin.REQUEST) {
            return null;
        }
        ApprovalDoc d = approvals.findByRequest(c.getEnterCd(), CorrectionApprovalHandler.REQUEST_TYPE,
                c.getCorrectionId());
        return d == null ? null : d.getApprovalId();
    }

    private AttendanceCorrection save(AuthUser user, long empId, LocalDate workDate, LocalDateTime inRaw,
            LocalDateTime outRaw, String reasonRaw, AttendanceCorrection.Origin origin) {
        // 근태 시간은 분 단위로 다룬다(AGENTS.md 코드 규칙).
        LocalDateTime in = inRaw.truncatedTo(ChronoUnit.MINUTES);
        LocalDateTime out = outRaw.truncatedTo(ChronoUnit.MINUTES);
        String reason = reasonRaw == null ? "" : reasonRaw.strip();
        if (reason.isEmpty()) {
            throw AttendanceException.badRequest("정정 사유를 입력해 주세요");
        }
        if (!in.toLocalDate().equals(workDate)) {
            throw AttendanceException.badRequest("출근 시각은 근무일(" + workDate + ") 안이어야 해요");
        }
        // 집계는 출근부터 24시간 안의 퇴근만 그날 근무로 본다(WorkHoursService.pairShift).
        if (!out.isAfter(in) || out.isAfter(in.plusHours(24))) {
            throw AttendanceException.badRequest("퇴근 시각은 출근 시각 뒤, 24시간 이내여야 해요");
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
        if (out.isAfter(now)) {
            throw AttendanceException.badRequest("아직 지나지 않은 시각으로는 정정할 수 없어요");
        }
        String enterCd = user.enterCd();
        // 같은 사원의 정정·출퇴근 기록을 사원 행 잠금으로 줄 세운다. 다른 법인 사원은 없는 사원과 같이 404.
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원을 찾을 수 없어요: " + empId));
        if (e.getHireDate() != null && workDate.isBefore(e.getHireDate())) {
            throw AttendanceException.conflict("입사일(" + e.getHireDate() + ") 전 근무일은 정정할 수 없어요");
        }
        if (e.getRetireDate() != null && workDate.isAfter(e.getRetireDate())) {
            throw AttendanceException.conflict("퇴직일(" + e.getRetireDate() + ") 뒤 근무일은 정정할 수 없어요");
        }
        if (corrections.existsByEnterCdAndEmpIdAndWorkDateAndStatus(enterCd, empId, workDate,
                AttendanceCorrection.Status.IN_PROGRESS)) {
            throw AttendanceException.conflict("이 근무일에 결재 중인 정정 요청이 있어요. 결재가 끝난 뒤 다시 해 주세요");
        }
        WorkHoursService.Shift before = workHours.currentShift(enterCd, empId, workDate);
        return corrections.saveAndFlush(new AttendanceCorrection(enterCd, empId, workDate, before.start(),
                before.end(), in, out, reason, origin, user.loginId(), now));
    }
}
