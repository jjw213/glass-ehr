package com.glassehr.attendance;

import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.AttendanceTypeRequestDtos.CancelRequest;
import com.glassehr.attendance.AttendanceTypeRequestDtos.CodeOption;
import com.glassehr.attendance.AttendanceTypeRequestDtos.CreateRequest;
import com.glassehr.attendance.AttendanceTypeRequestDtos.TypeRequestView;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.attendance.WorkHoursCalculator.Interval;
import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.AttendanceCodeService;
import com.glassehr.code.AttendanceTypeDetail;
import com.glassehr.code.AttendanceTypeDetailRepository;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.code.WorkRecognition;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근태 구분 신청(출장·외근·재택·교육 등 처리방식 WORK 코드, #374). 근태 예외 신청({@link ExceptionRequestService},
 * #285·#286)과 같은 흐름이다 — 사원 신청(또는 근태 담당자 대리 등록) → 공통 결재(ATTENDANCE_TYPE_REQUEST) → 승인되면
 * {@link AttendanceTypeApprovalHandler}가 그 기간 집계를 다시 계산하고, 승인된 신청은 취소 결재
 * (ATTENDANCE_TYPE_CANCEL)로 없앤다. 근무 인정 방식·단위·장소·증빙 필요는 코드 속성(V116 attendance_type_detail)을 따른다.
 * 같은 날 휴가·다른 근태 구분·결근 신청과 시간이 겹치면 거부하고, 근태 월 검토·마감 단계면 신청·취소를 받지 않는다.
 */
@Service
public class AttendanceTypeRequestService {

    /** 신청 목록 최대 건수(운영 보호용, 법정 수치 아님). */
    static final int LIST_LIMIT = 200;
    /** 한 번에 신청할 수 있는 최대 일수(운영 보호용, 법정 수치 아님 — 재계산 범위 {@link WorkHoursService#MAX_RANGE_DAYS} 안). */
    static final int MAX_SPAN_DAYS = 31;
    static final List<AttendanceTypeRequest.Status> ACTIVE =
            List.of(AttendanceTypeRequest.Status.IN_PROGRESS, AttendanceTypeRequest.Status.APPROVED);
    private static final Set<LeaveRequest.Status> LEAVE_ACTIVE =
            Set.of(LeaveRequest.Status.IN_PROGRESS, LeaveRequest.Status.APPROVED);

    private final AttendanceTypeRequestRepository requests;
    private final AttendanceTypeCancelRepository cancels;
    private final CommonCodeRepository codes;
    private final AttendanceTypeDetailRepository details;
    private final EmployeeRepository employees;
    private final ApprovalService approvals;
    private final WorkHoursService workHours;
    private final LeaveRequestRepository leaveRequests;
    private final LeaveRequestDayRepository leaveDays;
    private final AttendanceExceptionRequestRepository exceptions;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public AttendanceTypeRequestService(AttendanceTypeRequestRepository requests,
            AttendanceTypeCancelRepository cancels, CommonCodeRepository codes, AttendanceTypeDetailRepository details,
            EmployeeRepository employees, ApprovalService approvals, WorkHoursService workHours,
            LeaveRequestRepository leaveRequests, LeaveRequestDayRepository leaveDays,
            AttendanceExceptionRequestRepository exceptions, WorkPeriodGuard periods) {
        this(requests, cancels, codes, details, employees, approvals, workHours, leaveRequests, leaveDays, exceptions,
                periods, Clock.system(PunchDtos.SEOUL));
    }

    AttendanceTypeRequestService(AttendanceTypeRequestRepository requests, AttendanceTypeCancelRepository cancels,
            CommonCodeRepository codes, AttendanceTypeDetailRepository details, EmployeeRepository employees,
            ApprovalService approvals, WorkHoursService workHours, LeaveRequestRepository leaveRequests,
            LeaveRequestDayRepository leaveDays, AttendanceExceptionRequestRepository exceptions,
            WorkPeriodGuard periods, Clock clock) {
        this.requests = requests;
        this.cancels = cancels;
        this.codes = codes;
        this.details = details;
        this.employees = employees;
        this.approvals = approvals;
        this.workHours = workHours;
        this.leaveRequests = leaveRequests;
        this.leaveDays = leaveDays;
        this.exceptions = exceptions;
        this.periods = periods;
        this.clock = clock;
    }

    /** 신청 화면에서 고를 수 있는 근태 구분(사용 중, 처리방식 WORK, 결재 필요로 표시된 코드). */
    @Transactional(readOnly = true)
    public List<CodeOption> codes(AuthUser user) {
        Map<String, AttendanceTypeDetail> byCode = new HashMap<>();
        for (AttendanceTypeDetail d : details.findByEnterCd(user.enterCd())) {
            byCode.put(d.getCode(), d);
        }
        List<CodeOption> out = new ArrayList<>();
        for (CommonCode c : codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(user.enterCd(),
                CodeGroups.ATTENDANCE_TYPE)) {
            AttendanceTypeDetail d = byCode.get(c.getCode());
            if (c.isActive() && AttendanceCodeService.WORK.equals(c.getProcessType()) && d != null
                    && d.isApprovalRequired()) {
                List<WorkRecognition.Unit> units = new ArrayList<>();
                for (WorkRecognition.Unit u : WorkRecognition.Unit.values()) {
                    if (d.allows(u)) {
                        units.add(u);
                    }
                }
                out.add(new CodeOption(c.getCode(), name(c, d), d.getWorkRecognition(), units, d.isRecordExempt(),
                        d.isPlaceRequired(), d.isProofRequired()));
            }
        }
        return out;
    }

    /** 본인 신청. 사원은 로그인 사용자다(요청의 empId 는 무시). */
    @Transactional
    public TypeRequestView create(AuthUser user, CreateRequest req) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 신청할 수 있어요", List.of());
        }
        return submit(user.enterCd(), user.empId(), req, null);
    }

    /** 근태 담당자(EMP_WRITE)의 대리 등록. 같은 법인 사원만 — 다른 법인 사원은 404. */
    @Transactional
    public TypeRequestView createProxy(AuthUser user, CreateRequest req) {
        if (req.empId() == null) {
            throw AttendanceException.badRequest("대상 사원을 골라 주세요");
        }
        return submit(user.enterCd(), req.empId(), req, user.loginId());
    }

    private TypeRequestView submit(String enterCd, long empId, CreateRequest req, String registeredBy) {
        CommonCode code = codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.ATTENDANCE_TYPE, req.code())
                .filter(CommonCode::isActive)
                .filter(c -> AttendanceCodeService.WORK.equals(c.getProcessType()))
                .orElseThrow(() -> AttendanceException.badRequest("신청할 수 있는 근태 구분이 아니에요: " + req.code()));
        AttendanceTypeDetail detail = details.findByEnterCdAndCode(enterCd, code.getCode())
                .filter(AttendanceTypeDetail::isApprovalRequired)
                .orElseThrow(() -> AttendanceException.badRequest("신청할 수 있는 근태 구분이 아니에요: " + req.code()));
        WorkRecognition.Unit unit = req.unit();
        String name = name(code, detail);
        if (!detail.allows(unit)) {
            throw AttendanceException.badRequest(name + "은(는) 이 단위로 신청할 수 없어요");
        }
        LocalDate from = req.fromDate();
        LocalDate to = req.toDate();
        if (to.isBefore(from)) {
            throw AttendanceException.badRequest("종료일은 시작일과 같거나 뒤여야 해요");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_SPAN_DAYS) {
            throw AttendanceException.badRequest("한 번에 " + MAX_SPAN_DAYS + "일 이내로 신청해 주세요");
        }
        boolean half = unit == WorkRecognition.Unit.HALF_DAY;
        boolean hour = unit == WorkRecognition.Unit.HOUR;
        if (half != (req.half() != null)) {
            throw AttendanceException.badRequest(half ? "반일은 앞·뒤 중 하나를 골라 주세요" : "반일만 앞·뒤를 골라요");
        }
        if (hour) {
            if (req.startMin() == null || req.endMin() == null) {
                throw AttendanceException.badRequest("시작·끝 시각을 입력해 주세요");
            }
            // V117 ck_att_type_req_unit: 하루만, 끝 > 시작, 1440분 이내
            if (!from.equals(to)) {
                throw AttendanceException.badRequest("시간 단위는 하루만 신청할 수 있어요");
            }
            if (req.endMin() <= req.startMin() || req.endMin() - req.startMin() > 1440) {
                throw AttendanceException.badRequest("끝 시각은 시작보다 늦고 하루 안이어야 해요");
            }
        } else if (req.startMin() != null || req.endMin() != null) {
            throw AttendanceException.badRequest("시간 단위만 시작·끝 시각을 적어요");
        }
        String place = req.place() == null ? "" : req.place().strip();
        if (detail.isPlaceRequired() && place.isEmpty()) {
            throw AttendanceException.badRequest(name + "은(는) 장소를 입력해야 해요");
        }
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty()) {
            throw AttendanceException.badRequest("사유를 입력해 주세요");
        }
        LeaveRequest.Proof proof = LeaveService.proof(req.proof());
        if (detail.isProofRequired() && proof == null) {
            throw AttendanceException.badRequest(name + "은(는) 증빙 파일을 함께 내야 해요");
        }
        requireOpen(enterCd, from, to, "근태 구분 신청");
        // 같은 사원의 신청을 사원 행 잠금으로 줄 세운다(같은 날 겹침 검사). 다른 법인 사원은 404.
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원을 찾을 수 없어요: " + empId));
        if (e.getHireDate() != null && from.isBefore(e.getHireDate())) {
            throw AttendanceException.conflict("입사일(" + e.getHireDate() + ") 전 날짜는 신청할 수 없어요");
        }
        if (e.getRetireDate() != null && to.isAfter(e.getRetireDate())) {
            throw AttendanceException.conflict("퇴직일(" + e.getRetireDate() + ") 뒤 날짜는 신청할 수 없어요");
        }
        Set<LocalDate> workdays = new HashSet<>();
        for (WorkHoursService.ScheduledDay s : workHours.scheduledDays(enterCd, empId, from, to)) {
            if (s.patternAssigned() && s.kind() == DayKind.WORKDAY) {
                workdays.add(s.date());
            }
        }
        if (workdays.isEmpty()) {
            throw AttendanceException.badRequest("기간에 소정근로일이 없어요. 휴일 근무는 연장·휴일근로 신청으로 해 주세요");
        }
        checkOverlaps(enterCd, empId, from, to, unit, req.half(), req.startMin(), req.endMin(), workdays);
        AttendanceTypeRequest saved = requests.saveAndFlush(new AttendanceTypeRequest(enterCd, empId, code.getCode(),
                from, to, unit, half ? req.half() : null, hour ? req.startMin() : null, hour ? req.endMin() : null,
                place.isEmpty() ? null : place, reason, proof, registeredBy, now()));
        long approvalId = approvals.submit(enterCd, AttendanceTypeApprovalHandler.REQUEST_TYPE,
                saved.getRequestId(), title(saved, name), empId);
        return TypeRequestView.of(saved, approvalId, null);
    }

    /**
     * 같은 날 휴가·다른 근태 구분·결근 신청(결재 중·승인)과 시간이 겹치면 409. 종일은 그날 무엇이든 겹치고, 반일은 같은
     * 반(반차 같은 쪽)·종일과 겹친다. 시간 단위는 같은 날 반차·반일과 겹치는지 근무일정 없이는 가릴 수 없어 겹친다고 본다.
     */
    private void checkOverlaps(String enterCd, long empId, LocalDate from, LocalDate to, WorkRecognition.Unit unit,
            AttendanceTypeRequest.HalfPart half, Integer startMin, Integer endMin, Set<LocalDate> workdays) {
        List<LeaveRequest> leaves = leaveRequests.findOverlapping(enterCd, List.of(empId), LEAVE_ACTIVE, from, to);
        if (!leaves.isEmpty()) {
            for (LeaveRequestDay d : leaveDays.findDays(enterCd,
                    leaves.stream().map(LeaveRequest::getRequestId).toList(), from, to)) {
                if (workdays.contains(d.getLeaveDate()) && leaveOverlaps(d.getLeaveKind(), unit, half)) {
                    throw AttendanceException.conflict(d.getLeaveDate() + "에 결재 중이거나 승인된 휴가와 겹쳐요");
                }
            }
        }
        // 시간 단위(다음 날 23:59 = 2879분까지)와 야간 근무일정의 종일·반일은 자정을 넘어 이어질 수 있어 앞뒤 하루의
        // 신청도 조회해 절대 시각으로 비교한다.
        Map<LocalDate, Interval> spans = null;
        for (AttendanceTypeRequest r : requests.findOverlapping(enterCd, empId, from.minusDays(1), to.plusDays(1),
                ACTIVE)) {
            boolean sameDays = !r.getFromDate().isAfter(to) && !r.getToDate().isBefore(from);
            if (!sameDays && spans == null) {
                spans = workHours.scheduleSpans(enterCd, empId, from.minusDays(1), to.plusDays(1));
            }
            if (sameDays ? typeOverlaps(r, unit, half, startMin, endMin)
                    : adjacentOverlap(r, unit, from, to, startMin, endMin, spans)) {
                LocalDate at = r.getFromDate().isAfter(from) ? r.getFromDate() : from;
                throw AttendanceException.conflict(at + "에 결재 중이거나 승인된 다른 근태 구분과 겹쳐요");
            }
        }
        // 외부 근태 가져오기(#357)로 넣은 근태 구분(attendance_type_use)도 같은 기준으로 본다 — 집계는 가져온 구분과 승인된
        // 신청의 인정 구간을 함께 더하므로 겹치면 근무 미인정(NONE) 신청에도 가져온 구간이 다시 채워진다(#399 리뷰).
        // 가져온 근태 구분은 시각 없이 그날 근무일정 안을 덮는다(가져오기 검사 importOverlap 과 같은 기준): 같은 날은 반대쪽
        // 반일끼리만 겹치지 않고, 이웃 날짜와는 근무일정 구간(종일과 같은 구간)으로 비교한다.
        for (DailyWorkSummaryMapper.TypeUse u : workHours.typeUses(enterCd, empId, from.minusDays(1), to.plusDays(1))) {
            LocalDate d = u.workDate();
            boolean overlaps;
            if (!d.isBefore(from) && !d.isAfter(to)) {
                overlaps = workdays.contains(d) && !(unit == WorkRecognition.Unit.HALF_DAY
                        && ExternalAttendanceImportTarget.recognitionUnit(u.useUnit()) == WorkRecognition.Unit.HALF_DAY
                        && ExternalAttendanceImportTarget.halfPart(u.useUnit()) != half);
            } else {
                if (spans == null) {
                    spans = workHours.scheduleSpans(enterCd, empId, from.minusDays(1), to.plusDays(1));
                }
                Interval other = spans.get(d);
                Interval mine = covered(unit, d.isBefore(from) ? from : to, startMin, endMin, spans);
                overlaps = other != null && mine != null
                        && other.start().isBefore(mine.end()) && mine.start().isBefore(other.end());
            }
            if (overlaps) {
                throw AttendanceException.conflict(d + "에 외부 근태 가져오기로 넣은 근태 구분과 겹쳐요");
            }
        }
        for (AttendanceExceptionRequest x : exceptions.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(enterCd,
                empId, from, to, ExceptionRequestService.ACTIVE)) {
            if (x.getKind() == AttendanceExceptionRequest.Kind.ABSENT && workdays.contains(x.getWorkDate())) {
                throw AttendanceException.conflict(x.getWorkDate() + "에 결재 중이거나 승인된 결근 신청이 있어요");
            }
        }
    }

    /**
     * 휴가와 근태 구분이 같은 날 겹치는지. 시간 휴가(HOURS)는 근무일정 끝에서 휴가 분만큼 빼므로 분이 길면 앞 반까지
     * 침범한다. 시각 없이 저장되어 어느 반을 덮는지 알 수 없으니 종일처럼 모든 근태 구분과 겹친다고 본다(#399 리뷰).
     */
    static boolean leaveOverlaps(LeaveKind leave, WorkRecognition.Unit unit, AttendanceTypeRequest.HalfPart half) {
        if (leave == LeaveKind.FULL_DAY || leave == LeaveKind.HOURS || unit != WorkRecognition.Unit.HALF_DAY) {
            return true;
        }
        return (leave == LeaveKind.HALF_DAY_AM) == (half == AttendanceTypeRequest.HalfPart.AM);
    }

    /**
     * 외부 근태 가져오기(#357)로 넣을 그 날 근태 구분이 Glass HR 에서 신청한(가져오지 않은) 결재 중·승인 휴가·근태 구분과
     * 겹치는 이유(없으면 null). 겹침 기준은 신청 검사({@link #checkOverlaps})와 같다. 가져온 휴가는 다시 가져오면 바뀌므로
     * 빼고(같은 행의 휴가는 가져오기 검사기가 본다), 가져온 시간 단위는 시각 없이 시업부터 덮으므로 같은 날 시간 단위
     * 신청과는 모두 겹친다고 본다(0분~다음 날 24:00 = 2880분).
     */
    String importOverlap(String enterCd, long empId, LocalDate date, WorkRecognition.Unit unit,
            AttendanceTypeRequest.HalfPart half) {
        List<Long> own = leaveRequests.findOverlapping(enterCd, List.of(empId), LEAVE_ACTIVE, date, date).stream()
                .filter(r -> r.getImportBatchId() == null).map(LeaveRequest::getRequestId).toList();
        if (!own.isEmpty() && leaveDays.findDays(enterCd, own, date, date).stream()
                .anyMatch(d -> date.equals(d.getLeaveDate()) && leaveOverlaps(d.getLeaveKind(), unit, half))) {
            return "이 날 Glass HR 에서 신청한 휴가와 근태구분이 겹쳐요";
        }
        // 앞뒤 하루 신청도 자정을 넘겨 겹칠 수 있다(신청 검사와 같다, #399 리뷰). 가져온 근태 구분은 반일·시간도 시각 없이
        // 그날 근무일정 안을 덮으므로 이웃 날짜와는 근무일정 구간(종일과 같은 구간)으로 비교한다.
        Map<LocalDate, Interval> spans = null;
        for (AttendanceTypeRequest r : requests.findOverlapping(enterCd, empId, date.minusDays(1), date.plusDays(1),
                ACTIVE)) {
            boolean sameDay = !r.getFromDate().isAfter(date) && !r.getToDate().isBefore(date);
            if (!sameDay && spans == null) {
                spans = workHours.scheduleSpans(enterCd, empId, date.minusDays(1), date.plusDays(1));
            }
            if (sameDay ? typeOverlaps(r, unit, half, 0, 2880)
                    : adjacentOverlap(r, WorkRecognition.Unit.DAY, date, date, null, null, spans)) {
                return "이 날 Glass HR 에서 신청한 근태 구분과 겹쳐요";
            }
        }
        return null;
    }

    /**
     * 외부 근태 가져오기(#357)로 넣을 그 날 휴가가 결재 중·승인 근태 구분 신청과 겹치는 이유(없으면 null). 휴가 신청
     * ({@link LeaveService}의 근태 구분 겹침 검사)과 같은 기준({@link #leaveOverlaps})이다(#399 리뷰).
     */
    String importLeaveOverlap(String enterCd, long empId, LocalDate date, LeaveKind leave) {
        for (AttendanceTypeRequest t : requests.findOverlapping(enterCd, empId, date, date, ACTIVE)) {
            if (leaveOverlaps(leave, t.getUnit(), t.getHalfPart())) {
                return "이 날 Glass HR 에서 신청한 근태 구분과 휴가가 겹쳐요";
            }
        }
        return null;
    }

    static boolean typeOverlaps(AttendanceTypeRequest r, WorkRecognition.Unit unit,
            AttendanceTypeRequest.HalfPart half, Integer startMin, Integer endMin) {
        WorkRecognition.Unit other = r.getUnit();
        if (unit == WorkRecognition.Unit.DAY || other == WorkRecognition.Unit.DAY) {
            return true;
        }
        if (unit == WorkRecognition.Unit.HALF_DAY && other == WorkRecognition.Unit.HALF_DAY) {
            return r.getHalfPart() == half;
        }
        if (unit == WorkRecognition.Unit.HOUR && other == WorkRecognition.Unit.HOUR) {
            return r.getStartMin() < endMin && startMin < r.getEndMin();
        }
        return true; // 반일과 시간: 근무일정 없이 가릴 수 없어 겹친다고 본다.
    }

    /**
     * 기간이 맞닿은 이웃 날짜 신청과 자정을 넘겨 겹치는지. 맞닿은 두 날(앞 신청의 끝 날과 뒤 신청의 첫 날)에 각 신청이 덮는
     * 절대 시각 구간을 비교한다. 시간은 근무일 0시부터 신청한 분, 종일은 그날 근무일정 구간(spans — 집계
     * {@link WorkHoursService#typeCovered}가 종일을 근무일정으로 덮어 야간 일정이면 다음 날 새벽까지 이어진다), 반일은
     * 앞·뒤 반 경계를 휴게까지 따져야 해 같은 날 반일·시간 비교({@link #typeOverlaps})처럼 근무일정 전체로 넓게 본다.
     * 근무일정이 없는 날(소정근로일이 아니거나 근무유형 미배정)의 종일·반일은 덮는 구간이 없다.
     */
    static boolean adjacentOverlap(AttendanceTypeRequest r, WorkRecognition.Unit unit, LocalDate from, LocalDate to,
            Integer startMin, Integer endMin, Map<LocalDate, Interval> spans) {
        boolean before = r.getToDate().isBefore(from);
        Interval other = covered(r.getUnit(), before ? r.getToDate() : r.getFromDate(), r.getStartMin(),
                r.getEndMin(), spans);
        Interval mine = covered(unit, before ? from : to, startMin, endMin, spans);
        return other != null && mine != null
                && other.start().isBefore(mine.end()) && mine.start().isBefore(other.end());
    }

    private static Interval covered(WorkRecognition.Unit unit, LocalDate d, Integer startMin, Integer endMin,
            Map<LocalDate, Interval> spans) {
        if (unit == WorkRecognition.Unit.HOUR) {
            return new Interval(d.atStartOfDay().plusMinutes(startMin), d.atStartOfDay().plusMinutes(endMin));
        }
        return spans.get(d);
    }

    /**
     * 승인된 신청의 취소를 결재로 올린다. 본인 또는 근태 담당자(EMP_WRITE)만. 다른 법인·남의 신청은 404.
     * 결재 중인 취소 요청이 있으면 409, 기간 중 근태 월이 검토·마감 단계면 409.
     */
    @Transactional
    public TypeRequestView cancel(AuthUser user, long requestId, CancelRequest req) {
        String enterCd = user.enterCd();
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty()) {
            throw AttendanceException.badRequest("취소 사유를 입력해 주세요");
        }
        AttendanceTypeRequest r = requests.findForUpdate(enterCd, requestId)
                .filter(x -> user.has(Permission.EMP_WRITE) || user.isSelf(x.getEmpId()))
                .orElseThrow(() -> AttendanceException.notFound("근태 구분 신청을 찾을 수 없어요: " + requestId));
        if (r.getStatus() != AttendanceTypeRequest.Status.APPROVED) {
            throw AttendanceException.conflict("승인된 신청만 취소를 요청할 수 있어요. 결재 중인 신청은 결재함에서 회수해 주세요");
        }
        if (cancels.existsByEnterCdAndRequestIdAndStatus(enterCd, requestId, AttendanceTypeCancel.Status.IN_PROGRESS)) {
            throw AttendanceException.conflict("이미 결재 중인 취소 요청이 있어요");
        }
        requireOpen(enterCd, r.getFromDate(), r.getToDate(), "근태 구분 취소");
        AttendanceTypeCancel saved = cancels.saveAndFlush(
                new AttendanceTypeCancel(enterCd, requestId, reason, user.loginId(), now()));
        approvals.submit(enterCd, AttendanceTypeCancelApprovalHandler.REQUEST_TYPE, saved.getCancelId(),
                "취소: " + title(r, codeName(enterCd, r.getCode())), r.getEmpId());
        return view(enterCd, r, saved.getStatus());
    }

    /** 내 신청(시작일 최근 순). */
    @Transactional(readOnly = true)
    public List<TypeRequestView> mine(AuthUser user) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 볼 수 있어요", List.of());
        }
        return list(user.enterCd(), user.empId());
    }

    /** 근태 담당자가 대리 등록·취소할 사원의 신청. 다른 법인 사원은 404. */
    @Transactional(readOnly = true)
    public List<TypeRequestView> ofEmployee(AuthUser user, long empId) {
        if (employees.findByEnterCdAndEmpId(user.enterCd(), empId).isEmpty()) {
            throw AttendanceException.notFound("사원을 찾을 수 없어요: " + empId);
        }
        return list(user.enterCd(), empId);
    }

    /** 증빙 파일. 신청자 본인, 근태 담당자·전체 조회 권한자, 그 결재 문서의 결재자만. 다른 법인 신청은 404. */
    @Transactional(readOnly = true)
    public AttendanceTypeRequest proofOf(AuthUser user, long requestId) {
        AttendanceTypeRequest r = requests.findByEnterCdAndRequestId(user.enterCd(), requestId)
                .orElseThrow(() -> AttendanceException.notFound("근태 구분 신청이 없어요: " + requestId));
        ApprovalDoc doc = approvals.findByRequest(r.getEnterCd(), AttendanceTypeApprovalHandler.REQUEST_TYPE,
                requestId);
        boolean involved = user.empId() != null && doc != null && doc.involves(user.empId());
        if (!user.isSelf(r.getEmpId()) && !user.has(Permission.EMP_READ_ALL) && !user.has(Permission.EMP_WRITE)
                && !involved) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "이 증빙을 볼 권한이 없어요", List.of());
        }
        if (!r.hasProof()) {
            throw AttendanceException.notFound("증빙 파일이 없어요: " + requestId);
        }
        r.getProofContent(); // LAZY 내용을 트랜잭션 안에서 읽는다.
        return r;
    }

    private List<TypeRequestView> list(String enterCd, long empId) {
        List<AttendanceTypeRequest> rows = requests.findByEnterCdAndEmpIdOrderByFromDateDescRequestIdDesc(enterCd,
                empId, PageRequest.of(0, LIST_LIMIT));
        Map<Long, AttendanceTypeCancel.Status> lastCancel = new HashMap<>();
        if (!rows.isEmpty()) {
            for (AttendanceTypeCancel c : cancels.findByEnterCdAndRequestIdInOrderByCancelIdAsc(enterCd,
                    rows.stream().map(AttendanceTypeRequest::getRequestId).toList())) {
                lastCancel.put(c.getRequestId(), c.getStatus());
            }
        }
        return rows.stream().map(r -> view(enterCd, r, lastCancel.get(r.getRequestId()))).toList();
    }

    private TypeRequestView view(String enterCd, AttendanceTypeRequest r, AttendanceTypeCancel.Status cancel) {
        ApprovalDoc d = approvals.findByRequest(enterCd, AttendanceTypeApprovalHandler.REQUEST_TYPE,
                r.getRequestId());
        return TypeRequestView.of(r, d == null ? null : d.getApprovalId(), cancel);
    }

    /** 근태 월 검토(REVIEW)부터 신청·취소를 마감한다(근태 예외 신청과 같다). 기간이 걸친 달마다 본다. */
    private void requireOpen(String enterCd, LocalDate from, LocalDate to, String what) {
        for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)); m = m.plusMonths(1)) {
            periods.requireBefore(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m, "REVIEW",
                    m + " 근태 월이 검토·마감 단계라 " + what + "을 받지 않아요. 근태 담당자에게 근태 정정을 요청해 주세요");
        }
    }

    private String codeName(String enterCd, String code) {
        String base = codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.ATTENDANCE_TYPE, code)
                .map(CommonCode::getCodeName).orElse(code);
        return details.findByEnterCdAndCode(enterCd, code).map(AttendanceTypeDetail::getDisplayName)
                .filter(n -> !n.isBlank()).orElse(base);
    }

    private static String name(CommonCode c, AttendanceTypeDetail d) {
        return d.getDisplayName() != null && !d.getDisplayName().isBlank() ? d.getDisplayName() : c.getCodeName();
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    static String title(AttendanceTypeRequest r, String name) {
        String period = r.getFromDate().equals(r.getToDate()) ? r.getFromDate().toString()
                : r.getFromDate() + "~" + r.getToDate();
        return switch (r.getUnit()) {
            case DAY -> name + " " + period;
            case HALF_DAY -> name + " " + period + (r.getHalfPart() == AttendanceTypeRequest.HalfPart.AM
                    ? " 앞 반일" : " 뒤 반일");
            case HOUR -> name + " " + period + " " + hm(r.getStartMin()) + "~" + hm(r.getEndMin());
        };
    }

    private static String hm(int minutes) {
        return (minutes >= 1440 ? "다음 날 " : "") + String.format("%02d:%02d", (minutes % 1440) / 60, minutes % 60);
    }
}
