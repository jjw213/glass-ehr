package com.glassehr.appointment;

import com.glassehr.appointment.AppointmentDtos.AppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentDtos.CancelRequest;
import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.HrAppointment.Content;
import com.glassehr.appointment.HrAppointment.Snapshot;
import com.glassehr.code.AppointmentTypeRules;
import com.glassehr.code.AppointmentTypeRules.ApptCode;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CodeSysTypes;
import com.glassehr.code.CodeSysTypes.AppointmentType;
import com.glassehr.code.CodeSysTypes.AppointmentType.Field;
import com.glassehr.code.CodeSysTypes.ReasonRule;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeId;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.EmployeeService;
import com.glassehr.employee.RequestActor;
import com.glassehr.appointment.AppointmentDtos.NewHireRequest;
import com.glassehr.org.OrgDept;
import com.glassehr.org.OrgDeptRepository;
import com.glassehr.support.SupportActionContext;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;
import com.glassehr.webhook.WebhookEvent;
import com.glassehr.webhook.WebhookEventType;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 인사발령 등록·수정(미확정만)·확정·삭제(미확정만)·조회. 설계: docs/hr-appointment-design.md.
 *
 * <ul>
 *   <li>발령유형은 공통코드(APPOINTMENT_TYPE)이고, 바꿀 항목·재직상태 변화는 그 코드의 처리방식(sys_type)이 정한다(#142).</li>
 *   <li>근로기준법 제23조 제1항: 사용자는 정당한 이유 없이 해고, 휴직, 정직, 전직, 감봉, 그 밖의 징벌을 하지 못한다.
 *       제27조: 해고 사유는 서면으로 통지한다. 사유 필수 여부는 발령코드별 사유 규칙({@link AppointmentTypeRules})으로
 *       검사한다(필수·선택·조건부: 직급 하향, 직책 해제, 해고 퇴직). DB 는 "NULL 이거나 공백 아님"만 막는다(V053).</li>
 *   <li>남녀고용평등과 일·가정 양립 지원에 관한 법률 제19조(육아휴직): 휴직(LEAVE) 발령으로 등록하고 휴직 시작·종료 예정일을 받는다.
 *       휴직 기간 상한 같은 법정 수치 검사는 이 이슈 범위가 아니다(근태·휴직 이슈에서 legal_rate로 검사).</li>
 *   <li>이전 값은 등록·수정·확정 때마다 발령일 기준 확정 발령 이력({@link AppointmentHistory})으로 다시 채운다.</li>
 *   <li>확정된 발령은 고치거나 지울 수 없다. 되돌릴 때는 취소 발령을 등록·확정한다(#59).</li>
 *   <li>사원 현재 소속·직급·직책·재직상태는 확정 때와 매일 반영 작업에서 오늘 기준 이력 값으로만 바뀐다(#59).</li>
 *   <li>법인 조건(#124, docs/tenant-design.md 5.2): 공개 메서드는 첫 인자 enterCd(세션 현재 법인)의 사원·발령만 본다.
 *       다른 법인 사원·발령 ID 는 없는 것과 같게 404 로 끝난다(존재 여부를 드러내지 않음).</li>
 * </ul>
 * 쓰기 권한(인사담당) 검사는 백엔드 인증·권한 이슈에서 붙인다(사원·계약 API와 같음).
 */
@Service
@Transactional(readOnly = true)
public class AppointmentService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final HrAppointmentRepository appointments;
    private final HrAppointmentCancelRepository cancels;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final OrgDeptRepository depts;
    private final AppointmentNoGenerator apptNos;
    private final Clock clock;
    private final com.glassehr.org.OrgWriteLock orgLock;
    private final AppointmentTypeRules apptTypes;
    private final EnterSettingService settings;
    /** 웹훅 이벤트(#204). 단위 테스트처럼 주입하지 않으면 보내지 않는다. */
    private ApplicationEventPublisher events = e -> { };

    @Autowired
    void setEvents(ApplicationEventPublisher events) {
        this.events = events;
    }

    /** 신규 입사자 입사 발령(#446)이 사원을 만들고 지울 때 쓴다. 기존 단위 테스트처럼 주입하지 않으면 그 흐름만 쓸 수 없다. */
    private EmployeeService hires;

    @Autowired
    void setHires(EmployeeService hires) {
        this.hires = hires;
    }

    /** 퇴직 처리(체크리스트, #18) 기록 확인용. 퇴직 발령 취소가 그 기록을 남겨 둔 채 퇴직일만 지우지 않게 한다. */
    private com.glassehr.retirement.RetirementCaseRepository retirementCases;

    @Autowired(required = false)
    void setRetirementCases(com.glassehr.retirement.RetirementCaseRepository retirementCases) {
        this.retirementCases = retirementCases;
    }

    /** 입사·퇴직 때 로그인 계정 처리(#445). 기존 단위 테스트처럼 주입하지 않으면 계정을 건드리지 않는다. */
    private com.glassehr.auth.AccountAutoService accounts;

    @Autowired(required = false)
    void setAccounts(com.glassehr.auth.AccountAutoService accounts) {
        this.accounts = accounts;
    }

    /** 휴직·복직 발령 확정 때 4대보험 휴직 처리(#493). 기존 단위 테스트처럼 주입하지 않으면 건드리지 않는다. */
    private com.glassehr.payroll.InsuranceLeaveService insuranceLeaves;

    @Autowired(required = false)
    void setInsuranceLeaves(com.glassehr.payroll.InsuranceLeaveService insuranceLeaves) {
        this.insuranceLeaves = insuranceLeaves;
    }

    @Autowired
    public AppointmentService(HrAppointmentRepository appointments, HrAppointmentCancelRepository cancels,
            EmployeeRepository employees, CommonCodeRepository codes, OrgDeptRepository depts,
            AppointmentNoGenerator apptNos, com.glassehr.org.OrgWriteLock orgLock, AppointmentTypeRules apptTypes,
            EnterSettingService settings) {
        this(appointments, cancels, employees, codes, depts, apptNos, orgLock, apptTypes, settings,
                Clock.system(SEOUL));
    }

    AppointmentService(HrAppointmentRepository appointments, HrAppointmentCancelRepository cancels,
            EmployeeRepository employees, CommonCodeRepository codes, OrgDeptRepository depts,
            AppointmentNoGenerator apptNos, com.glassehr.org.OrgWriteLock orgLock, AppointmentTypeRules apptTypes,
            EnterSettingService settings, Clock clock) {
        this.appointments = appointments;
        this.cancels = cancels;
        this.employees = employees;
        this.codes = codes;
        this.depts = depts;
        this.apptNos = apptNos;
        this.orgLock = orgLock;
        this.apptTypes = apptTypes;
        this.settings = settings;
        this.clock = clock.withZone(SEOUL);
    }

    /** 요청 또는 저장된 발령에서 온, 이전 값을 채우기 전의 내용. */
    private record Draft(String typeCode, LocalDate effectiveDate, Long afterDeptId, String afterJobGradeCode,
            String afterJobTitleCode, String reason, LocalDate leaveStartDate, LocalDate leaveEndDate,
            String retireReasonCode, String leaveTypeCode) {
    }

    /** 시스템이 자동으로 만드는 발령(가족돌봄 휴직 승인 등)에 쓸 그 처리방식의 기본 코드(#142). */
    public String systemTypeCode(String enterCd, AppointmentType type) {
        return apptTypes.systemCode(enterCd, type);
    }

    // ---------------------------------------------------------------- 조회

    public List<AppointmentView> listByEmployee(String enterCd, long empId) {
        loadEmployee(enterCd, empId);
        List<HrAppointment> list = appointments.findByEnterCdAndEmpIdOrderByEffectiveDateAscApptIdAsc(enterCd, empId);
        return views(list, linksFor(enterCd, list));
    }

    /** 그 법인 전체 발령. 조건은 모두 선택(확정 여부, 유형, 발령일 from~to 양끝 포함, 부서는 이전·이후 소속 중 하나). 발령일 순. */
    public List<AppointmentView> search(String enterCd, Boolean confirmed, String typeCode, LocalDate from,
            LocalDate to, Long deptId) {
        if (from != null && to != null && to.isBefore(from)) {
            throw AppointmentException.badRequest("조회 종료일은 시작일 이후여야 해요");
        }
        String type = blankToNull(typeCode);
        List<HrAppointment> list = appointments.findByEnterCdOrderByEffectiveDateAscApptIdAsc(enterCd).stream()
                .filter(a -> confirmed == null || a.isConfirmed() == confirmed)
                .filter(a -> type == null || a.getApptTypeCode().equals(type))
                .filter(a -> from == null || !a.getEffectiveDate().isBefore(from))
                .filter(a -> to == null || !a.getEffectiveDate().isAfter(to))
                .filter(a -> deptId == null || deptId.equals(a.before().deptId()) || deptId.equals(a.after().deptId()))
                .toList();
        return views(list, list.isEmpty() ? Map.of() : allLinks(enterCd));
    }

    public AppointmentView get(String enterCd, long apptId) {
        return view(load(enterCd, apptId));
    }

    /**
     * 기준일의 소속·직급·직책·재직상태(확정 발령 이력 기준, 미래 날짜 발령은 그날부터). 입사일 전이면 404.
     * 근태·급여 모듈은 이 메서드로 기준일 소속을 읽는다.
     */
    public AssignmentView assignmentOn(String enterCd, long empId, LocalDate date) {
        Employee e = loadEmployee(enterCd, empId);
        Snapshot s = history(e, null).stateOn(date).orElseThrow(() -> AppointmentException.notFound(
                date + "은(는) 입사일(" + e.getHireDate() + ") 전이라 소속 정보가 없어요"));
        return new AssignmentView(empId, date, s.deptId(), s.jobGradeCode(), s.jobTitleCode(), s.status());
    }

    /**
     * 사원의 휴직 기간 중 from~to(양끝 포함)와 겹치는 것. 근태(연차·육아휴직)가 쓴다.
     * 남녀고용평등과 일·가정 양립 지원에 관한 법률 제19조 육아휴직도 휴직(LEAVE) 발령이라 여기에 들어간다.
     */
    public List<LeavePeriodView> leavePeriods(String enterCd, long empId, LocalDate from, LocalDate to) {
        requirePeriod(from, to);
        Employee e = loadEmployee(enterCd, empId);
        return history(e, null).leavePeriods(from, to).stream().map(LeavePeriodView::of).toList();
    }

    /** 그 법인 모든 사원의 휴직 기간 중 from~to 와 겹치는 것(사원 ID → 휴직 시작일 순). 근태 월 집계용. */
    public List<LeavePeriodView> leavePeriods(String enterCd, LocalDate from, LocalDate to) {
        requirePeriod(from, to);
        // 휴직 종료는 뒤 복직·퇴직 발령으로 정해지므로 사원의 발령 전체로 계산한다
        Map<Long, List<HrAppointment>> byEmp = appointments.findByEnterCdOrderByEffectiveDateAscApptIdAsc(enterCd)
                .stream().collect(Collectors.groupingBy(HrAppointment::getEmpId, TreeMap::new, Collectors.toList()));
        if (byEmp.isEmpty()) {
            return List.of();
        }
        Map<Long, Long> links = allLinks(enterCd);
        Map<Long, Employee> emps = employees.findByEnterCdAndEmpIdIn(enterCd, byEmp.keySet()).stream()
                .collect(Collectors.toMap(Employee::getEmpId, x -> x));
        Map<String, AppointmentType> types = apptTypes.typesOf(enterCd);
        List<LeavePeriodView> out = new ArrayList<>();
        byEmp.forEach((empId, list) -> {
            Employee e = emps.get(empId);
            if (e != null) {
                new AppointmentHistory(e, list, links, types).leavePeriods(from, to).stream()
                        .sorted(Comparator.comparing(AppointmentHistory.LeavePeriod::startDate))
                        .map(LeavePeriodView::of).forEach(out::add);
            }
        });
        return out;
    }

    private Map<Long, AppointmentHistory> histories(String enterCd) {
        Map<Long, List<HrAppointment>> byEmp = appointments.findByEnterCdOrderByEffectiveDateAscApptIdAsc(enterCd)
                .stream().collect(Collectors.groupingBy(HrAppointment::getEmpId));
        Map<Long, Long> links = allLinks(enterCd);
        Map<String, AppointmentType> types = apptTypes.typesOf(enterCd);
        Map<Long, AppointmentHistory> out = new HashMap<>();
        for (Employee e : employees.findByEnterCdOrderByEmpNoAsc(enterCd)) {
            out.put(e.getEmpId(), new AppointmentHistory(e, byEmp.getOrDefault(e.getEmpId(), List.of()), links, types));
        }
        return out;
    }

    /** 확정·미취소 발령 이력에서 사원별 입사일 소속을 한 번에 구한다. */
    public Map<Long, Long> departmentsAtHire(String enterCd) {
        Map<Long, Long> out = new HashMap<>();
        histories(enterCd).forEach((id, history) -> out.put(id, history.departmentAtHire()));
        return out;
    }

    public record Retirement(LocalDate date, String reasonCode) {
    }

    public Map<Long, Retirement> confirmedRetirements(String enterCd) {
        Map<Long, Retirement> out = new HashMap<>();
        histories(enterCd).forEach((id, history) -> history.retirement().ifPresent(a ->
                out.put(id, new Retirement(a.getEffectiveDate(), a.getRetireReasonCode()))));
        return out;
    }

    /**
     * 그 법인 모든 사원의 기준일 소속·직급·직책·재직상태(사원 ID → 값). 입사일 전 사원은 빠진다.
     * 대상자 조건 평가(#212, docs/common-parts-design.md 1.5)가 사원마다 조회하지 않도록 한 번에 읽는다.
     */
    public Map<Long, AssignmentView> assignmentsOn(String enterCd, LocalDate date) {
        Map<Long, AssignmentView> out = new HashMap<>();
        histories(enterCd).forEach((id, history) -> history.stateOn(date).ifPresent(s ->
                out.put(id, new AssignmentView(id, date, s.deptId(), s.jobGradeCode(), s.jobTitleCode(), s.status()))));
        return out;
    }

    /** 부서 폐지 검사: 그 법인 사원별 확정·미취소 발령 이력을 반영하며 한 사람은 한 번만 센다. */
    public long countDeptMembersOnOrAfter(String enterCd, long deptId, LocalDate date) {
        Map<Long, List<HrAppointment>> byEmp = appointments.findByEnterCdOrderByEffectiveDateAscApptIdAsc(enterCd)
                .stream().collect(Collectors.groupingBy(HrAppointment::getEmpId));
        Map<Long, Long> links = allLinks(enterCd);
        Map<String, AppointmentType> types = apptTypes.typesOf(enterCd);
        return employees.findByEnterCdOrderByEmpNoAsc(enterCd).stream()
                .filter(e -> new AppointmentHistory(e, byEmp.getOrDefault(e.getEmpId(), List.of()), links, types)
                        .belongsToDeptOnOrAfter(deptId, date)).count();
    }

    // ---------------------------------------------------------------- 등록·수정·확정·삭제

    @Transactional
    public AppointmentView create(String enterCd, long empId, AppointmentRequest req) {
        Employee e = lockEmployee(enterCd, empId);
        Content c = resolve(e, draftOf(req), null);
        String apptNo = apptNos.next(today().getYear());
        HrAppointment a = appointments.saveAndFlush(new HrAppointment(e.getEnterCd(), apptNo, empId, c, now()));
        events.publishEvent(WebhookEvent.of(e.getEnterCd(), WebhookEventType.APPOINTMENT_CREATED, a.getApptId(), empId));
        return AppointmentView.of(a, null, null);
    }

    /**
     * 신규 입사자 입사 발령(#446, 채용 → 발령 흐름). 사원(사번은 기존 사번 규칙 {@code EmpNoGenerator}, 소속·직급·직책 없음)과
     * 미확정 입사 발령을 한 트랜잭션으로 저장한다. 어느 쪽 검사가 실패해도 둘 다 남지 않는다.
     * 입사일 = 발령일이고, 확정하면 기존 입사 발령 확정과 같이 사원에 소속·직급·직책·재직상태를 반영한다.
     * 확정 전에 이 발령을 지우면({@link #delete}) 함께 만든 사원도 지운다.
     */
    @Transactional
    public AppointmentView createNewHire(String enterCd, NewHireRequest req, RequestActor actor) {
        AppointmentRequest appt = req.appointment();
        if (requireType(enterCd, appt.apptTypeCode()).type() != AppointmentType.HIRE) {
            throw AppointmentException.badRequest("신규 입사자는 입사 처리방식 발령으로만 등록할 수 있어요");
        }
        if (!appt.effectiveDate().equals(req.employee().hireDate())) {
            throw AppointmentException.badRequest("신규 입사자의 입사일은 발령일(" + appt.effectiveDate() + ")과 같아야 해요");
        }
        long empId = hires.createForHireAppointment(enterCd, req.employee(), actor).empId();
        Employee e = lockEmployee(enterCd, empId);
        Content c = resolve(e, draftOf(appt), null);
        String apptNo = apptNos.next(today().getYear());
        HrAppointment a = appointments.saveAndFlush(new HrAppointment(e.getEnterCd(), apptNo, empId, c, true, now()));
        events.publishEvent(WebhookEvent.of(e.getEnterCd(), WebhookEventType.APPOINTMENT_CREATED, a.getApptId(), empId));
        return AppointmentView.of(a, null, null);
    }

    /** 미확정 발령만 고친다. 대상 사원은 바꾸지 않는다(다른 사원이면 지우고 새로 등록). 취소 발령은 고치지 않는다. */
    @Transactional
    public AppointmentView update(String enterCd, long apptId, AppointmentRequest req) {
        Employee e = lockEmployee(enterCd, empIdOf(enterCd, apptId));
        HrAppointment a = loadForUpdate(enterCd, apptId);
        requireUnconfirmed(a, "고칠");
        if (cancels.existsByEnterCdAndCancelApptId(enterCd, apptId)) {
            throw AppointmentException.conflict("취소 발령(" + a.getApptNo() + ")은 고칠 수 없어요. 지우고 다시 등록해 주세요");
        }
        Content c = resolve(e, draftOf(req), apptId);
        Map<String, Object> before = supportFields(a);
        a.update(c, now());
        appointments.saveAndFlush(a);
        events.publishEvent(WebhookEvent.of(e.getEnterCd(), WebhookEventType.APPOINTMENT_UPDATED, apptId, e.getEmpId()));
        // 지원 전환 중이면 변경 전후를 작업 기록에 남긴다(#198, 설계 4.2). 평소엔 아무것도 안 한다.
        SupportActionContext.change("APPOINTMENT", apptId, before, supportFields(a));
        return view(a);
    }

    /** 지원 전환 작업 기록용 화면 표시명·값. */
    private static Map<String, Object> supportFields(HrAppointment a) {
        HrAppointment.Snapshot after = a.after();
        return SupportActionContext.fields("발령종류", a.getApptTypeCode(), "발령일", a.getEffectiveDate(),
                "발령 후 부서", after == null ? null : after.deptId(), "발령 후 직급", after == null ? null : after.jobGradeCode(),
                "발령 후 직책", after == null ? null : after.jobTitleCode(), "발령 후 상태", a.getAfterEmpStatus(),
                "사유", a.getReason(), "휴직 시작일", a.getLeaveStartDate(), "휴직 종료 예정일", a.getLeaveEndDate(),
                "퇴직사유 코드", a.getRetireReasonCode());
    }

    /**
     * 확정. 이전 값을 발령일 기준 이력으로 다시 채우고 규칙을 다시 검사한 뒤 확정 여부·확정일시를 기록하고,
     * 오늘 기준 사원 현재 값을 다시 맞춘다(미래 날짜 발령은 그날 {@link #syncEmployee(String, long)}가 반영).
     * 발령일이 이미 확정된 다른 발령보다 앞서면 거부한다(뒤 발령의 이전 값이 어긋나므로, 뒤 발령을 먼저 취소).
     */
    @Transactional
    public AppointmentView confirm(String enterCd, long apptId) {
        // 부서 폐지 검사와 발령 확정을 직렬화한다. 사원 잠금보다 조직 잠금을 먼저 잡는다.
        orgLock.acquire();
        Employee e = lockEmployee(enterCd, empIdOf(enterCd, apptId));
        HrAppointment a = loadForUpdate(enterCd, apptId);
        requireUnconfirmed(a, "다시 확정할");
        Optional<HrAppointmentCancel> link = cancels.findByEnterCdAndCancelApptId(enterCd, apptId);
        Content c;
        if (link.isPresent()) {
            HrAppointment original = loadForUpdate(enterCd, link.get().getOriginalApptId());
            c = cancelContent(e, original, a.getReason(), apptId);
        } else {
            c = resolve(e, draftOf(e.getEnterCd(), a), apptId);
            HrAppointment last = history(e, apptId).last().orElse(null);
            if (last != null && last.getEffectiveDate().isAfter(c.effectiveDate())) {
                throw AppointmentException.conflict("발령일(" + c.effectiveDate() + ")보다 뒤에 확정된 발령("
                        + last.getApptNo() + ", " + last.getEffectiveDate() + ")이 있어요. 그 발령을 먼저 취소해 주세요");
            }
        }
        AppointmentType confirmedType = storedType(enterCd, a);
        long empId = e.getEmpId();
        if (link.isPresent() && confirmedType == AppointmentType.RETIREMENT) {
            requireNoRetirementCase(enterCd, empId);
        }
        a.confirm(c, now());
        appointments.saveAndFlush(a);
        boolean hire = link.isEmpty() && confirmedType == AppointmentType.HIRE;
        if (confirmedType == AppointmentType.RETIREMENT && hires != null) {
            // 2026-12-26: 퇴직 발령이 재직상태만 바꾸고 근로자 명부 퇴직일을 비워 두어, 퇴직일로 재직을 보는 조직도·인사정보에
            // 계속 재직으로 나왔다. 확정 때 법인 설정 기준으로 퇴직일·사유·보존기한을 함께 채우고, 취소 확정이면 되돌린다.
            if (link.isEmpty()) {
                hires.retireByAppointment(enterCd, empId, retireDateOf(enterCd, a.getEffectiveDate()), a.getRetireReasonCode(),
                        a.getApptId());
            } else {
                // 이 발령이 직접 채운 퇴직 기록만 되돌린다(먼저 있던 기록을 재사용했으면 그대로 둔다)
                hires.undoRetirementByAppointment(enterCd, empId, link.get().getOriginalApptId());
            }
            e = lockEmployee(enterCd, empId);
        }
        apply(e);
        if (accounts != null) {
            // #445: 입사 발령 확정이면 계정을 자동으로 만들고(법인 설정), 퇴직·복직·재입사·취소로 바뀐 재직 상태에 계정을 맞춘다.
            if (hire) {
                accounts.onHired(enterCd, empId);
            }
            accounts.reconcile(enterCd, empId);
        }
        if (insuranceLeaves != null && (confirmedType == AppointmentType.LEAVE || confirmedType == AppointmentType.RETURN)) {
            // #493: 휴직 발령이면 4대보험 휴직 처리 행(법인 설정: 자동 등록·제안·사용 안 함), 복직·취소면 종료일·취소를 맞춘다.
            insuranceLeaves.onAppointmentConfirmed(new com.glassehr.payroll.InsuranceLeaveService.AppointmentEvent(enterCd,
                    empId, confirmedType.name(), apptId, link.map(HrAppointmentCancel::getOriginalApptId).orElse(null),
                    a.getEffectiveDate(), a.getLeaveTypeCode(), a.getLeaveStartDate(), a.getLeaveEndDate()),
                    "APPT:" + a.getApptNo());
        }
        events.publishEvent(WebhookEvent.of(e.getEnterCd(), WebhookEventType.APPOINTMENT_CONFIRMED, apptId, e.getEmpId()));
        return view(a);
    }

    /**
     * 취소 발령 등록(미확정). 확정된 발령을 되돌리는 새 발령으로, 원 발령과 연결한다(hr_appointment_cancel).
     * 유형·발령일은 원 발령과 같고 이전·이후 값은 원 발령의 반대다. 사유 필수 여부는 법인 설정
     * APPOINTMENT_CANCEL_REASON_REQUIRED(기본 필수, 감사 기록용, #142).
     * 이력의 마지막 발령만 취소할 수 있다(뒤 발령부터 차례로). 입사 발령은 취소 발령으로 되돌리지 않는다.
     * 확정하면({@link #confirm}) 원 발령과 취소 발령이 모두 이력 계산에서 빠진다.
     */
    @Transactional
    public AppointmentView cancel(String enterCd, long apptId, CancelRequest req) {
        long empId = empIdOf(enterCd, apptId);
        Employee e = lockEmployee(enterCd, empId);
        HrAppointment original = loadForUpdate(enterCd, apptId);
        if (!original.isConfirmed()) {
            throw AppointmentException.conflict("확정 전 발령(" + original.getApptNo() + ")은 취소 발령 대신 고치거나 지워 주세요");
        }
        if (cancels.existsByEnterCdAndCancelApptId(enterCd, apptId)) {
            throw AppointmentException.conflict("취소 발령(" + original.getApptNo() + ")은 다시 취소할 수 없어요");
        }
        cancels.findByEnterCdAndOriginalApptId(enterCd, apptId).ifPresent(c -> {
            throw AppointmentException.conflict("이 발령(" + original.getApptNo() + ")에는 이미 취소 발령이 있어요");
        });
        Content c = cancelContent(e, original, req.reason(), null);
        String apptNo = apptNos.next(today().getYear());
        LocalDateTime now = now();
        HrAppointment cancel = appointments.saveAndFlush(new HrAppointment(e.getEnterCd(), apptNo, empId, c, now));
        cancels.saveAndFlush(new HrAppointmentCancel(e.getEnterCd(), cancel.getApptId(), apptId, now));
        events.publishEvent(WebhookEvent.of(e.getEnterCd(), WebhookEventType.APPOINTMENT_CANCELLED, cancel.getApptId(),
                empId));
        return AppointmentView.of(cancel, apptId, null);
    }

    /**
     * 미확정 발령만 지운다(잘못 등록한 경우). 확정된 발령은 이력으로 남긴다. 미확정 취소 발령은 연결도 함께 지운다.
     * 신규 입사자와 함께 만든 입사 발령(#446)이면 그 사원도 지운다. 사원에 다른 데이터가 붙었으면 409 로 막고 발령도 남긴다.
     */
    @Transactional
    public void delete(String enterCd, long apptId) {
        long empId = empIdOf(enterCd, apptId);
        lockEmployee(enterCd, empId);
        HrAppointment a = loadForUpdate(enterCd, apptId);
        requireUnconfirmed(a, "지울");
        // cancel_appt_id 는 전체에서 유일하다. 그 법인 연결인지 확인한 뒤 ID 로 지운다.
        Optional<HrAppointmentCancel> link = cancels.findByEnterCdAndCancelApptId(enterCd, apptId);
        if (link.isPresent()) {
            cancels.delete(link.get());
            cancels.flush();
        }
        boolean newHire = a.isNewHire();
        appointments.delete(a);
        appointments.flush();
        if (newHire) {
            hires.deleteHireCandidate(enterCd, empId);
        }
    }

    /**
     * 사원 현재 값(소속·직급·직책·재직상태)을 오늘(서울) 기준 발령 이력으로 맞춘다. 미래 날짜 발령을 그날 반영하려고
     * 매일 부른다({@link AppointmentDailySync}). 입사일 전 사원은 건드리지 않는다.
     * 퇴직일 반영(2026-12-26) 전에 확정된 퇴직 발령이 있고 근로자 명부 퇴직일이 비었으면 지금 법인 설정 기준으로 채운다(퇴직사유가
     * 있을 때만, 없으면 그대로 두고 화면에서 확인).
     *
     * @return 값이 바뀌었으면 true
     */
    @Transactional
    public boolean syncEmployee(String enterCd, long empId) {
        Employee e = lockEmployee(enterCd, empId);
        if (hires != null && e.getRetireDate() == null) {
            Optional<HrAppointment> retired = history(e, null).retirement();
            if (retired.isPresent() && retired.get().getRetireReasonCode() != null) {
                hires.retireByAppointment(enterCd, empId, retireDateOf(enterCd, retired.get().getEffectiveDate()),
                        retired.get().getRetireReasonCode(), retired.get().getApptId());
                e = lockEmployee(enterCd, empId);
                apply(e);
                return true;
            }
        }
        return apply(e);
    }

    // ---------------------------------------------------------------- 반영·이력

    /**
     * 잠근 사원 행에 오늘 기준 이력 값을 쓴다. 사원 정보의 현재 값은 이 경로로만 바뀐다. 값이 같으면 쓰지 않는다.
     * 쓰고 나면 영속성 컨텍스트가 비워지므로 호출 뒤에는 엔티티를 다시 쓰지 않는다.
     */
    private boolean apply(Employee e) {
        Snapshot s = history(e, null).stateOn(today()).orElse(null);
        if (s == null) {
            return false;
        }
        if (Objects.equals(e.getCurrentDeptId(), s.deptId()) && Objects.equals(e.getJobGradeCode(), s.jobGradeCode())
                && Objects.equals(e.getJobTitleCode(), s.jobTitleCode())
                && Objects.equals(e.getEmpStatus(), s.status().name())) {
            return false;
        }
        return employees.applyAppointment(e.getEnterCd(), e.getEmpId(), s.deptId(), s.jobGradeCode(),
                s.jobTitleCode(), s.status().name(), now()) > 0;
    }

    /** 법인 설정 '퇴직 발령일 기준'으로 퇴직 발령일 → 근로자 명부 퇴직일(당일까지 재직). */
    private LocalDate retireDateOf(String enterCd, LocalDate effectiveDate) {
        int mode = settings == null ? 0 : settings.valueToday(enterCd, EnterSettingKey.HR_RETIRE_APPT_DATE_MODE);
        return mode == 1 ? effectiveDate.minusDays(1) : effectiveDate;
    }

    private void requireNoRetirementCase(String enterCd, long empId) {
        if (retirementCases != null && retirementCases.existsByEnterCdAndEmpId(enterCd, empId)) {
            throw AppointmentException.conflict("퇴직 처리(체크리스트)가 등록된 사원이라 퇴직 발령을 취소할 수 없어요. 퇴직 처리 기록을 먼저 정리해 주세요");
        }
    }

    /** 사원의 발령 이력. excludeId 는 계산에서 뺄 발령(수정·확정 중인 자기 자신). */
    private AppointmentHistory history(Employee e, Long excludeId) {
        List<HrAppointment> list = appointments
                .findByEnterCdAndEmpIdOrderByEffectiveDateAscApptIdAsc(e.getEnterCd(), e.getEmpId()).stream()
                .filter(a -> !a.getApptId().equals(excludeId)).toList();
        return new AppointmentHistory(e, list, linksFor(e.getEnterCd(), list), apptTypes.typesOf(e.getEnterCd()));
    }

    /** 저장된 발령의 처리방식. 발령에 쓰인 코드는 지울 수 없어(참조 검사) 항상 있다. */
    private AppointmentType storedType(String enterCd, HrAppointment a) {
        return apptTypes.find(enterCd, a.getApptTypeCode()).map(ApptCode::type)
                .orElseThrow(() -> AppointmentException.conflict("알 수 없는 발령 유형이에요: " + a.getApptTypeCode()));
    }

    /** 취소 발령 내용. 원 발령이 이력의 마지막 발령이어야 한다. selfId 는 확정 중인 취소 발령. */
    private Content cancelContent(Employee e, HrAppointment original, String rawReason, Long selfId) {
        AppointmentType type = storedType(e.getEnterCd(), original);
        if (type == AppointmentType.HIRE) {
            throw AppointmentException.conflict("입사 발령은 취소 발령으로 되돌릴 수 없어요");
        }
        AppointmentHistory h = history(e, selfId);
        if (!original.isConfirmed() || !h.isActive(original.getApptId())) {
            throw AppointmentException.conflict("확정된 발령만 취소할 수 있어요(" + original.getApptNo() + ")");
        }
        HrAppointment last = h.last().orElseThrow();
        if (!last.getApptId().equals(original.getApptId())) {
            throw AppointmentException.conflict("뒤에 확정된 발령(" + last.getApptNo() + ", " + last.getEffectiveDate()
                    + ")이 있어요. 뒤 발령부터 취소해 주세요");
        }
        String reason = blankToNull(rawReason);
        // 취소 사유는 법령 요구가 아니라 감사 기록용 회사 설정(#142). 기본 필수
        if (reason == null && settings.valueToday(e.getEnterCd(), EnterSettingKey.APPOINTMENT_CANCEL_REASON_REQUIRED) == 1) {
            throw AppointmentException.badRequest("발령 사유를 입력해 주세요");
        }
        return new Content(original.getApptTypeCode(), original.getEffectiveDate(), original.after(), original.before(),
                reason, original.getLeaveStartDate(), original.getLeaveEndDate(), original.getRetireReasonCode(),
                original.getLeaveTypeCode());
    }

    private Map<Long, Long> linksFor(String enterCd, Collection<HrAppointment> list) {
        if (list.isEmpty()) {
            return Map.of();
        }
        return toLinkMap(cancels.findByEnterCdAndCancelApptIdIn(enterCd,
                list.stream().map(HrAppointment::getApptId).toList()));
    }

    private Map<Long, Long> allLinks(String enterCd) {
        return toLinkMap(cancels.findByEnterCd(enterCd));
    }

    private static Map<Long, Long> toLinkMap(List<HrAppointmentCancel> links) {
        Map<Long, Long> m = new HashMap<>();
        links.forEach(l -> m.put(l.getCancelApptId(), l.getOriginalApptId()));
        return m;
    }

    private AppointmentView view(HrAppointment a) {
        Long cancelOf = cancels.findByEnterCdAndCancelApptId(a.getEnterCd(), a.getApptId())
                .map(HrAppointmentCancel::getOriginalApptId).orElse(null);
        Long cancelledBy = cancels.findByEnterCdAndOriginalApptId(a.getEnterCd(), a.getApptId())
                .map(HrAppointmentCancel::getCancelApptId).orElse(null);
        return AppointmentView.of(a, cancelOf, cancelledBy);
    }

    private static List<AppointmentView> views(List<HrAppointment> list, Map<Long, Long> links) {
        Map<Long, Long> byOriginal = new HashMap<>();
        links.forEach((cancel, original) -> byOriginal.put(original, cancel));
        return list.stream()
                .map(a -> AppointmentView.of(a, links.get(a.getApptId()), byOriginal.get(a.getApptId()))).toList();
    }

    private static void requirePeriod(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw AppointmentException.badRequest("조회 시작일과 종료일을 입력해 주세요");
        }
        if (to.isBefore(from)) {
            throw AppointmentException.badRequest("조회 종료일은 시작일 이후여야 해요");
        }
    }

    // ---------------------------------------------------------------- 규칙

    /** 유형별 규칙을 검사하고 이전·이후 값을 채운다. selfId 는 수정·확정 중인 발령(자기 자신은 비교에서 뺀다). */
    private Content resolve(Employee e, Draft d, Long selfId) {
        ApptCode code = requireType(e.getEnterCd(), d.typeCode());
        AppointmentType type = code.type();
        LocalDate date = d.effectiveDate();
        List<HrAppointment> others = appointments
                .findByEnterCdAndEmpIdOrderByEffectiveDateAscApptIdAsc(e.getEnterCd(), e.getEmpId()).stream()
                .filter(a -> !a.getApptId().equals(selfId)).toList();
        Map<String, AppointmentType> types = apptTypes.typesOf(e.getEnterCd());
        AppointmentHistory history = new AppointmentHistory(e, others, linksFor(e.getEnterCd(), others), types);

        if (type == AppointmentType.HIRE) {
            if (!date.equals(e.getHireDate())) {
                throw AppointmentException.badRequest("입사 발령일은 입사일(" + e.getHireDate() + ")과 같아야 해요");
            }
            if (others.stream().anyMatch(a -> types.get(a.getApptTypeCode()) == AppointmentType.HIRE)) {
                throw AppointmentException.conflict("이 사원에게는 이미 입사 발령이 있어요");
            }
        } else if (date.isBefore(e.getHireDate())) {
            throw AppointmentException.badRequest("발령일은 입사일(" + e.getHireDate() + ") 이후여야 해요");
        }
        // 퇴직 처리로 퇴직일이 먼저 들어간 사원의 퇴직 발령은 '발령일부터 퇴직' 기준이면 퇴직일 다음 날이 발령일이다
        boolean retirementNextDay = type == AppointmentType.RETIREMENT && e.getRetireDate() != null
                && date.equals(e.getRetireDate().plusDays(1));
        if (e.getRetireDate() != null && date.isAfter(e.getRetireDate()) && !retirementNextDay) {
            throw AppointmentException.badRequest("퇴직일(" + e.getRetireDate() + ") 뒤로는 발령할 수 없어요");
        }

        // 발령일 기준 이력 값(같은 날 앞서 확정된 발령까지 반영). 입사일 이후임을 위에서 검사했다
        // 퇴직일 다음 날 퇴직 발령이면 그날은 이미 퇴직으로 계산되므로 마지막 재직일(퇴직일) 기준 값을 이전 값으로 쓴다
        Snapshot before = type == AppointmentType.HIRE ? Snapshot.NONE
                : history.stateOn(retirementNextDay ? e.getRetireDate() : date).orElseThrow(() -> AppointmentException.badRequest(
                        "발령일은 입사일(" + e.getHireDate() + ") 이후여야 해요"));
        EmpStatus afterStatus = afterStatus(type, before.status());

        Long dept = pick(code, Field.DEPT, d.afterDeptId(), before.deptId());
        String grade = pick(code, Field.GRADE, d.afterJobGradeCode(), before.jobGradeCode());
        String title = pick(code, Field.TITLE, d.afterJobTitleCode(), before.jobTitleCode());
        switch (type) {
            case HIRE -> {
                requirePresent(dept, "입사 발령은 소속 부서를 입력해 주세요");
                requirePresent(grade, "입사 발령은 직급을 입력해 주세요");
            }
            case TRANSFER -> {
                requirePresent(dept, code.code().getCodeName() + " 발령은 옮길 부서를 입력해 주세요");
                requireChanged(dept, before.deptId(), "옮길 부서가 지금 소속과 같아요");
            }
            case GRADE_CHANGE -> {
                requirePresent(grade, code.code().getCodeName() + " 발령은 바뀔 직급을 입력해 주세요");
                requireChanged(grade, before.jobGradeCode(), "바뀔 직급이 지금 직급과 같아요");
            }
            // 이후 직책을 비우면 직책 해제
            case TITLE_CHANGE -> requireChanged(title, before.jobTitleCode(), "바뀔 직책이 지금 직책과 같아요");
            default -> {
            }
        }
        if (type.changes(Field.DEPT) && dept != null) {
            requireDeptOpenOn(e.getEnterCd(), dept, date);
        }
        if (type.changes(Field.GRADE)) {
            requireCode(e.getEnterCd(), CodeGroups.JOB_GRADE, grade, "직급");
        }
        if (type.changes(Field.TITLE)) {
            requireCode(e.getEnterCd(), CodeGroups.JOB_TITLE, title, "직책");
        }

        if (type == AppointmentType.LEAVE) {
            if (d.leaveStartDate() == null || d.leaveEndDate() == null) {
                throw AppointmentException.badRequest("휴직 발령은 휴직 시작일과 종료 예정일을 입력해 주세요");
            }
            if (d.leaveStartDate().isBefore(date)) {
                throw AppointmentException.badRequest("휴직 시작일은 발령일(" + date + ") 이후여야 해요");
            }
            if (d.leaveEndDate().isBefore(d.leaveStartDate())) {
                throw AppointmentException.badRequest("휴직 종료 예정일은 휴직 시작일 이후여야 해요");
            }
        } else if (d.leaveStartDate() != null || d.leaveEndDate() != null) {
            throw AppointmentException.badRequest("휴직 시작·종료 예정일은 휴직 발령에만 입력해요");
        } else if (d.leaveTypeCode() != null) {
            throw AppointmentException.badRequest("휴직 유형은 휴직 발령에만 입력해요");
        }

        CommonCode retireReason = null;
        if (type == AppointmentType.RETIREMENT) {
            if (d.retireReasonCode() != null) {
                retireReason = requireCode(e.getEnterCd(), CodeGroups.RETIREMENT_REASON, d.retireReasonCode(), "퇴직사유");
            }
        } else if (d.retireReasonCode() != null) {
            throw AppointmentException.badRequest("퇴직사유는 퇴직 발령에만 입력해요");
        }

        String reason = blankToNull(d.reason());
        if (reason == null && reasonRequired(e.getEnterCd(), code, before, grade, title, retireReason)) {
            throw AppointmentException.badRequest(code.rule().missingMessage());
        }
        // #115 휴직 유형(연차 출근율의 출근 간주·소정근로일 제외 구분, 근로기준법 제60조 제6항)
        if (type == AppointmentType.LEAVE) {
            if (d.leaveTypeCode() == null) {
                throw AppointmentException.badRequest("휴직 발령은 휴직 유형을 선택해 주세요");
            }
            requireCode(e.getEnterCd(), CodeGroups.LEAVE_OF_ABSENCE_TYPE, d.leaveTypeCode(), "휴직 유형");
        }
        return new Content(code.code().getCode(), date, before, new Snapshot(dept, grade, title, afterStatus), reason,
                d.leaveStartDate(), d.leaveEndDate(), retireReason == null ? null : retireReason.getCode(),
                d.leaveTypeCode());
    }

    /**
     * 발령코드별 사유 규칙(#142). 근로기준법 제23조 제1항: 해고·휴직·정직·전직·감봉·그 밖의 징벌에는 정당한 이유가 필요하고,
     * 제27조: 해고는 사유를 서면으로 통지한다. 조건부(CONDITIONAL)는 징벌·해고에 해당할 수 있는 경우만 필수다.
     * <ul>
     *   <li>직급 변경: 하향(직급 공통코드 정렬 순서가 낮아짐)일 때</li>
     *   <li>직책: 해제(이후 직책 비움)일 때</li>
     *   <li>퇴직: 퇴직사유 처리방식이 해고(DISMISSAL)일 때. 퇴직사유를 모르면 필수로 본다(해고를 빠뜨리지 않게)</li>
     * </ul>
     */
    private boolean reasonRequired(String enterCd, ApptCode code, Snapshot before, String grade, String title,
            CommonCode retireReason) {
        ReasonRule rule = code.rule().reasonRule();
        if (rule != ReasonRule.CONDITIONAL) {
            return rule == ReasonRule.REQUIRED;
        }
        return switch (code.type()) {
            case GRADE_CHANGE -> sortOrder(enterCd, CodeGroups.JOB_GRADE, grade)
                    < sortOrder(enterCd, CodeGroups.JOB_GRADE, before.jobGradeCode());
            case TITLE_CHANGE -> title == null && before.jobTitleCode() != null;
            case RETIREMENT -> retireReason == null
                    || CodeSysTypes.RetirementReason.DISMISSAL.name().equals(retireReason.getProcessType());
            // 조건부는 위 처리방식에만 저장된다(AppointmentTypeRules.update). 그 밖이면 필수로 본다
            default -> true;
        };
    }

    /** 직급 정렬 순서. 코드가 없으면(이전 직급 없음) 가장 낮은 값이라 하향이 되지 않는다. */
    private int sortOrder(String enterCd, String group, String code) {
        if (code == null) {
            return Integer.MIN_VALUE;
        }
        return codes.findByEnterCdAndGroupCodeAndCode(enterCd, group, code).map(CommonCode::getSortOrder)
                .orElse(Integer.MIN_VALUE);
    }

    private static EmpStatus afterStatus(AppointmentType type, EmpStatus before) {
        return switch (type) {
            case HIRE -> EmpStatus.ACTIVE;
            case LEAVE -> {
                if (before != EmpStatus.ACTIVE) {
                    throw AppointmentException.conflict("재직 중인 사원만 휴직 발령을 할 수 있어요(지금 " + label(before) + ")");
                }
                yield EmpStatus.ON_LEAVE;
            }
            case RETURN -> {
                if (before != EmpStatus.ON_LEAVE) {
                    throw AppointmentException.conflict("휴직 중인 사원만 복직 발령을 할 수 있어요(지금 " + label(before) + ")");
                }
                yield EmpStatus.ACTIVE;
            }
            case RETIREMENT -> {
                requireNotRetired(before);
                yield EmpStatus.RETIRED;
            }
            case TRANSFER, GRADE_CHANGE, TITLE_CHANGE, RECORD_ONLY -> {
                requireNotRetired(before);
                yield before;
            }
        };
    }

    private static void requireNotRetired(EmpStatus s) {
        if (s == EmpStatus.RETIRED) {
            throw AppointmentException.conflict("퇴직한 사원에게는 발령할 수 없어요");
        }
    }

    private static String label(EmpStatus s) {
        return switch (s) {
            case ACTIVE -> "재직";
            case ON_LEAVE -> "휴직";
            case RETIRED -> "퇴직";
        };
    }

    /** 유형이 바꾸는 항목이면 보낸 값, 아니면 이전 값. 바꾸지 않는 항목을 다른 값으로 보내면 거부한다. */
    private static <T> T pick(ApptCode code, Field f, T sent, T before) {
        if (code.type().changes(f)) {
            return sent;
        }
        if (sent != null && !sent.equals(before)) {
            throw AppointmentException.badRequest(code.code().getCodeName() + " 발령에서는 " + f.label() + "을(를) 바꿀 수 없어요");
        }
        return before;
    }

    private static void requirePresent(Object v, String message) {
        if (v == null) {
            throw AppointmentException.badRequest(message);
        }
    }

    private static void requireChanged(Object after, Object before, String message) {
        if (Objects.equals(after, before)) {
            throw AppointmentException.badRequest(message);
        }
    }

    /** 공통코드는 법인별(#121)이라 사원의 법인에서 찾는다. 처리방식·사유 규칙은 그 코드의 것(#142). */
    private ApptCode requireType(String enterCd, String code) {
        ApptCode c = apptTypes.find(enterCd, code)
                .orElseThrow(() -> AppointmentException.badRequest("없는 발령 유형 코드예요: " + code));
        if (!c.code().isActive()) {
            throw AppointmentException.badRequest("사용하지 않는 발령 유형 코드예요: " + code);
        }
        return c;
    }

    /** null 은 허용(직책 없음). 값이 있으면 사용 중인 공통코드여야 한다. */
    private CommonCode requireCode(String enterCd, String group, String code, String label) {
        if (code == null) {
            return null;
        }
        CommonCode c = codes.findByEnterCdAndGroupCodeAndCode(enterCd, group, code).orElse(null);
        if (c == null) {
            throw AppointmentException.badRequest("없는 " + label + " 코드예요: " + code);
        }
        if (!c.isActive()) {
            throw AppointmentException.badRequest("사용하지 않는 " + label + " 코드예요: " + code);
        }
        return c;
    }

    /**
     * 옮길 부서는 발령일에 이미 신설되어 있고 폐지(예정)가 아니어야 한다. 사원 입사 등록 규칙(EmployeeService)과 같다.
     * 폐지 예정 부서로 보내면 폐지일 뒤에도 재직자가 남는다.
     */
    private void requireDeptOpenOn(String enterCd, long deptId, LocalDate d) {
        // 사원과 같은 법인 부서만(#122, V035 복합 FK). 다른 법인 부서는 없는 부서와 같게 거부한다.
        OrgDept dept = depts.findByEnterCdAndDeptId(enterCd, deptId)
                .orElseThrow(() -> AppointmentException.badRequest("부서가 없어요: " + deptId));
        if (dept.getValidFrom().isAfter(d)) {
            throw AppointmentException.badRequest("부서 " + dept.getDeptCode() + "는 발령일(" + d + ")에 존속하지 않아요");
        }
        if (dept.getValidTo() != null) {
            throw AppointmentException.badRequest("부서 " + dept.getDeptCode() + "는 폐지되었거나 폐지가 예정되어 있어요(폐지일 "
                    + dept.getValidTo() + "). 다른 부서를 선택해 주세요");
        }
    }

    private static void requireUnconfirmed(HrAppointment a, String verb) {
        if (a.isConfirmed()) {
            throw AppointmentException.conflict("확정된 발령(" + a.getApptNo() + ")은 " + verb
                    + " 수 없어요. 바뀐 내용은 새 발령으로 등록해 주세요");
        }
    }

    private static Draft draftOf(AppointmentRequest r) {
        return new Draft(r.apptTypeCode().strip(), r.effectiveDate(), r.afterDeptId(),
                blankToNull(r.afterJobGradeCode()), blankToNull(r.afterJobTitleCode()), r.reason(),
                r.leaveStartDate(), r.leaveEndDate(), blankToNull(r.retireReasonCode()),
                blankToNull(r.leaveTypeCode()));
    }

    /** 확정용: 저장된 발령에서 유형이 바꾸는 이후 값만 가져온다(나머지는 확정 시점의 이전 값으로 다시 채움). */
    private Draft draftOf(String enterCd, HrAppointment a) {
        AppointmentType t = storedType(enterCd, a);
        Snapshot after = a.after();
        return new Draft(a.getApptTypeCode(), a.getEffectiveDate(),
                t.changes(Field.DEPT) ? after.deptId() : null,
                t.changes(Field.GRADE) ? after.jobGradeCode() : null,
                t.changes(Field.TITLE) ? after.jobTitleCode() : null,
                a.getReason(), a.getLeaveStartDate(), a.getLeaveEndDate(), a.getRetireReasonCode(),
                a.getLeaveTypeCode());
    }

    // ---------------------------------------------------------------- 읽기·잠금 (모두 법인 조건, #124)

    private HrAppointment load(String enterCd, long apptId) {
        return appointments.findByEnterCdAndApptId(enterCd, apptId)
                .orElseThrow(() -> AppointmentException.notFound("발령이 없어요: " + apptId));
    }

    /** 쓰기용 1단계: 발령 엔티티를 올리지 않고 사원 ID만 읽는다. */
    private long empIdOf(String enterCd, long apptId) {
        return appointments.findEmpIdByApptId(enterCd, apptId)
                .orElseThrow(() -> AppointmentException.notFound("발령이 없어요: " + apptId));
    }

    /** 쓰기용 2단계: 사원 잠금 뒤 발령 행을 잠가 읽는다(대기 중 다른 요청이 확정했으면 그 결과를 읽는다). */
    private HrAppointment loadForUpdate(String enterCd, long apptId) {
        return appointments.findForUpdate(enterCd, apptId)
                .orElseThrow(() -> AppointmentException.notFound("발령이 없어요: " + apptId));
    }

    private Employee loadEmployee(String enterCd, long empId) {
        return employees.findByEnterCdAndEmpId(enterCd, empId)
                .orElseThrow(() -> AppointmentException.notFound("사원이 없어요: " + empId));
    }

    /** 같은 사원의 발령 쓰기를 직렬화한다(입사 발령 중복·재직상태 검사가 엇갈리지 않게). */
    private Employee lockEmployee(String enterCd, long empId) {
        return employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AppointmentException.notFound("사원이 없어요: " + empId));
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
