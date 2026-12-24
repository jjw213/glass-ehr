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
import com.glassehr.familyleave.FamilyLeaveService;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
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

    /** 출산전후휴가 한 신청의 최대 달력 일수(운영 보호용, 법정 수치 아님. 법정 총일수는 legal_rate 로 검사). */
    static final int MAX_STATUTORY_SPAN_DAYS = 366;

    /** 법정휴가 근태코드(V041 LEAVE_TYPE, 처리방식 STATUTORY) 중 이 화면이 받는 것(#36). */
    static final String MATERNITY = "MATERNITY";
    static final String SPOUSE_MATERNITY = "SPOUSE_MATERNITY";
    static final String MENSTRUAL = "MENSTRUAL";
    static final String FAMILY_CARE = "FAMILY_CARE";
    private static final Set<String> STATUTORY_CODES = Set.of(MATERNITY, SPOUSE_MATERNITY, MENSTRUAL, FAMILY_CARE);
    /** 같은 출산의 이전 신청을 찾는 범위(운영 보호용). */
    private static final int SAME_BIRTH_SEARCH_YEARS = 2;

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
    private final StatutoryLeaveLegalRates statutoryRates;
    private final FamilyLeaveService familyLeave;
    private final LeaveGrantService grants;
    private final AttendanceTypeRequestRepository typeRequests;
    private final Clock clock;

    @Autowired
    public LeaveService(LeaveRequestRepository requests, LeaveRequestDayRepository days,
            EmployeeRepository employees, CommonCodeRepository codes, AttendanceLeaveTypeRepository leaveTypes,
            WorkHoursService workHours, AnnualLeaveUsage annual, ApprovalService approvals, WorkPeriodGuard periods,
            StatutoryLeaveLegalRates statutoryRates, @Lazy FamilyLeaveService familyLeave,
            LeaveGrantService grants, AttendanceTypeRequestRepository typeRequests) {
        this(requests, days, employees, codes, leaveTypes, workHours, annual, approvals, periods, statutoryRates,
                familyLeave, grants, typeRequests, Clock.system(PunchDtos.SEOUL));
    }

    LeaveService(LeaveRequestRepository requests, LeaveRequestDayRepository days, EmployeeRepository employees,
            CommonCodeRepository codes, AttendanceLeaveTypeRepository leaveTypes, WorkHoursService workHours,
            AnnualLeaveUsage annual, ApprovalService approvals, WorkPeriodGuard periods,
            StatutoryLeaveLegalRates statutoryRates, FamilyLeaveService familyLeave, LeaveGrantService grants,
            AttendanceTypeRequestRepository typeRequests, Clock clock) {
        this.typeRequests = typeRequests;
        this.grants = grants;
        this.statutoryRates = statutoryRates;
        this.familyLeave = familyLeave;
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
        // 출산전후휴가는 연속한 달력일로 쓰는 휴가라 일수 상한을 legal_rate 총일수로 검사한다(checkMaternity).
        if (!MATERNITY.equals(req.leaveTypeCode()) && ChronoUnit.DAYS.between(start, end) >= MAX_REQUEST_DAYS) {
            throw AttendanceException.badRequest("한 번에 " + MAX_REQUEST_DAYS + "일 이내로 신청해 주세요");
        }
        if (req.unit() == LeaveRequest.Unit.HOUR) {
            // 시간 단위는 지금 외부 근태 가져오기(#357)만 넣는다. 신청 화면의 시간 단위 신청은 따로 만든다.
            throw AttendanceException.badRequest("시간 단위 휴가는 아직 신청할 수 없어요");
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
        if (process == LeaveRequest.ProcessType.STATUTORY && !STATUTORY_CODES.contains(code.getCode())) {
            throw AttendanceException.badRequest(code.getCodeName() + "은(는) 이 화면에서 신청하지 않아요");
        }
        if (MATERNITY.equals(code.getCode()) && ChronoUnit.DAYS.between(start, end) >= MAX_STATUTORY_SPAN_DAYS) {
            throw AttendanceException.badRequest("한 번에 " + MAX_STATUTORY_SPAN_DAYS + "일 이내로 신청해 주세요");
        }
        if (req.birth() != null && !MATERNITY.equals(code.getCode()) && !SPOUSE_MATERNITY.equals(code.getCode())) {
            throw AttendanceException.badRequest("출산 정보는 출산전후휴가·배우자 출산휴가에만 넣어요");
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
        // 근태 구분 신청(#374)과 같은 겹침 규칙을 휴가 쪽에서도 검사한다 — 신청 순서와 관계없이 거부(#397 리뷰).
        for (AttendanceTypeRequest t : typeRequests.findOverlapping(enterCd, empId, start, end,
                AttendanceTypeRequestService.ACTIVE)) {
            for (PlannedDay p : planned) {
                if (!p.date().isBefore(t.getFromDate()) && !p.date().isAfter(t.getToDate())
                        && AttendanceTypeRequestService.leaveOverlaps(p.kind(), t.getUnit(), t.getHalfPart())) {
                    throw AttendanceException.conflict(p.date() + "에 결재 중이거나 승인된 근태 구분 신청과 겹쳐요");
                }
            }
        }
        // 외부 근태 가져오기(#357)로 넣은 근태 구분(attendance_type_use)도 같은 기준으로 본다 — 가져온 뒤 신청해도 거부해야
        // 집계가 휴가 구간을 근태 구분 근무로 다시 채우지 않는다(#399 리뷰). 가져온 시간 단위는 시각이 없어 그날 모두 겹친다.
        for (DailyWorkSummaryMapper.TypeUse u : workHours.typeUses(enterCd, empId, start, end)) {
            for (PlannedDay p : planned) {
                if (p.date().equals(u.workDate()) && AttendanceTypeRequestService.leaveOverlaps(p.kind(),
                        ExternalAttendanceImportTarget.recognitionUnit(u.useUnit()),
                        ExternalAttendanceImportTarget.halfPart(u.useUnit()))) {
                    throw AttendanceException.conflict(p.date() + "에 외부 근태 가져오기로 넣은 근태 구분과 겹쳐요");
                }
            }
        }
        LeaveDays total = planned.stream().map(PlannedDay::days).reduce(LeaveDays.ZERO, LeaveDays::plus);
        checkConsecutive(enterCd, empId, code, setting, planned.getFirst().date(), planned.getLast().date(), total,
                null);
        List<Boolean> paidDays;
        LeaveRequest.BirthInfo birth = null;
        if (process == LeaveRequest.ProcessType.ANNUAL) {
            checkAnnual(enterCd, empId, planned);
            paidDays = Collections.nCopies(planned.size(), paid);
        } else if (process == LeaveRequest.ProcessType.STATUTORY) {
            // 근로기준법 제73조(여성 근로자의 청구)·제74조(임신 중의 여성): 대상 성별은 휴가 종류 설정(gender_limit).
            if (setting.getGenderLimit() != null && !setting.getGenderLimit().equals(e.getGender())) {
                throw AttendanceException.badRequest(code.getCodeName() + "은(는) 신청 대상 근로자가 아니에요("
                        + setting.getLegalBasis() + ")");
            }
            Statutory st = switch (code.getCode()) {
                case MATERNITY -> checkMaternity(enterCd, empId, req.birth(), start, end, planned);
                case SPOUSE_MATERNITY -> checkSpouse(enterCd, empId, req.birth(), start, end, planned);
                case MENSTRUAL -> checkMenstrual(enterCd, empId, e, setting, planned);
                default -> checkFamilyCare(enterCd, empId, setting, start, planned);
            };
            paidDays = st.paidDays();
            birth = st.birth();
            paid = paidDays.contains(Boolean.TRUE);
        } else {
            if (setting.getAnnualLimitDays() != null) {
                checkLimit(enterCd, empId, code, setting.getAnnualLimitDays(), planned);
            }
            // 발생 규칙·부여가 있는 회사 휴가는 회사 휴가 원장 잔여도 본다(#160). 승인 때 원장에 사용을 남긴다.
            if (grants.managed(enterCd, code.getCode())) {
                grants.check(enterCd, empId, code, planned.stream().map(p -> new Day(p.date(), p.days())).toList());
            }
            paidDays = Collections.nCopies(planned.size(), paid);
        }

        LeaveRequest draft = new LeaveRequest(enterCd, empId, code.getCode(), process, paid,
                req.unit(), start, end, total.numerator(), total.denominator(), reason, proof, user.loginId(), now());
        if (birth != null) {
            draft.setBirthInfo(birth);
        }
        LeaveRequest saved = requests.saveAndFlush(draft);
        List<LeaveRequestDay> toSave = new ArrayList<>();
        for (int i = 0; i < planned.size(); i++) {
            PlannedDay p = planned.get(i);
            toSave.add(new LeaveRequestDay(enterCd, saved.getRequestId(), p.date(), p.kind(), p.minutes(),
                    p.days().numerator(), p.days().denominator(), paidDays.get(i)));
        }
        List<LeaveRequestDay> savedDays = days.saveAllAndFlush(toSave);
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
        Map<String, Optional<AttendanceLeaveType>> settings = new HashMap<>();
        // 휴가 종류 이름·사유는 본인·그 결재 문서의 결재선·인사담당자(전체 조회 권한)만 실제 값을 본다. 다른 팀원에게는
        // 종류별 '팀원에게 보일 이름'(V091 display_name, 법정휴가·병가 기본 '휴가')을, 사유는 숨김 설정이 꺼진 종류만 보인다(#162).
        List<TeamLeaveView> rows = found.stream()
                .filter(r -> datesById.containsKey(r.getRequestId()))
                .map(r -> {
                    Optional<AttendanceLeaveType> s = settings.computeIfAbsent(r.getLeaveTypeCode(),
                            c -> leaveTypes.findByEnterCdAndCode(enterCd, c));
                    String actual = typeName(enterCd, r.getLeaveTypeCode(), typeNames);
                    boolean privileged = canSeeDetails(user, r);
                    String name = privileged ? actual : s.map(t -> t.publicName(actual)).orElse(actual);
                    boolean showReason = privileged || s.map(t -> !t.isHideReason()).orElse(false);
                    return new TeamLeaveView(r.getRequestId(), r.getEmpId(), names.get(r.getEmpId()), name,
                            r.getLeaveUnit().name(), r.getStartDate(), r.getEndDate(), r.getStatus().name(),
                            List.copyOf(datesById.get(r.getRequestId())), showReason ? r.getReason() : null);
                })
                .toList();
        return new TeamView(deptId, from, to, rows);
    }

    /** 실제 휴가 이름·사유를 볼 수 있는 사람: 신청자 본인, 인사담당자(전체 조회 권한), 그 결재 문서의 결재선. */
    private boolean canSeeDetails(AuthUser user, LeaveRequest r) {
        if (user.isSelf(r.getEmpId()) || user.has(Permission.EMP_READ_ALL)) {
            return true;
        }
        if (user.empId() == null) {
            return false;
        }
        ApprovalDoc doc = approvals.findByRequest(r.getEnterCd(), LeaveApprovalHandler.REQUEST_TYPE, r.getRequestId());
        return doc != null && doc.involves(user.empId());
    }

    /**
     * 휴가 종류별 최소·최대 연속 사용 일수(V091, 회사 운영 설정이며 법정 수치가 아니다). 같은 종류의 결재 중·승인 신청과
     * 사이에 소정근로일이 없이 이어지면(주말·휴일만 끼면) 한 번의 연속 사용으로 합쳐 센다. 일수는 휴가일(소정근로일) 기준.
     */
    void checkConsecutive(LeaveRequest request) {
        CommonCode code = codes.findByEnterCdAndGroupCodeAndCode(request.getEnterCd(), CodeGroups.LEAVE_TYPE,
                request.getLeaveTypeCode()).orElseThrow(() -> new IllegalStateException("휴가 종류가 없어요: "
                        + request.getLeaveTypeCode()));
        AttendanceLeaveType setting = leaveTypes.findByEnterCdAndCode(request.getEnterCd(), request.getLeaveTypeCode())
                .orElseThrow(() -> new IllegalStateException("휴가 종류 상세 설정이 없어요: "
                        + request.getLeaveTypeCode()));
        List<LeaveRequestDay> requestDays = days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(request.getEnterCd(),
                request.getRequestId());
        if (requestDays.isEmpty()) {
            return;
        }
        checkConsecutive(request.getEnterCd(), request.getEmpId(), code, setting,
                requestDays.getFirst().getLeaveDate(), requestDays.getLast().getLeaveDate(),
                new LeaveDays(request.getDaysNum(), request.getDaysDen()), request.getRequestId());
    }

    /** 상태 변경으로 빠지는 신청과 직접 이어져 있던 활성 구간만 최소 연속 일수를 계속 충족해야 한다. */
    void checkConsecutiveAfterRemoval(LeaveRequest removed) {
        List<LeaveRequestDay> removedDays = days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(removed.getEnterCd(),
                removed.getRequestId());
        if (removedDays.isEmpty()) {
            return;
        }
        LocalDate removedFirst = removedDays.getFirst().getLeaveDate();
        LocalDate removedLast = removedDays.getLast().getLeaveDate();
        List<LeaveRequest> affected = requests.findByTypeOverlapping(removed.getEnterCd(), removed.getEmpId(),
                removed.getLeaveTypeCode(), ACTIVE, removed.getStartDate().minusDays(MAX_QUERY_DAYS),
                removed.getEndDate().plusDays(MAX_QUERY_DAYS));
        if (affected.isEmpty()) {
            return;
        }
        Map<Long, List<LocalDate>> leaveDates = days.findDays(removed.getEnterCd(),
                affected.stream().map(LeaveRequest::getRequestId).toList(),
                removedFirst.minusDays(MAX_QUERY_DAYS), removedLast.plusDays(MAX_QUERY_DAYS)).stream()
                .collect(Collectors.groupingBy(LeaveRequestDay::getRequestId,
                        Collectors.mapping(LeaveRequestDay::getLeaveDate, Collectors.toList())));
        affected.stream().filter(r -> {
            List<LocalDate> actual = leaveDates.get(r.getRequestId());
            if (actual == null || actual.isEmpty()) {
                return false;
            }
            LocalDate first = actual.getFirst();
            LocalDate last = actual.getLast();
            return last.isBefore(removedFirst) && noWorkdayBetween(removed.getEnterCd(), removed.getEmpId(),
                    last.plusDays(1), removedFirst.minusDays(1))
                    || first.isAfter(removedLast) && noWorkdayBetween(removed.getEnterCd(), removed.getEmpId(),
                            removedLast.plusDays(1), first.minusDays(1));
        }).forEach(this::checkConsecutive);
    }

    private void checkConsecutive(String enterCd, long empId, CommonCode code, AttendanceLeaveType setting,
            LocalDate requestedFirst, LocalDate requestedLast, LeaveDays requested, Long excludedRequestId) {
        BigDecimal min = setting.getMinConsecutiveDays();
        BigDecimal max = setting.getMaxConsecutiveDays();
        if (min == null && max == null) {
            return;
        }
        LeaveDays run = requested;
        LocalDate first = requestedFirst;
        LocalDate last = requestedLast;
        Set<Long> included = new HashSet<>();
        if (excludedRequestId != null) {
            included.add(excludedRequestId);
        }
        boolean grown = true;
        while (grown) {
            grown = false;
            LocalDate queryFrom = first.minusDays(MAX_QUERY_DAYS);
            LocalDate queryTo = last.plusDays(MAX_QUERY_DAYS);
            List<LeaveRequest> near = requests.findByTypeOverlapping(enterCd, empId, code.getCode(), ACTIVE,
                    queryFrom, queryTo);
            Map<Long, List<LocalDate>> leaveDates = near.isEmpty() ? Map.of() : days.findDays(enterCd,
                    near.stream().map(LeaveRequest::getRequestId).toList(), queryFrom, queryTo).stream()
                    .collect(Collectors.groupingBy(LeaveRequestDay::getRequestId,
                            Collectors.mapping(LeaveRequestDay::getLeaveDate, Collectors.toList())));
            for (LeaveRequest r : near) {
                if (included.contains(r.getRequestId())) {
                    continue;
                }
                List<LocalDate> actual = leaveDates.get(r.getRequestId());
                if (actual == null || actual.isEmpty()) {
                    continue;
                }
                LocalDate priorFirst = actual.getFirst();
                LocalDate priorLast = actual.getLast();
                boolean before = priorLast.isBefore(first) && noWorkdayBetween(enterCd, empId,
                        priorLast.plusDays(1), first.minusDays(1));
                boolean after = priorFirst.isAfter(last) && noWorkdayBetween(enterCd, empId,
                        last.plusDays(1), priorFirst.minusDays(1));
                if (before || after) {
                    run = run.plus(new LeaveDays(r.getDaysNum(), r.getDaysDen()));
                    included.add(r.getRequestId());
                    first = before ? priorFirst : first;
                    last = after ? priorLast : last;
                    grown = true;
                }
            }
        }
        if (max != null && run.minus(fromDecimal(max)).signum() > 0) {
            throw AttendanceException.conflict(code.getCodeName() + "은(는) 한 번에 " + max.stripTrailingZeros()
                    .toPlainString() + "일까지 이어서 쓸 수 있어요. 이어진 신청 포함 " + run + "일(" + first + "~" + last + ")");
        }
        if (min != null && run.minus(fromDecimal(min)).signum() < 0) {
            throw AttendanceException.badRequest(code.getCodeName() + "은(는) 한 번에 " + min.stripTrailingZeros()
                    .toPlainString() + "일 이상 이어서 써야 해요. 이어진 신청 포함 " + run + "일");
        }
    }

    /** [from, to] 사이에 소정근로일이 없는가(빈 구간이면 true). 근무유형이 없는 날은 이어지지 않은 것으로 본다. */
    private boolean noWorkdayBetween(String enterCd, long empId, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            return true;
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_REQUEST_DAYS) {
            return false;
        }
        return workHours.scheduledDays(enterCd, empId, from, to).stream()
                .allMatch(s -> s.patternAssigned() && s.kind() != DayKind.WORKDAY);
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

    // ------------------------------------------------------------------ 법정휴가(#36)

    /** 법정휴가 검사 결과: 휴가일별 유급 여부(planned 순서)와 저장할 출산 정보. */
    private record Statutory(List<Boolean> paidDays, LeaveRequest.BirthInfo birth) {
    }

    /**
     * 출산전후휴가. 근로기준법 제74조 제1항(총일수·출산 후 최소 일수, legal_rate), 제2항·시행령 제43조(산전 분할 사유),
     * 제4항(최초 유급 일수, legal_rate). 일수는 연속한 달력일이고 같은 출산예정일의 결재 중·승인 신청과 합산한다.
     * 기준값은 실제 출산일(출산 전이면 출산예정일) 기준(tests/legal-fixtures/maternity-leave.csv).
     */
    private Statutory checkMaternity(String enterCd, long empId, LeaveDtos.BirthInput in, LocalDate start,
            LocalDate end, List<PlannedDay> planned) {
        if (in == null || in.dueDate() == null) {
            throw AttendanceException.badRequest("출산전후휴가는 출산예정일을 넣어야 해요");
        }
        boolean multiple = Boolean.TRUE.equals(in.multipleBirth());
        boolean premature = Boolean.TRUE.equals(in.premature());
        if (premature && in.birthDate() == null) {
            throw AttendanceException.badRequest("미숙아 출산전후휴가는 실제 출산일을 넣어야 해요");
        }
        LocalDate base = in.birthDate() != null ? in.birthDate() : in.dueDate();
        long priorDays = 0;
        long priorPrenatal = 0;
        long priorPostnatal = 0;
        for (LeaveRequest r : sameBirth(enterCd, empId, MATERNITY, in, -1)) {
            priorDays += ChronoUnit.DAYS.between(r.getStartDate(), r.getEndDate()) + 1;
            priorPrenatal += daysOnOrBefore(r.getStartDate(), r.getEndDate(), base);
            priorPostnatal += daysAfter(r.getStartDate(), r.getEndDate(), base);
        }
        long postnatal = priorPostnatal + daysAfter(start, end, base);
        StatutoryLeaveRules.MaternityResult r = StatutoryLeaveRules.maternity(statutoryRates.maternity(base), multiple,
                premature, in.prenatalSplitReason(), (int) postnatal);
        long after = priorDays + ChronoUnit.DAYS.between(start, end) + 1;
        if (after > r.totalDays()) {
            throw AttendanceException.conflict("출산전후휴가는 출산 전후를 통틀어 " + r.totalDays()
                    + "일이에요(근로기준법 제74조 제1항). 결재 중·승인 포함 " + after + "일");
        }
        long prenatal = priorPrenatal + daysOnOrBefore(start, end, base);
        if (prenatal > r.totalDays() - r.postnatalMinDays()) {
            throw AttendanceException.conflict("출산 후 휴가가 " + r.postnatalMinDays()
                    + "일 이상 남도록 출산 전에는 " + (r.totalDays() - r.postnatalMinDays())
                    + "일까지만 쓸 수 있어요(근로기준법 제74조 제1항)");
        }
        if (!end.isBefore(base)) {
            if (!r.postnatalSatisfied()) {
                throw AttendanceException.conflict("출산 후 휴가기간이 " + r.postnatalMinDays() + "일 이상이어야 해요"
                        + "(근로기준법 제74조 제1항). 지금 " + postnatal + "일");
            }
        } else if (in.prenatalSplitReason() == null) {
            throw AttendanceException.badRequest("출산 전에 나누어 쓰려면 분할 사유를 골라 주세요"
                    + "(근로기준법 제74조 제2항, 시행령 제43조 제1항)");
        }
        int paidLimit = statutoryRates.maternityPaidDays(base, multiple);
        final long before = priorDays;
        List<Boolean> paid = planned.stream()
                .map(p -> before + ChronoUnit.DAYS.between(start, p.date()) < paidLimit).toList();
        return new Statutory(paid, new LeaveRequest.BirthInfo(in.dueDate(), in.birthDate(), multiple, premature,
                in.prenatalSplitReason()));
    }

    /**
     * 배우자 출산휴가. 남녀고용평등법 제18조의2 제1항(휴가 일수·유급 일수), 제3항(청구 기한·출산 전 사용 시작),
     * 제4항(분할 횟수). 수치는 모두 legal_rate(사용 시작일 기준), 정답은 tests/legal-fixtures/spouse-maternity-leave.csv.
     */
    private Statutory checkSpouse(String enterCd, long empId, LeaveDtos.BirthInput in, LocalDate start,
            LocalDate end, List<PlannedDay> planned) {
        if (in == null || (in.dueDate() == null && in.birthDate() == null)) {
            throw AttendanceException.badRequest("배우자 출산휴가는 배우자의 출산일이나 출산예정일을 넣어야 해요");
        }
        if (in.multipleBirth() != null || in.premature() != null || in.prenatalSplitReason() != null) {
            throw AttendanceException.badRequest("배우자 출산휴가에는 출산일·출산예정일만 넣어요");
        }
        StatutoryLeaveRules.SpouseRates rates = statutoryRates.spouse(start);
        if (in.birthDate() != null) {
            StatutoryLeaveRules.SpouseRates birthRates = statutoryRates.spouse(in.birthDate());
            if (birthRates.claimDays() < rates.claimDays()) {
                LocalDate revisedFrom = statutoryRates.spouseClaimDaysEffectiveFrom(start);
                // 법률 제20521호 부칙 제2조: 시행 당시 종전 청구기한이 남은 경우에만 개정 규정을 적용한다.
                if (ChronoUnit.DAYS.between(in.birthDate(), revisedFrom) > birthRates.claimDays()) {
                    throw AttendanceException.conflict("배우자 출산휴가는 출산 당시 청구기한인 "
                            + birthRates.claimDays() + "일이 개정 시행 전에 지났어요(법률 제20521호 부칙 제2조)");
                }
            }
        }
        List<LeaveRequest> prior = sameBirth(enterCd, empId, SPOUSE_MATERNITY, in, rates.claimDays());
        LeaveDays used = prior.stream().map(r -> new LeaveDays(r.getDaysNum(), r.getDaysDen()))
                .reduce(LeaveDays.ZERO, LeaveDays::plus);
        LeaveDays requested = planned.stream().map(PlannedDay::days).reduce(LeaveDays.ZERO, LeaveDays::plus);
        StatutoryLeaveRules.SpouseCheck c = StatutoryLeaveRules.spouse(rates, in.dueDate(), in.birthDate(), start,
                end, used, prior.size(), requested);
        String msg = switch (c) {
            case OK -> null;
            case NO_BIRTH_INFO -> "배우자의 출산일이나 출산예정일을 넣어야 해요";
            case PRENATAL_NOT_ALLOWED -> start + " 기준으로는 출산 전에 배우자 출산휴가를 쓸 수 없어요"
                    + "(남녀고용평등법 제18조의2 제3항). 출산일을 넣어 주세요";
            case PRENATAL_TOO_EARLY -> "출산 전에는 출산예정일 " + rates.prenatalStartDays()
                    + "일 전부터 쓸 수 있어요(남녀고용평등법 제18조의2 제3항)";
            case ACTUAL_BIRTH_REQUIRED -> "출산예정일이 지난 휴가에는 실제 출산일을 넣어 주세요"
                    + "(남녀고용평등법 제18조의2 제3항)";
            case CLAIM_EXPIRED -> "배우자 출산휴가는 출산한 날부터 " + rates.claimDays()
                    + "일 안에 써야 해요(남녀고용평등법 제18조의2 제3항)";
            case SPLIT_EXCEEDED -> "배우자 출산휴가는 " + rates.splitCount()
                    + "회까지 나누어 쓸 수 있어요(남녀고용평등법 제18조의2 제4항)";
            case DAYS_EXCEEDED -> "배우자 출산휴가는 " + rates.days() + "일이에요(남녀고용평등법 제18조의2 제1항). 결재 중·승인 포함 "
                    + used.plus(requested) + "일";
        };
        if (msg != null) {
            throw AttendanceException.conflict(msg);
        }
        LeaveDays paidLimit = LeaveDays.of(statutoryRates.spousePaidDays(start));
        return new Statutory(cumulativePaid(used, planned, paidLimit),
                new LeaveRequest.BirthInfo(in.dueDate(), in.birthDate(), null, null, null));
    }

    /** 생리휴가. 근로기준법 제73조: 여성 근로자가 청구하면 월 일수(legal_rate)만큼. 법정 유급 규정이 없어 유급은 회사 설정. */
    private Statutory checkMenstrual(String enterCd, long empId, Employee e, AttendanceLeaveType setting,
            List<PlannedDay> planned) {
        Map<YearMonth, LeaveDays> byMonth = new TreeMap<>();
        planned.forEach(p -> byMonth.merge(YearMonth.from(p.date()), p.days(), LeaveDays::plus));
        for (Map.Entry<YearMonth, LeaveDays> m : byMonth.entrySet()) {
            int limit = statutoryRates.menstrualDaysPerMonth(m.getKey().atDay(1));
            LeaveDays used = usedInRange(enterCd, empId, MENSTRUAL, m.getKey().atDay(1), m.getKey().atEndOfMonth());
            verdict(StatutoryLeaveRules.menstrual(limit, "F".equals(e.getGender()), used, m.getValue()), "생리휴가",
                    m.getKey() + " 월 " + limit + "일", "근로기준법 제73조");
        }
        return new Statutory(Collections.nCopies(planned.size(), Boolean.TRUE.equals(setting.getPaid())), null);
    }

    /**
     * 가족돌봄휴가. 남녀고용평등법 제22조의2 제2항·제4항 제2호: 연간 일수(legal_rate), 일 단위, 가족돌봄휴직과 합쳐 연간
     * 휴직 일수(legal_rate) 이내. 연간은 1월 1일~12월 31일. 유급 일수는 legal_rate(미등록이면 0), 회사 설정이 유급이면 유급.
     */
    private Statutory checkFamilyCare(String enterCd, long empId, AttendanceLeaveType setting, LocalDate start,
            List<PlannedDay> planned) {
        Map<Integer, LeaveDays> byYear = new TreeMap<>();
        planned.forEach(p -> byYear.merge(p.date().getYear(), p.days(), LeaveDays::plus));
        Map<Integer, LeaveDays> usedByYear = new HashMap<>();
        for (Map.Entry<Integer, LeaveDays> y : byYear.entrySet()) {
            LocalDate on = y.getKey() == start.getYear() ? start : LocalDate.of(y.getKey(), 1, 1);
            int limit = statutoryRates.familyCareDaysPerYear(on);
            int combined = statutoryRates.familyCareLeaveOfAbsenceDaysPerYear(on);
            LeaveDays used = usedInYear(enterCd, empId, FAMILY_CARE, y.getKey());
            usedByYear.put(y.getKey(), used);
            int leaveOfAbsence = familyLeave.familyCareLeaveOfAbsenceDays(enterCd, empId, y.getKey());
            verdict(StatutoryLeaveRules.familyCare(limit, combined, used, leaveOfAbsence, y.getValue()), "가족돌봄휴가",
                    y.getKey() + "년 " + limit + "일(가족돌봄휴직과 합쳐 " + combined + "일)", "남녀고용평등법 제22조의2 제4항");
        }
        if (Boolean.TRUE.equals(setting.getPaid())) {
            return new Statutory(Collections.nCopies(planned.size(), true), null);
        }
        List<Boolean> paid = new ArrayList<>();
        Map<Integer, LeaveDays> running = new HashMap<>(usedByYear);
        for (PlannedDay p : planned) {
            int year = p.date().getYear();
            LeaveDays after = running.get(year).plus(p.days());
            running.put(year, after);
            paid.add(after.minus(LeaveDays.of(statutoryRates.familyCarePaidDays(p.date()))).signum() <= 0);
        }
        return new Statutory(paid, null);
    }

    private static void verdict(StatutoryLeaveRules.Verdict v, String name, String limit, String basis) {
        switch (v) {
            case OK -> {
            }
            case NOT_ELIGIBLE -> throw AttendanceException.badRequest(name + " 신청 대상 근로자가 아니에요(" + basis + ")");
            case LIMIT_EXCEEDED, COMBINED_LIMIT_EXCEEDED -> throw AttendanceException.conflict(
                    name + " 한도(" + limit + ")를 넘어요. 결재 중·승인 포함(" + basis + ")");
            case NOT_WHOLE_DAY -> throw AttendanceException.badRequest(name + "는 하루 단위로 써요(" + basis + ")");
        }
    }

    /** 이전 사용 일수 + 날마다 누적이 유급 한도 이내인 날만 유급. */
    private static List<Boolean> cumulativePaid(LeaveDays used, List<PlannedDay> planned, LeaveDays limit) {
        List<Boolean> out = new ArrayList<>();
        LeaveDays running = used;
        for (PlannedDay p : planned) {
            running = running.plus(p.days());
            out.add(running.minus(limit).signum() <= 0);
        }
        return out;
    }

    /** 같은 출산(출산일이 같거나 출산예정일이 같은)의 결재 중·승인 신청. */
    private List<LeaveRequest> sameBirth(String enterCd, long empId, String code, LeaveDtos.BirthInput in,
            int claimDays) {
        LocalDate ref = in.birthDate() != null ? in.birthDate() : in.dueDate();
        return requests.findByTypeOverlapping(enterCd, empId, code, ACTIVE, ref.minusYears(SAME_BIRTH_SEARCH_YEARS),
                        ref.plusYears(SAME_BIRTH_SEARCH_YEARS)).stream()
                .filter(r -> (in.birthDate() != null && in.birthDate().equals(r.getBirthDate()))
                        || (in.dueDate() != null && in.dueDate().equals(r.getDueDate()))
                        // 예정일로 먼저 쓴 뒤 실제 출산일을 넣어 신청해도 같은 출산의 누적 한도를 유지한다.
                        || sameExpectedAndActualBirth(in.birthDate(), r.getDueDate(), claimDays)
                        || sameExpectedAndActualBirth(r.getBirthDate(), in.dueDate(), claimDays))
                .toList();
    }

    private static boolean sameExpectedAndActualBirth(LocalDate birthDate, LocalDate dueDate, int claimDays) {
        return claimDays >= 0 && birthDate != null && dueDate != null
                && Math.abs(ChronoUnit.DAYS.between(dueDate, birthDate)) <= claimDays;
    }

    /** [s, e] 중 base 이전·당일 달력일 수(출산 전 휴가, 출산일은 산전에 센다: 산후는 다음 날부터). */
    private static long daysOnOrBefore(LocalDate s, LocalDate e, LocalDate base) {
        LocalDate last = e.isAfter(base) ? base : e;
        return last.isBefore(s) ? 0 : ChronoUnit.DAYS.between(s, last) + 1;
    }

    /** [s, e] 중 base 다음 날부터의 달력일 수(StatutoryLeaveRules.postnatalDays 와 같은 기준). */
    private static long daysAfter(LocalDate s, LocalDate e, LocalDate base) {
        LocalDate first = s.isAfter(base) ? s : base.plusDays(1);
        return e.isBefore(first) ? 0 : ChronoUnit.DAYS.between(first, e) + 1;
    }

    private LeaveDays usedInYear(String enterCd, long empId, String code, int year) {
        return usedInRange(enterCd, empId, code, LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
    }

    private LeaveDays usedInRange(String enterCd, long empId, String code, LocalDate from, LocalDate to) {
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

    static LeaveRequest.ProcessType processType(CommonCode code) {
        String p = code.getProcessType();
        if ("ANNUAL".equals(p) || "STATUTORY".equals(p) || "COMPANY".equals(p) || "UNPAID".equals(p)) {
            return LeaveRequest.ProcessType.valueOf(p);
        }
        throw AttendanceException.badRequest(code.getCodeName() + "은(는) 이 화면에서 신청하지 않아요");
    }

    /** 연차는 유급휴가(근로기준법 제60조 제1항). 약정휴가는 설정, 무급휴가는 무급. 법정휴가는 날마다 따로 정한다. */
    static boolean paid(LeaveRequest.ProcessType process, AttendanceLeaveType setting, CommonCode code) {
        return switch (process) {
            case ANNUAL -> true;
            case UNPAID, STATUTORY -> false;
            case COMPANY -> {
                if (setting.getPaid() == null) {
                    throw AttendanceException.conflict(code.getCodeName() + "의 유급 여부가 설정되지 않았어요");
                }
                yield setting.getPaid();
            }
        };
    }

    /** 증빙 파일 검증(PDF·PNG·JPG, 크기 상한). 근태 구분 신청(#374)도 같은 규칙을 쓴다. */
    static LeaveRequest.Proof proof(LeaveDtos.ProofUpload upload) {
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
                        new LeaveDays(d.getDaysNum(), d.getDaysDen()).toString(), d.isPaid())).toList(),
                r.getBirthInfo());
    }

    private static String unitLabel(LeaveRequest.Unit unit) {
        return unit == LeaveRequest.Unit.HALF_AM ? "오전 반차" : "오후 반차";
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }
}
