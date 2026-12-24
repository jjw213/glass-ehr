package com.glassehr.overtime;

import com.glassehr.attendance.LeavePromoRefusalService;
import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalException;
import com.glassehr.approval.ApprovalService;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.overtime.OvertimeDtos.AuthRequest;
import com.glassehr.overtime.OvertimeDtos.AuthView;
import com.glassehr.overtime.OvertimeDtos.CreateRequest;
import com.glassehr.overtime.OvertimeDtos.RequestView;
import com.glassehr.attendance.WeekBoundary;
import com.glassehr.attendance.WeekStartService;
import com.glassehr.attendance.WorkHoursService;
import com.glassehr.attendance.WorkPolicyRules;
import com.glassehr.attendance.WorkPolicyService;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.YearMonth;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연장·휴일근로 사전 신청(#30). 신청을 저장하고 공통 결재로 올린다. 결과 반영은 {@link OvertimeApprovalHandler}.
 * 특별연장근로 인가 정보(근로기준법 제53조 제4항)는 입력·조회만 한다.
 */
@Service
public class OvertimeService {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 내 신청 목록 최대 건수(운영 보호용). */
    static final int LIST_LIMIT = 200;
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter RANGE = DateTimeFormatter.ofPattern("M/d HH:mm");
    private static final List<OvertimeRequest.Status> ACTIVE =
            List.of(OvertimeRequest.Status.IN_PROGRESS, OvertimeRequest.Status.APPROVED);

    private final OvertimeRequestRepository requests;
    private final SpecialOvertimeAuthRepository auths;
    private final ApprovalService approvals;
    private final EmployeeRepository employees;
    private final WorkPolicyService policies;
    private final OvertimeCompensationService compensation;
    /** 연차 촉진 지정일 경고(#291). null 이면 경고 없음(기존 단위 테스트용 생성자). */
    private final LeavePromoRefusalService designated;
    /** 사후 신청(#372) 법인 설정·마감·출퇴근 기록. settings 가 null 이면 사전 신청만(기존 단위 테스트용 생성자). */
    private final EnterSettingService settings;
    private final WorkPeriodGuard periods;
    private final WorkHoursService workHours;
    /** 정책 한도의 '주'도 법정 1주와 같은 경계를 쓴다(#355). */
    private final WeekStartService weekStarts;
    private final Clock clock;

    @Autowired
    public OvertimeService(OvertimeRequestRepository requests, SpecialOvertimeAuthRepository auths,
            ApprovalService approvals, EmployeeRepository employees, WorkPolicyService policies,
            OvertimeCompensationService compensation, LeavePromoRefusalService designated,
            EnterSettingService settings, WorkPeriodGuard periods, WorkHoursService workHours,
            WeekStartService weekStarts) {
        this(requests, auths, approvals, employees, policies, compensation, designated, settings, periods, workHours,
                weekStarts, Clock.system(SEOUL));
    }

    OvertimeService(OvertimeRequestRepository requests, SpecialOvertimeAuthRepository auths,
            ApprovalService approvals, EmployeeRepository employees, WorkPolicyService policies,
            OvertimeCompensationService compensation, LeavePromoRefusalService designated,
            EnterSettingService settings, WorkPeriodGuard periods, WorkHoursService workHours,
            WeekStartService weekStarts, Clock clock) {
        this.designated = designated;
        this.policies = policies;
        this.compensation = compensation;
        this.requests = requests;
        this.auths = auths;
        this.approvals = approvals;
        this.employees = employees;
        this.settings = settings;
        this.periods = periods;
        this.workHours = workHours;
        this.weekStarts = weekStarts;
        this.clock = clock;
    }

    OvertimeService(OvertimeRequestRepository requests, SpecialOvertimeAuthRepository auths,
            ApprovalService approvals, EmployeeRepository employees, WorkPolicyService policies,
            OvertimeCompensationService compensation, WeekStartService weekStarts, Clock clock) {
        this(requests, auths, approvals, employees, policies, compensation, null, weekStarts, clock);
    }

    OvertimeService(OvertimeRequestRepository requests, SpecialOvertimeAuthRepository auths,
            ApprovalService approvals, EmployeeRepository employees, WorkPolicyService policies,
            OvertimeCompensationService compensation, LeavePromoRefusalService designated,
            WeekStartService weekStarts, Clock clock) {
        this(requests, auths, approvals, employees, policies, compensation, designated, null, null, null,
                weekStarts, clock);
    }

    /**
     * 사전 신청: 시작 시각이 지금(서울) 이후여야 한다. 같은 시간대에 결재 중·승인 신청이 있으면 409.
     * 사후 신청(#372): 법인 설정 OVERTIME_REQUEST_TIMING = 1 이면 이미 시작한 시간도 {@link #checkPost} 조건에서 받는다.
     * 1주 연장 한도(근로기준법 제53조 제1항)는 사전·사후 모두 승인 때 {@link OvertimeLimitChecker} 가 똑같이 검사한다.
     */
    @Transactional
    public RequestView create(CreateRequest req, AuthUser user) {
        long emp = requireEmp(user);
        LocalDateTime now = LocalDateTime.now(clock.withZone(SEOUL));
        LocalDateTime start = req.startAt().withSecond(0).withNano(0);
        LocalDateTime end = req.endAt().withSecond(0).withNano(0);
        int breaks = req.breakMinutes() == null ? 0 : req.breakMinutes();
        if (!end.isAfter(start)) {
            throw bad("종료 시각은 시작 시각보다 뒤여야 해요");
        }
        // 일별 근로시간 계산기는 근무일 0시부터 다음 날 24시까지의 구간만 처리한다.
        if (end.isAfter(start.toLocalDate().plusDays(2).atStartOfDay())) {
            throw bad("종료 시각은 시작일의 다음 날 24시 이내여야 해요");
        }
        String enterCd = user.enterCd();
        boolean post = start.isBefore(now);
        if (post && !postAllowed(enterCd, now.toLocalDate())) {
            throw bad("사전 신청이라 이미 시작한 시간은 신청할 수 없어요");
        }
        int planned = OvertimeRequest.plannedMinutes(start, end, breaks);
        if (planned <= 0) {
            throw bad("휴게시간을 빼면 근로시간이 남지 않아요");
        }
        // 신청·결재는 로그인 세션의 현재 법인으로만 만들고, 같은 사원의 신청 합계 조회와 저장을
        // 직렬화해 동시 신청이 정책 한도를 우회하지 못하게 한다.
        Employee employee = employees.findForUpdate(enterCd, emp)
                .orElseThrow(() -> new ApprovalException(HttpStatus.NOT_FOUND, "사원을 찾을 수 없어요"));
        boolean noRecord = post && checkPost(enterCd, emp, start, end, now);
        checkPolicy(enterCd, emp, req.workKind(), start.toLocalDate(), planned);
        if (!requests.findOverlapping(enterCd, emp, start, end, ACTIVE).isEmpty()) {
            throw new ApprovalException(HttpStatus.CONFLICT, "같은 시간대에 결재 중이거나 승인된 신청이 있어요");
        }
        // #161: 보상 방식(법인 기본값 또는 사원 선택). 보상휴가·휴일대체는 근로자대표 서면합의가 그 근로일에 유효해야 한다.
        OvertimeCompensationService.Decision comp = compensation.decide(enterCd, employee.getSiteCode(),
                req.workKind(), start.toLocalDate(), req.compMethod());
        OvertimeRequest draft = new OvertimeRequest(enterCd, emp, req.workKind(), start, end, breaks,
                req.reason().strip(), now);
        draft.chooseCompensation(comp.method(), comp.agreementId());
        if (post) {
            draft.markPost(noRecord);
        }
        OvertimeRequest r = requests.saveAndFlush(draft);
        String title = (r.getWorkKind() == OvertimeRequest.Kind.OVERTIME ? "연장근로" : "휴일근로")
                + (post ? "(사후)" : "") + " " + r.getWorkDate() + " " + start.format(HM) + "~" + end.format(HM);
        // #372: 사후 신청용 결재선을 따로 쓰는 법인은 사후 신청을 별도 유형으로 올린다(공통 결재선 지정 방식 그대로).
        String type = post && settings.value(enterCd, EnterSettingKey.OVERTIME_POST_APPROVAL_LINE,
                now.toLocalDate()) == 1 ? OvertimePostApprovalHandler.REQUEST_TYPE : OvertimeApprovalHandler.REQUEST_TYPE;
        long approvalId = approvals.submit(enterCd, type, r.getRequestId(), title, emp);
        RequestView v = view(r, approvalId);
        // #291: 연차 사용 시기 지정일(근로기준법 제61조 제1항 제2호)에 근로를 신청하면 막지 않고 경고를 돌려준다.
        String warn = designated == null ? null : designated.warning(enterCd, emp, r.getWorkDate());
        return warn == null ? v : v.withWarning(warn);
    }

    /** 신청 화면용 신청 시점 설정(#372). 오늘(서울) 적용되는 법인 값. */
    @Transactional(readOnly = true)
    public OvertimeDtos.RequestPolicyView requestPolicy(AuthUser user) {
        LocalDate today = LocalDate.now(clock.withZone(SEOUL));
        boolean allowed = postAllowed(user.enterCd(), today);
        int days = allowed ? settings.value(user.enterCd(), EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, today) : 0;
        return new OvertimeDtos.RequestPolicyView(allowed, days);
    }

    private boolean postAllowed(String enterCd, LocalDate today) {
        return settings != null && settings.value(enterCd, EnterSettingKey.OVERTIME_REQUEST_TIMING, today) == 1;
    }

    /**
     * 사후 신청 조건(#372, 회사 운영 설정이며 법정 기준이 아니다). 어기면 이유와 함께 거부한다.
     * <ol>
     *   <li>근무일이 오늘로부터 사후 신청 기한(OVERTIME_POST_DEADLINE_DAYS) 안</li>
     *   <li>근로가 끝난 시간만(끝나지 않은 근로는 기록 범위를 확인할 수 없다)</li>
     *   <li>근무일 월의 근태가 마감되지 않음</li>
     *   <li>신청 시간이 근무일 또는 전날(자정을 넘긴 계속근로)의 실제 출퇴근 기록(첫 출근~마지막 퇴근) 안.
     *       실적 방식이 간주(일정)여도 실제 기록으로 본다. 기록이 없으면 OVERTIME_POST_NO_RECORD 가 1 일 때만 받고
     *       "기록 없음" 표시</li>
     * </ol>
     *
     * @return 기록 없음 표시 여부
     */
    private boolean checkPost(String enterCd, long emp, LocalDateTime start, LocalDateTime end, LocalDateTime now) {
        LocalDate workDate = start.toLocalDate();
        LocalDate today = now.toLocalDate();
        int days = settings.value(enterCd, EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, today);
        if (workDate.plusDays(days).isBefore(today)) {
            throw bad("사후 신청은 근무일로부터 " + days + "일 이내에만 할 수 있어요(근무일 " + workDate + ")");
        }
        if (end.isAfter(now)) {
            throw bad("사후 신청은 끝난 근로만 신청할 수 있어요. 종료 시각을 지금 이전으로 정해 주세요");
        }
        YearMonth month = YearMonth.from(workDate);
        if (periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, month)) {
            throw new ApprovalException(HttpStatus.CONFLICT, month + " 근태가 마감되어 사후 신청할 수 없어요."
                    + " 마감 후 수정 요청을 내 주세요");
        }
        // 실제 출퇴근 기록(원시 타각 + 승인 정정, 첫 출근~마지막 퇴근)으로 확인한다. 집계 구간은 쓰지 않는다 —
        // 간주(SCHEDULE) 방식의 집계 구간은 근무일정 + 승인된 신청이라 실제 기록이 아니다(#372 리뷰).
        // 자정을 넘긴 계속근로는 전날 출근일에 붙으므로 전날 근무도 본다(#372 리뷰).
        // 단, 전날 근무는 근무일 0시를 넘겨 이어진 경우만 본다 — 무관한 전날 주간 근무가 근무일의 "기록 없음"
        // 판단을 막지 않게 한다(#372 리뷰).
        LocalDateTime dayStart = workDate.atStartOfDay();
        List<WorkHoursService.Shift> shifts = java.util.stream.Stream.of(workDate.minusDays(1), workDate)
                .map(d -> workHours.currentShift(enterCd, emp, d))
                .filter(s -> s != null && s.start() != null && s.end() != null)
                .filter(s -> s.end().isAfter(dayStart))
                .toList();
        if (shifts.isEmpty()) {
            if (settings.value(enterCd, EnterSettingKey.OVERTIME_POST_NO_RECORD, today) != 1) {
                throw bad(workDate + " 출퇴근 기록이 없어 사후 신청할 수 없어요. 근태 정정을 먼저 신청해 주세요");
            }
            return true;
        }
        // 외출 등이 있어도 첫 출근~마지막 퇴근 안이면 받는다(중간 휴게는 신청의 휴게시간으로 뺀다).
        if (shifts.stream().noneMatch(s -> !start.isBefore(s.start()) && !end.isAfter(s.end()))) {
            String ranges = String.join(", ", shifts.stream()
                    .map(s -> s.start().format(RANGE) + "~" + s.end().format(RANGE)).toList());
            throw bad("신청 시간이 출퇴근 기록(" + ranges + ") 밖이에요. 기록 안의 시간만 사후 신청할 수 있어요");
        }
        return false;
    }

    @Transactional(readOnly = true)
    public List<RequestView> mine(AuthUser user) {
        long emp = requireEmp(user);
        String enterCd = user.enterCd();
        return requests.findByEnterCdAndEmpIdOrderByWorkDateDescStartAtDesc(enterCd, emp,
                        PageRequest.of(0, LIST_LIMIT)).stream()
                .map(r -> {
                    ApprovalDoc d = approvals.findByRequest(enterCd, OvertimeApprovalHandler.REQUEST_TYPE,
                            r.getRequestId());
                    if (d == null && r.isPost()) {
                        d = approvals.findByRequest(enterCd, OvertimePostApprovalHandler.REQUEST_TYPE,
                                r.getRequestId());
                    }
                    return view(r, d == null ? null : d.getApprovalId());
                })
                .toList();
    }

    @Transactional
    public AuthView createAuth(AuthRequest req, AuthUser user) {
        if (!Boolean.TRUE.equals(req.workerConsent())) {
            // 근로기준법 제53조 제4항: 고용노동부장관의 인가와 근로자의 동의를 받아야 한다.
            throw bad("근로자 동의를 받은 경우에만 등록할 수 있어요(근로기준법 제53조 제4항)");
        }
        if (req.periodTo().isBefore(req.periodFrom())) {
            throw bad("종료일은 시작일과 같거나 뒤여야 해요");
        }
        String authNo = req.authNo().strip();
        String enterCd = user.enterCd();
        if (auths.existsByEnterCdAndAuthNo(enterCd, authNo)) {
            throw new ApprovalException(HttpStatus.CONFLICT, "이미 등록된 인가 번호예요: " + authNo);
        }
        // 대상은 현재 법인 사원만(#127). 다른 법인 사원은 없는 사원과 같이 답한다.
        if (employees.findByEnterCdAndEmpIdIn(enterCd, req.empIds()).size() != req.empIds().size()) {
            throw bad("없는 사원이 대상에 들어 있어요");
        }
        SpecialOvertimeAuth a = auths.save(new SpecialOvertimeAuth(enterCd, req.authKind(), authNo, req.laborOffice().strip(),
                req.authorizedOn(), req.periodFrom(), req.periodTo(), req.reason().strip(), req.empIds(),
                user.loginId(), LocalDateTime.now(clock.withZone(SEOUL))));
        return authView(a);
    }

    @Transactional(readOnly = true)
    public List<AuthView> auths(AuthUser user) {
        return auths.findByEnterCdOrderByPeriodFromDesc(user.enterCd()).stream().map(OvertimeService::authView).toList();
    }

    /**
     * 근무 정책(#159)의 허용 방식으로 신청을 거른다. 허용 안 함이면 거부, 한도 방식이면 같은 종류의 결재 중·승인 신청과
     * 합친 예정 시간이 일·주(법인 설정 1주, {@link WeekStartService})·월 한도를 넘으면 거부. 정책 한도는 회사가 정한 값이고, 법정 1주 한도 검사는
     * 승인 때 {@link OvertimeLimitChecker}가 따로 한다.
     */
    private void checkPolicy(String enterCd, long emp, OvertimeRequest.Kind kind, LocalDate workDate, int planned) {
        WorkPolicyRules.Policy p = policies.forEmployee(enterCd, emp, workDate);
        WorkPolicyRules.Allowance a = kind == OvertimeRequest.Kind.OVERTIME ? p.overtime() : p.holiday();
        String label = kind == OvertimeRequest.Kind.OVERTIME ? "연장근로" : "휴일근로";
        if (a.mode() == WorkPolicyRules.AllowMode.DENY) {
            throw bad("근무 정책에서 " + label + " 신청을 허용하지 않아요");
        }
        if (a.mode() != WorkPolicyRules.AllowMode.LIMIT) {
            return;
        }
        WeekBoundary.WeekRange weekRange = weekStarts.weekOf(enterCd, emp, workDate);
        LocalDate monday = weekRange.start();
        LocalDate sunday = weekRange.end();
        LocalDate monthStart = workDate.withDayOfMonth(1);
        LocalDate from = monday.isBefore(monthStart) ? monday : monthStart;
        LocalDate to = sunday.isAfter(workDate.withDayOfMonth(workDate.lengthOfMonth()))
                ? sunday : workDate.withDayOfMonth(workDate.lengthOfMonth());
        int day = planned;
        int week = planned;
        int month = planned;
        for (OvertimeRequest r : requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(
                enterCd, emp, from, to, ACTIVE)) {
            if (r.getWorkKind() != kind) {
                continue;
            }
            LocalDate d = r.getWorkDate();
            if (d.equals(workDate)) {
                day += r.getPlannedMinutes();
            }
            if (weekRange.contains(d)) {
                week += r.getPlannedMinutes();
            }
            if (d.getMonth() == workDate.getMonth() && d.getYear() == workDate.getYear()) {
                month += r.getPlannedMinutes();
            }
        }
        if (over(day, a.dayLimit()) || over(week, a.weekLimit()) || over(month, a.monthLimit())) {
            throw bad("근무 정책의 " + label + " 한도(일 " + limitText(a.dayLimit()) + "·주 " + limitText(a.weekLimit())
                    + "·월 " + limitText(a.monthLimit()) + ")를 넘어요");
        }
    }

    private static boolean over(int minutes, Integer limit) {
        return limit != null && minutes > limit;
    }

    private static String limitText(Integer limit) {
        return limit == null ? "없음" : OvertimeLimitChecker.hm(limit);
    }

    private static RequestView view(OvertimeRequest r, Long approvalId) {
        return RequestView.of(r, approvalId);
    }

    private static AuthView authView(SpecialOvertimeAuth a) {
        return new AuthView(a.getAuthId(), a.getAuthKind(), a.getAuthNo(), a.getLaborOffice(), a.getAuthorizedOn(),
                a.getPeriodFrom(), a.getPeriodTo(), a.getReason(), a.getEmpIds().stream().sorted().toList(),
                a.getCreatedBy(), a.getCreatedAt());
    }

    private static long requireEmp(AuthUser user) {
        if (user.empId() == null) {
            throw new ApprovalException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 신청할 수 있어요");
        }
        return user.empId();
    }

    private static ApprovalException bad(String msg) {
        return new ApprovalException(HttpStatus.BAD_REQUEST, msg);
    }
}
