package com.glassehr.attendance;

import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.AnnualLeaveAllocator.Day;
import com.glassehr.attendance.AnnualLeaveAllocator.Pool;
import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.LeaveDtos.AnnualGrantView;
import com.glassehr.attendance.LeaveDtos.BalanceView;
import com.glassehr.attendance.LeaveDtos.CreateRequest;
import com.glassehr.attendance.LeaveDtos.DayView;
import com.glassehr.attendance.LeaveDtos.LeaveView;
import com.glassehr.attendance.LeaveDtos.TeamLeaveView;
import com.glassehr.attendance.LeaveDtos.TeamView;
import com.glassehr.attendance.LeaveDtos.TypeUsageView;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.AttendanceLeaveType;
import com.glassehr.code.AttendanceLeaveTypeRepository;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 휴가 신청·잔여 조회·캘린더·팀 현황(#34). 설계: docs/leave-request-design.md
 *
 * <ul>
 *   <li>휴가 종류는 근태코드 LEAVE_TYPE(처리방식 ANNUAL·COMPANY·UNPAID)과 attendance_leave_type 설정(사용 단위·유급·증빙·
 *       연간 한도)을 따른다.</li>
 *   <li>근로기준법 제60조 제5항: 연차는 근로자가 청구한 시기에 주고, 사업 운영에 막대한 지장이 있으면 사용자가 시기를 바꿀 수
 *       있다. 신청 → 공통 결재(LEAVE) → 승인되면 원장 USE 행, 반려(사유 필수)는 시기변경권 행사 기록({@link LeaveApprovalHandler}).</li>
 *   <li>휴가일은 기간 중 소정근로일만이다. 휴일·휴무일은 휴가일이 아니고 차감하지 않는다.</li>
 * </ul>
 */
@Service
public class LeaveService {

    /** 한 번에 신청할 수 있는 최대 달력 일수(운영 보호용, 법정 수치 아님). */
    static final int MAX_REQUEST_DAYS = 31;
    /** 캘린더·팀 현황 조회 최대 일수(운영 보호용). */
    static final int MAX_QUERY_DAYS = 93;
    /** 증빙 파일 최대 크기(운영 보호용). */
    static final int MAX_PROOF_BYTES = 10 * 1024 * 1024;

    private static final Set<LeaveRequest.Status> ACTIVE = Set.of(LeaveRequest.Status.IN_PROGRESS,
            LeaveRequest.Status.APPROVED);

    private final LeaveRequestRepository requests;
    private final LeaveRequestDayRepository days;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final AttendanceLeaveTypeRepository leaveTypes;
    private final WorkHoursService workHours;
    private final AnnualLeaveUsage annual;
    private final ApprovalService approvals;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public LeaveService(LeaveRequestRepository requests, LeaveRequestDayRepository days,
            EmployeeRepository employees, CommonCodeRepository codes, AttendanceLeaveTypeRepository leaveTypes,
            WorkHoursService workHours, AnnualLeaveUsage annual, ApprovalService approvals, WorkPeriodGuard periods) {
        this(requests, days, employees, codes, leaveTypes, workHours, annual, approvals, periods,
                Clock.system(PunchDtos.SEOUL));
    }

    LeaveService(LeaveRequestRepository requests, LeaveRequestDayRepository days, EmployeeRepository employees,
            CommonCodeRepository codes, AttendanceLeaveTypeRepository leaveTypes, WorkHoursService workHours,
            AnnualLeaveUsage annual, ApprovalService approvals, WorkPeriodGuard periods, Clock clock) {
        this.requests = requests;
        this.days = days;
        this.employees = employees;
        this.codes = codes;
        this.leaveTypes = leaveTypes;
        this.workHours = workHours;
        this.annual = annual;
        this.approvals = approvals;
        this.periods = periods;
        this.clock = clock;
    }

    /** 본인 휴가 신청. 검사를 통과하면 저장하고 결재로 올린다. */
    @Transactional
    public LeaveView request(AuthUser user, CreateRequest req) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 휴가를 신청할 수 있어요", List.of());
        }
        String enterCd = user.enterCd();
        long empId = user.empId();
        LocalDate start = req.startDate();
        LocalDate end = req.endDate();
        if (end.isBefore(start)) {
            throw AttendanceException.badRequest("종료일은 시작일과 같거나 뒤여야 해요");
        }
        if (ChronoUnit.DAYS.between(start, end) >= MAX_REQUEST_DAYS) {
            throw AttendanceException.badRequest("한 번에 " + MAX_REQUEST_DAYS + "일 이내로 신청해 주세요");
        }
        boolean half = req.unit() != LeaveRequest.Unit.DAY;
        if (half && !start.equals(end)) {
            throw AttendanceException.badRequest("반차는 하루만 신청할 수 있어요");
        }
        String reason = req.reason() == null || req.reason().isBlank() ? null : req.reason().strip();

        // 휴가 종류: 근태코드(LEAVE_TYPE)와 상세 설정(attendance_leave_type).
        CommonCode code = codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.LEAVE_TYPE, req.leaveTypeCode())
                .filter(CommonCode::isActive)
                .orElseThrow(() -> AttendanceException.badRequest("쓸 수 없는 휴가 종류예요: " + req.leaveTypeCode()));
        LeaveRequest.ProcessType process = processType(code);
        AttendanceLeaveType setting = leaveTypes.findByEnterCdAndCode(enterCd, code.getCode())
                .orElseThrow(() -> AttendanceException.conflict("휴가 종류 상세 설정이 없어요: " + code.getCode()));
        if (half ? !setting.isUnitHalfDay() : !setting.isUnitDay()) {
            throw AttendanceException.badRequest(code.getCodeName() + "은(는) " + (half ? "반차" : "종일")
                    + " 단위로 쓸 수 없어요");
        }
        boolean paid = paid(process, setting, code);
        LeaveRequest.Proof proof = proof(req.proof());
        if (setting.isProofRequired() && proof == null) {
            throw AttendanceException.badRequest(code.getCodeName() + "은(는) 증빙 파일을 함께 내야 해요");
        }

        // 근태 월 검토(REVIEW)부터 사원 신청을 받지 않는다(근태 정정과 같은 규칙, docs/common-parts-design.md 5.2).
        for (YearMonth m = YearMonth.from(start); !m.isAfter(YearMonth.from(end)); m = m.plusMonths(1)) {
            periods.requireBefore(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m, "REVIEW",
                    m + " 근태 월이 검토·마감 단계라 휴가 신청을 받지 않아요. 근태 담당자에게 문의해 주세요");
        }
        // 같은 사원의 신청을 사원 행 잠금으로 줄 세운다(같은 날 중복·잔여 동시 차감 방지).
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원을 찾을 수 없어요: " + empId));
        if (e.getHireDate() != null && start.isBefore(e.getHireDate())) {
            throw AttendanceException.conflict("입사일(" + e.getHireDate() + ") 전 날짜는 신청할 수 없어요");
        }
        if (e.getRetireDate() != null && end.isAfter(e.getRetireDate())) {
            throw AttendanceException.conflict("퇴직일(" + e.getRetireDate() + ") 뒤 날짜는 신청할 수 없어요");
        }

        List<PlannedDay> planned = plan(enterCd, empId, start, end, req.unit());
        Set<LocalDate> dates = new HashSet<>();
        planned.forEach(p -> dates.add(p.date()));
        List<LeaveRequest> overlapping = requests.findOverlapping(enterCd, List.of(empId), ACTIVE, start, end);
        if (!overlapping.isEmpty()) {
            for (LeaveRequestDay d : days.findDays(enterCd,
                    overlapping.stream().map(LeaveRequest::getRequestId).toList(), start, end)) {
                if (dates.contains(d.getLeaveDate())) {
                    throw AttendanceException.conflict(d.getLeaveDate() + "에 결재 중이거나 승인된 휴가가 있어요");
                }
            }
        }
        LeaveDays total = planned.stream().map(PlannedDay::days).reduce(LeaveDays.ZERO, LeaveDays::plus);
        if (process == LeaveRequest.ProcessType.ANNUAL) {
            checkAnnual(enterCd, empId, planned);
        } else if (setting.getAnnualLimitDays() != null) {
            checkLimit(enterCd, empId, code, setting.getAnnualLimitDays(), planned);
        }

        LeaveRequest saved = requests.saveAndFlush(new LeaveRequest(enterCd, empId, code.getCode(), process, paid,
                req.unit(), start, end, total.numerator(), total.denominator(), reason, proof, user.loginId(), now()));
        List<LeaveRequestDay> savedDays = days.saveAllAndFlush(planned.stream()
                .map(p -> new LeaveRequestDay(enterCd, saved.getRequestId(), p.date(), p.kind(), p.minutes(),
                        p.days().numerator(), p.days().denominator()))
                .toList());
        String title = code.getCodeName() + " " + start + (start.equals(end) ? "" : "~" + end)
                + (half ? " " + unitLabel(req.unit()) : "") + " (" + total + "일)";
        long approvalId = approvals.submit(enterCd, LeaveApprovalHandler.REQUEST_TYPE, saved.getRequestId(), title,
                empId);
        return view(saved, code.getCodeName(), approvalId, savedDays);
    }

    /** 한 사원의 [from, to]와 겹치는 신청(모든 상태). 본인이거나 전체 조회 권한이 있어야 한다. 개인 휴가 캘린더. */
    @Transactional(readOnly = true)
    public List<LeaveView> list(AuthUser user, long empId, LocalDate from, LocalDate to) {
        checkSelfOrAll(user, empId);
        checkRange(from, to);
        String enterCd = user.enterCd();
        requireEmployee(enterCd, empId);
        Map<String, String> names = new HashMap<>();
        return requests
                .findByEnterCdAndEmpIdAndStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDateDescRequestIdDesc(
                        enterCd, empId, to, from)
                .stream()
                .map(r -> view(r, typeName(enterCd, r.getLeaveTypeCode(), names), approvalId(r),
                        days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(enterCd, r.getRequestId())))
                .toList();
    }

    /** 잔여 조회: 연차 발생분별 잔여(결재 중 차감 후)와 약정·무급 휴가 종류별 올해 사용·한도. */
    @Transactional(readOnly = true)
    public BalanceView balance(AuthUser user, long empId) {
        checkSelfOrAll(user, empId);
        String enterCd = user.enterCd();
        requireEmployee(enterCd, empId);
        LocalDate today = LocalDate.now(clock.withZone(PunchDtos.SEOUL));
        List<Pool> ledger = annual.ledgerPools(enterCd, empId);
        Map<String, LeaveDays> afterPending = new HashMap<>();
        for (Pool p : annual.poolsAfterPending(enterCd, empId)) {
            afterPending.put(p.accrualKind + "|" + p.grantDate, p.remaining);
        }
        List<AnnualGrantView> grants = new ArrayList<>();
        LeaveDays usableToday = LeaveDays.ZERO;
        for (Pool p : ledger) {
            if (p.lastUsableDate.isBefore(today)) {
                continue;
            }
            LeaveDays remaining = afterPending.getOrDefault(p.accrualKind + "|" + p.grantDate, p.remaining);
            boolean usable = p.usableOn(today);
            if (usable) {
                usableToday = usableToday.plus(remaining);
            }
            grants.add(new AnnualGrantView(p.accrualKind, p.grantDate, p.lastUsableDate, p.accrued.toString(),
                    p.used.toString(), p.remaining.minus(remaining).toString(), remaining.toString(), usable));
        }
        List<TypeUsageView> types = new ArrayList<>();
        int year = today.getYear();
        for (CommonCode c : codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(enterCd, CodeGroups.LEAVE_TYPE)) {
            if (!c.isActive() || !("COMPANY".equals(c.getProcessType()) || "UNPAID".equals(c.getProcessType()))) {
                continue;
            }
            BigDecimal limit = leaveTypes.findByEnterCdAndCode(enterCd, c.getCode())
                    .map(AttendanceLeaveType::getAnnualLimitDays).orElse(null);
            LeaveDays used = usedInYear(enterCd, empId, c.getCode(), year);
            types.add(new TypeUsageView(c.getCode(), c.getCodeName(), c.getProcessType(), year, used.toString(),
                    limit == null ? null : limit.stripTrailingZeros().toPlainString(),
                    limit == null ? null : fromDecimal(limit).minus(used).toString()));
        }
        return new BalanceView(empId, today, usableToday.toString(), grants, types);
    }

    /**
     * 팀 휴가 현황: 한 부서 사원들의 [from, to] 결재 중·승인 휴가. 사유·증빙은 보이지 않는다.
     * deptId 가 없으면 본인 부서. 다른 부서는 관리 부서이거나 전체 조회 권한이 있어야 한다.
     */
    @Transactional(readOnly = true)
    public TeamView team(AuthUser user, Long deptIdParam, LocalDate from, LocalDate to) {
        checkRange(from, to);
        String enterCd = user.enterCd();
        Long ownDept = user.empId() == null ? null
                : employees.findByEnterCdAndEmpId(enterCd, user.empId()).map(Employee::getCurrentDeptId).orElse(null);
        Long deptId = deptIdParam != null ? deptIdParam : ownDept;
        if (deptId == null) {
            throw AttendanceException.badRequest("부서를 정해 주세요");
        }
        boolean allowed = deptId.equals(ownDept) || user.has(Permission.EMP_READ_ALL)
                || (user.managedDeptIds() != null && user.managedDeptIds().contains(deptId));
        if (!allowed) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "이 부서의 휴가 현황을 볼 권한이 없어요", List.of());
        }
        Map<Long, String> names = new TreeMap<>();
        for (Employee e : employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(enterCd, deptId)) {
            boolean inPeriod = (e.getHireDate() == null || !e.getHireDate().isAfter(to))
                    && (e.getRetireDate() == null || !e.getRetireDate().isBefore(from));
            if (inPeriod) {
                names.put(e.getEmpId(), e.getName());
            }
        }
        if (names.isEmpty()) {
            return new TeamView(deptId, from, to, List.of());
        }
        List<LeaveRequest> found = requests.findOverlapping(enterCd, names.keySet(), ACTIVE, from, to);
        Map<Long, List<LocalDate>> datesById = new HashMap<>();
        if (!found.isEmpty()) {
            for (LeaveRequestDay d : days.findDays(enterCd, found.stream().map(LeaveRequest::getRequestId).toList(),
                    from, to)) {
                datesById.computeIfAbsent(d.getRequestId(), k -> new ArrayList<>()).add(d.getLeaveDate());
            }
        }
        Map<String, String> typeNames = new HashMap<>();
        List<TeamLeaveView> rows = found.stream()
                .filter(r -> datesById.containsKey(r.getRequestId()))
                .map(r -> new TeamLeaveView(r.getRequestId(), r.getEmpId(), names.get(r.getEmpId()),
                        typeName(enterCd, r.getLeaveTypeCode(), typeNames), r.getLeaveUnit().name(),
                        r.getStartDate(), r.getEndDate(), r.getStatus().name(),
                        List.copyOf(datesById.get(r.getRequestId()))))
                .toList();
        return new TeamView(deptId, from, to, rows);
    }

    /** 증빙 파일. 신청자 본인, 전체 조회 권한자, 그 결재 문서의 결재자만. 다른 법인 신청은 404. */
    @Transactional(readOnly = true)
    public LeaveRequest proofOf(AuthUser user, long requestId) {
        LeaveRequest r = requests.findByEnterCdAndRequestId(user.enterCd(), requestId)
                .orElseThrow(() -> AttendanceException.notFound("휴가 신청이 없어요: " + requestId));
        ApprovalDoc doc = approvals.findByRequest(r.getEnterCd(), LeaveApprovalHandler.REQUEST_TYPE, requestId);
        boolean involved = user.empId() != null && doc != null && doc.involves(user.empId());
        if (!user.isSelf(r.getEmpId()) && !user.has(Permission.EMP_READ_ALL) && !involved) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "이 증빙을 볼 권한이 없어요", List.of());
        }
        if (!r.hasProof()) {
            throw AttendanceException.notFound("증빙 파일이 없어요: " + requestId);
        }
        r.getProofContent(); // LAZY 내용을 트랜잭션 안에서 읽는다.
        return r;
    }

    /** 기간 중 날마다 휴가일 계획. 소정근로일만(휴일·휴무일 제외). 근무유형이 없는 날이 있으면 409. */
    List<PlannedDay> plan(String enterCd, long empId, LocalDate start, LocalDate end, LeaveRequest.Unit unit) {
        List<PlannedDay> planned = new ArrayList<>();
        for (WorkHoursService.ScheduledDay s : workHours.scheduledDays(enterCd, empId, start, end)) {
            if (!s.patternAssigned()) {
                throw AttendanceException.conflict(s.date() + "에 배정된 근무유형이 없어 휴가일을 정할 수 없어요."
                        + " 근태 담당자에게 근무유형 배정을 요청해 주세요");
            }
            if (s.kind() != DayKind.WORKDAY) {
                continue; // 휴일·휴무일은 휴가일이 아니고 차감하지 않는다.
            }
            switch (unit) {
                case DAY -> planned.add(new PlannedDay(s.date(), LeaveKind.FULL_DAY, s.contractMinutes(),
                        LeaveDays.of(1)));
                // 반차: 차감 1/2일(docs/attendance-code-design.md 단위별 차감량), 휴가 분은 소정근로시간의 절반(분 단위 내림).
                case HALF_AM -> planned.add(new PlannedDay(s.date(), LeaveKind.HALF_DAY_AM, s.contractMinutes() / 2,
                        new LeaveDays(1, 2)));
                case HALF_PM -> planned.add(new PlannedDay(s.date(), LeaveKind.HALF_DAY_PM, s.contractMinutes() / 2,
                        new LeaveDays(1, 2)));
                default -> throw new IllegalStateException("단위: " + unit);
            }
        }
        if (planned.isEmpty()) {
            throw AttendanceException.badRequest("기간에 소정근로일이 없어요. 휴일·휴무일만 있는 기간은 신청할 수 없어요");
        }
        return planned;
    }

    record PlannedDay(LocalDate date, LeaveKind kind, int minutes, LeaveDays days) {
    }

    private void checkAnnual(String enterCd, long empId, List<PlannedDay> planned) {
        List<Day> wanted = planned.stream().map(p -> new Day(p.date(), p.days())).toList();
        AnnualLeaveAllocator.Result r = AnnualLeaveAllocator.allocate(annual.poolsAfterPending(enterCd, empId),
                wanted);
        if (!r.ok()) {
            throw AttendanceException.conflict("연차 잔여일수가 부족해요: " + r.shortDate() + "에 쓸 수 있는 연차가 "
                    + r.shortage() + "일 모자라요(결재 중인 신청 포함)");
        }
    }

    /** 연간 한도: 달력 연도(1월 1일~12월 31일)마다 결재 중·승인 일수 + 이번 신청 ≤ 한도. */
    private void checkLimit(String enterCd, long empId, CommonCode code, BigDecimal limit, List<PlannedDay> planned) {
        Map<Integer, LeaveDays> byYear = new TreeMap<>();
        planned.forEach(p -> byYear.merge(p.date().getYear(), p.days(), LeaveDays::plus));
        LeaveDays max = fromDecimal(limit);
        for (Map.Entry<Integer, LeaveDays> y : byYear.entrySet()) {
            LeaveDays after = usedInYear(enterCd, empId, code.getCode(), y.getKey()).plus(y.getValue());
            if (after.minus(max).signum() > 0) {
                throw AttendanceException.conflict(code.getCodeName() + " " + y.getKey() + "년 한도(" + max
                        + "일)를 넘어요. 결재 중·승인 포함 사용 후 " + after + "일");
            }
        }
    }

    private LeaveDays usedInYear(String enterCd, long empId, String code, int year) {
        LocalDate from = LocalDate.of(year, 1, 1);
        LocalDate to = LocalDate.of(year, 12, 31);
        List<LeaveRequest> found = requests.findByTypeOverlapping(enterCd, empId, code, ACTIVE, from, to);
        if (found.isEmpty()) {
            return LeaveDays.ZERO;
        }
        return days.findDays(enterCd, found.stream().map(LeaveRequest::getRequestId).toList(), from, to).stream()
                .map(d -> new LeaveDays(d.getDaysNum(), d.getDaysDen()))
                .reduce(LeaveDays.ZERO, LeaveDays::plus);
    }

    /** 한도(소수 일수, 예 0.5)를 정확한 분수로. */
    static LeaveDays fromDecimal(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        int scale = Math.max(s.scale(), 0);
        return new LeaveDays(s.movePointRight(scale).longValueExact(), BigDecimal.TEN.pow(scale).longValueExact());
    }

    private static LeaveRequest.ProcessType processType(CommonCode code) {
        String p = code.getProcessType();
        if ("ANNUAL".equals(p) || "COMPANY".equals(p) || "UNPAID".equals(p)) {
            return LeaveRequest.ProcessType.valueOf(p);
        }
        throw AttendanceException.badRequest(code.getCodeName() + "은(는) 이 화면에서 신청하지 않아요(법정휴가는 각 신청 화면)");
    }

    /** 연차는 유급휴가(근로기준법 제60조 제1항). 약정휴가는 설정, 무급휴가는 무급. */
    private static boolean paid(LeaveRequest.ProcessType process, AttendanceLeaveType setting, CommonCode code) {
        return switch (process) {
            case ANNUAL -> true;
            case UNPAID -> false;
            case COMPANY -> {
                if (setting.getPaid() == null) {
                    throw AttendanceException.conflict(code.getCodeName() + "의 유급 여부가 설정되지 않았어요");
                }
                yield setting.getPaid();
            }
        };
    }

    private static LeaveRequest.Proof proof(LeaveDtos.ProofUpload upload) {
        if (upload == null) {
            return null;
        }
        byte[] content;
        try {
            content = Base64.getDecoder().decode(upload.contentBase64());
        } catch (IllegalArgumentException ex) {
            throw AttendanceException.badRequest("증빙 파일 내용을 읽을 수 없어요");
        }
        if (content.length == 0) {
            throw AttendanceException.badRequest("빈 파일은 올릴 수 없어요");
        }
        if (content.length > MAX_PROOF_BYTES) {
            throw new AttendanceException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "증빙 파일은 " + (MAX_PROOF_BYTES / (1024 * 1024)) + "MB 이하만 올릴 수 있어요", List.of());
        }
        LaborAgreementService.FileKind kind = LaborAgreementService.FileKind.detect(content)
                .orElseThrow(() -> new AttendanceException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                        "증빙은 PDF·PNG·JPG 파일만 올릴 수 있어요", List.of()));
        return new LeaveRequest.Proof(LaborAgreementService.cleanName(upload.fileName(), kind), kind.contentType,
                content, LaborAgreementService.sha256(content));
    }

    private static void checkSelfOrAll(AuthUser user, long empId) {
        if (!user.isSelf(empId) && !user.has(Permission.EMP_READ_ALL)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "다른 사원의 휴가를 볼 권한이 없어요", List.of());
        }
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        if (to.isBefore(from) || ChronoUnit.DAYS.between(from, to) >= MAX_QUERY_DAYS) {
            throw AttendanceException.badRequest("기간은 시작일부터 " + MAX_QUERY_DAYS + "일 이내로 조회해 주세요");
        }
    }

    private void requireEmployee(String enterCd, long empId) {
        if (employees.findByEnterCdAndEmpId(enterCd, empId).isEmpty()) {
            throw AttendanceException.notFound("사원이 없어요: " + empId);
        }
    }

    private String typeName(String enterCd, String code, Map<String, String> cache) {
        return cache.computeIfAbsent(code, c -> codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.LEAVE_TYPE, c)
                .map(CommonCode::getCodeName).orElse(c));
    }

    private Long approvalId(LeaveRequest r) {
        ApprovalDoc d = approvals.findByRequest(r.getEnterCd(), LeaveApprovalHandler.REQUEST_TYPE, r.getRequestId());
        return d == null ? null : d.getApprovalId();
    }

    static LeaveView view(LeaveRequest r, String typeName, Long approvalId, List<LeaveRequestDay> leaveDays) {
        return new LeaveView(r.getRequestId(), r.getEmpId(), r.getLeaveTypeCode(), typeName, r.getProcessType().name(),
                r.isPaid(), r.getLeaveUnit().name(), r.getStartDate(), r.getEndDate(), r.getDaysNum(), r.getDaysDen(),
                new LeaveDays(r.getDaysNum(), r.getDaysDen()).toString(), r.getReason(), r.getStatus().name(),
                r.getRejectReason(), r.hasProof(), r.getProofFileName(), r.getRequestedAt(), r.getDecidedAt(),
                approvalId,
                leaveDays.stream().map(d -> new DayView(d.getLeaveDate(), d.getLeaveKind().name(), d.getLeaveMinutes(),
                        new LeaveDays(d.getDaysNum(), d.getDaysDen()).toString())).toList());
    }

    private static String unitLabel(LeaveRequest.Unit unit) {
        return unit == LeaveRequest.Unit.HALF_AM ? "오전 반차" : "오후 반차";
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }
}
