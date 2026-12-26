package com.glassehr.employee;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CodeSysTypes.EmploymentType;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee.BasicInfo;
import com.glassehr.employee.Employee.InitialAssignment;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeDtos.EmployeeSummary;
import com.glassehr.employee.EmployeeDtos.EmployeeUpdateRequest;
import com.glassehr.employee.EmployeeDtos.EmployeeView;
import com.glassehr.employee.EmployeeDtos.RetirementRequest;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.org.OrgDept;
import com.glassehr.org.OrgDeptRepository;
import com.glassehr.org.OrgWriteLock;
import com.glassehr.support.SupportActionContext;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import com.glassehr.webhook.WebhookEvent;
import com.glassehr.webhook.WebhookEventType;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사원 기본정보(근로자 명부) 등록·수정·조회·퇴직 처리. 설계: docs/employee-design.md.
 *
 * <ul>
 *   <li>근로기준법 제41조·같은 법 시행령 제20조: 명부 기재사항을 받는다.</li>
 *   <li>현재 소속·직급·직책은 입사 등록 때만 넣고, 수정 API로는 바꾸지 않는다(인사발령 이슈에서 발령으로만 바꿈).</li>
 *   <li>근로기준법 제42조: 퇴직 처리 때 보존기한(퇴직일 + legal_rate 보존 연수)을 함께 저장한다.</li>
 *   <li>주민등록번호는 {@link RrnService}가 암호화해 따로 저장한다. 응답에는 마스킹 값만 넣는다.</li>
 * </ul>
 * 쓰기 권한(인사담당) 검사는 백엔드 인증·권한 이슈에서 붙인다(원문 조회 권한만 지금 검사).
 */
@Service
@Transactional(readOnly = true)
public class EmployeeService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final EmployeeRepository employees;
    private final EmpNoGenerator empNos;
    private final CommonCodeRepository codes;
    private final OrgDeptRepository depts;
    private final RrnService rrns;
    private final RecordRetentionCalculator retention;
    private final OrgWriteLock orgLock;
    private final Clock clock;
    /** 웹훅 이벤트(#204). 단위 테스트처럼 주입하지 않으면 보내지 않는다. */
    private ApplicationEventPublisher events = e -> { };

    @Autowired
    void setEvents(ApplicationEventPublisher events) {
        this.events = events;
    }

    /** 신규 등록 때 로그인 계정 자동 만들기(#445). 단위 테스트처럼 주입하지 않으면 만들지 않는다. */
    private com.glassehr.auth.AccountAutoService accounts;

    @Autowired(required = false)
    void setAccounts(com.glassehr.auth.AccountAutoService accounts) {
        this.accounts = accounts;
    }

    @Autowired
    public EmployeeService(EmployeeRepository employees, EmpNoGenerator empNos, CommonCodeRepository codes,
            OrgDeptRepository depts, RrnService rrns, RecordRetentionCalculator retention, OrgWriteLock orgLock) {
        this(employees, empNos, codes, depts, rrns, retention, orgLock, Clock.system(SEOUL));
    }

    EmployeeService(EmployeeRepository employees, EmpNoGenerator empNos, CommonCodeRepository codes,
            OrgDeptRepository depts, RrnService rrns, RecordRetentionCalculator retention, OrgWriteLock orgLock,
            Clock clock) {
        this.employees = employees;
        this.empNos = empNos;
        this.codes = codes;
        this.depts = depts;
        this.rrns = rrns;
        this.retention = retention;
        this.orgLock = orgLock;
        this.clock = clock.withZone(SEOUL);
    }

    // ---------------------------------------------------------------- 조회

    /** enterCd 는 세션의 현재 법인. 다른 법인 사원은 보이지 않는다(#123). */
    public List<EmployeeSummary> list(String enterCd, boolean includeRetired) {
        List<Employee> rows = includeRetired ? employees.findByEnterCdOrderByEmpNoAsc(enterCd)
                : employees.findByEnterCdAndRetireDateIsNullOrderByEmpNoAsc(enterCd);
        return rows.stream().map(EmployeeSummary::of).toList();
    }

    public EmployeeView get(String enterCd, long empId) {
        Employee e = load(enterCd, empId);
        return EmployeeView.of(e, rrns.masked(enterCd, empId).orElse(null));
    }

    // ---------------------------------------------------------------- 등록

    /** enterCd 는 로그인 세션의 현재 법인(AuthUser.enterCd). 사업장·공통코드·사번 순번을 이 법인 안에서 찾는다(#121). */
    @Transactional
    public EmployeeView create(String enterCd, EmployeeCreateRequest req, RequestActor actor) {
        EmployeeView v = create(enterCd, req, actor, new InitialAssignment(req.deptId(), blankToNull(req.jobGradeCode()),
                blankToNull(req.jobTitleCode())));
        if (accounts != null) {
            // #445: 인사정보 신규 등록이면 법인 설정대로 로그인 계정을 자동으로 만든다(입사일이 미래면 입사일에 사용).
            accounts.onHired(enterCd, v.empId());
        }
        return v;
    }

    /** 사원 가져오기 되돌리기 전에 {@link #create}가 자동으로 만든(아직 쓰지 않은) 계정과 그 안내를 지운다(#445). */
    @Transactional
    public void discardAutoAccountForImportUndo(String enterCd, long empId) {
        if (accounts != null) {
            accounts.discardForImportUndo(enterCd, empId);
        }
    }

    /**
     * 인사발령 화면의 신규 입사자 입사 발령(#446)이 함께 만드는 사원. 사번·명부 검사는 {@link #create}와 같다.
     * 소속·직급·직책은 입사 발령 확정 때 반영하므로 여기서는 비워 두고, 주민등록번호는 받지 않는다(인사정보 보호 흐름에서 입력).
     * 확정 전에는 소속이 없는 사원이고, 입사일이 오늘 뒤면 화면에 입사예정으로 보인다.
     */
    @Transactional
    public EmployeeView createForHireAppointment(String enterCd, EmployeeCreateRequest req, RequestActor actor) {
        if (req.rrn() != null) {
            throw EmployeeException.badRequest("주민등록번호는 인사정보 화면에서 입력해 주세요");
        }
        if (req.deptId() != null || blankToNull(req.jobGradeCode()) != null || blankToNull(req.jobTitleCode()) != null) {
            throw EmployeeException.badRequest("신규 입사자의 소속·직급·직책은 발령 칸에 입력해 주세요");
        }
        return create(enterCd, req, actor, new InitialAssignment(null, null, null));
    }

    /**
     * 확정 전 신규 입사자 입사 발령을 지울 때 함께 만든 사원을 지운다(#446). 근로기준법 제42조 보존 대상은 근로를 시작한
     * 근로자의 서류이므로, 확정 전에 잘못 등록한 입사예정자 행은 지울 수 있다고 본다(입사 확정된 사원은 지우지 않는다).
     * 그사이 계정·근태·계약·주민등록번호 등 다른 데이터가 이 사원을 가리키면 FK 가 막으므로 409 로 거부한다(그 데이터는 지우지 않는다).
     * 사번 순번은 되돌리지 않는다(지운 사번을 다른 사원에게 다시 주지 않음, 가져오기 되돌리기와 같음).
     */
    @Transactional
    public void deleteHireCandidate(String enterCd, long empId) {
        Employee e = load(enterCd, empId);
        try {
            employees.delete(e);
            employees.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException ex) {
            throw EmployeeException.conflict("이 입사예정 사원(" + e.getEmpNo() + ")에 계정·근태·계약·주민등록번호 등 다른 데이터가"
                    + " 이미 연결되어 지울 수 없어요. 연결된 데이터를 먼저 정리하거나 발령을 확정해 주세요");
        }
    }

    private EmployeeView create(String enterCd, EmployeeCreateRequest req, RequestActor actor, InitialAssignment first) {
        BasicInfo info = basicInfo(req.name(), req.gender(), req.birthDate(), req.address(), req.careerHistory(),
                req.jobDescription(), req.jobFamilyCode(), req.renewalDate(), req.contractStartDate(),
                req.contractEndDate(), req.employmentTypeCode(), req.weeklyContractMinutes(), req.workLocationCode(),
                req.employmentNote(), req.otherNote());
        validate(enterCd, info, req.hireDate());
        String workEmail = workEmail(enterCd, req.workEmail(), 0L);
        if (first.deptId() != null) {
            // 부서 폐지(OrgDeptService.close)와 같은 조직 쓰기 잠금을 잡아, 폐지 검사와 입사 등록이 엇갈려 둘 다 통과하지 않게 한다.
            orgLock.acquire();
            requireDeptOpenOn(enterCd, first.deptId(), req.hireDate());
        }
        requireCode(enterCd, CodeGroups.JOB_GRADE, first.jobGradeCode(), "직급", false);
        requireCode(enterCd, CodeGroups.JOB_TITLE, first.jobTitleCode(), "직책", false);

        String empNo = empNos.next(enterCd, req.siteCode(), req.hireDate());
        Employee created = new Employee(enterCd, empNo, req.siteCode(), req.hireDate(), info, first, now());
        created.changeWorkEmail(workEmail);
        Employee e = employees.saveAndFlush(created);
        String masked = null;
        if (req.rrn() != null) {
            masked = rrns.save(enterCd, e.getEmpId(), req.rrn(), actor);
        }
        events.publishEvent(WebhookEvent.of(e.getEnterCd(), WebhookEventType.EMPLOYEE_CREATED, e.getEmpId(), e.getEmpId()));
        return EmployeeView.of(e, masked);
    }

    /**
     * 엑셀 일괄 등록 미리보기용: {@link #create}와 같은 검사(날짜 순서·공통코드·첫 소속 부서)를 저장 없이 한다.
     * 실패하면 {@link EmployeeException}. 사업장·주민등록번호 중복은 {@link EmployeeImportTarget}이 따로 본다.
     *
     * <p>호출자(미리보기)가 이 예외를 행 오류로 모으므로, 예외가 둘러싼 트랜잭션을 rollback-only 로 만들지 않게
     * {@code noRollbackFor}를 둔다. 없으면 미리보기 트랜잭션 종료 때 UnexpectedRollbackException(500)이 난다.
     */
    @Transactional(readOnly = true, noRollbackFor = EmployeeException.class)
    public void checkCreate(String enterCd, EmployeeCreateRequest req) {
        BasicInfo info = basicInfo(req.name(), req.gender(), req.birthDate(), req.address(), req.careerHistory(),
                req.jobDescription(), req.jobFamilyCode(), req.renewalDate(), req.contractStartDate(),
                req.contractEndDate(), req.employmentTypeCode(), req.weeklyContractMinutes(), req.workLocationCode(),
                req.employmentNote(), req.otherNote());
        validate(enterCd, info, req.hireDate());
        workEmail(enterCd, req.workEmail(), 0L);
        if (req.deptId() != null) {
            requireDeptOpenOn(enterCd, req.deptId(), req.hireDate());
        }
        requireCode(enterCd, CodeGroups.JOB_GRADE, blankToNull(req.jobGradeCode()), "직급", false);
        requireCode(enterCd, CodeGroups.JOB_TITLE, blankToNull(req.jobTitleCode()), "직책", false);
    }

    // ---------------------------------------------------------------- 수정

    /** 지원 전환 작업 기록용 화면 표시명·값(인적사항 수정이 바꾸는 항목). */
    private static Map<String, Object> supportFields(Employee e) {
        return SupportActionContext.fields("이름", e.getName(), "성별", e.getGender(), "생년월일", e.getBirthDate(),
                "주소", e.getAddress(), "경력", e.getCareerHistory(), "담당업무", e.getJobDescription(),
                "직군", e.getJobFamilyCode(), "갱신일", e.getRenewalDate(), "계약시작일", e.getContractStartDate(),
                "계약종료일", e.getContractEndDate(), "고용형태", e.getEmploymentTypeCode(),
                "주 소정근로시간(분)", e.getWeeklyContractMinutes(), "근무지", e.getWorkLocationCode(),
                "고용 메모", e.getEmploymentNote(), "기타 메모", e.getOtherNote(), "회사 이메일", e.getWorkEmail());
    }

    /** 명부 기본정보 수정. 소속·직급·직책·사번·입사일·퇴직 정보는 바꾸지 않는다. */
    @Transactional
    public EmployeeView update(String enterCd, long empId, EmployeeUpdateRequest req) {
        Employee e = loadForUpdate(enterCd, empId);
        BasicInfo info = basicInfo(req.name(), req.gender(), req.birthDate(), req.address(), req.careerHistory(),
                req.jobDescription(), req.jobFamilyCode(), req.renewalDate(), req.contractStartDate(),
                req.contractEndDate(), req.employmentTypeCode(), req.weeklyContractMinutes(), req.workLocationCode(),
                req.employmentNote(), req.otherNote());
        validate(e.getEnterCd(), info, e.getHireDate());
        String workEmail = workEmail(e.getEnterCd(), req.workEmail(), empId);
        List<String> changed = new ArrayList<>(WebhookEvent.changedComponents(e.basicInfo(), info));
        if (!Objects.equals(e.getWorkEmail(), workEmail)) {
            changed.add("workEmail");
        }
        Map<String, Object> before = supportFields(e);
        e.updateBasicInfo(info, now());
        e.changeWorkEmail(workEmail);
        employees.saveAndFlush(e);
        if (!changed.isEmpty()) {
            // 웹훅 본문에는 바뀐 항목 이름만 넣는다(값은 Open API 로 조회, #204).
            events.publishEvent(new WebhookEvent(e.getEnterCd(), WebhookEventType.EMPLOYEE_UPDATED, empId, empId, changed));
        }
        // 지원 전환 중이면 변경 전후를 작업 기록에 남긴다(#198, 설계 4.2 — 값은 기록할 때 마스킹). 평소엔 아무것도 안 한다.
        SupportActionContext.change("EMPLOYEE", empId, before, supportFields(e));
        return EmployeeView.of(e, rrns.masked(enterCd, empId).orElse(null));
    }

    // ---------------------------------------------------------------- 퇴직

    /**
     * 해고·퇴직·사망 처리. 시행령 제20조의 "해고, 퇴직 또는 사망한 경우 그 연월일과 사유"를 기록하고,
     * 근로기준법 제42조 보존기한을 계산해 저장한다. 한 번 퇴직 처리한 사원은 다시 처리하지 않는다(정정은 후속 이슈).
     */
    @Transactional
    public EmployeeView retire(String enterCd, long empId, RetirementRequest req) {
        Employee e = loadForUpdate(enterCd, empId);
        if (e.isRetired()) {
            throw EmployeeException.conflict("이미 퇴직 처리된 사원이에요(퇴직일 " + e.getRetireDate() + ")");
        }
        return record(e, req, null);
    }

    /**
     * 퇴직 처리(체크리스트, #18) 등록용 근로자 명부 기록. 퇴직 발령 확정이 이미 같은 퇴직일로 기록했으면(발령이 직접 채운 기록)
     * 그 기록을 유지하고 상세 사유만 보탠다(2026-12-26: 발령 확정 → 퇴직 처리 순서도 되게). 퇴직사유가 발령과 다르면 409.
     * 그 밖에는 {@link #retire}와 같다.
     */
    @Transactional
    public EmployeeView retireForCase(String enterCd, long empId, RetirementRequest req) {
        Employee e = loadForUpdate(enterCd, empId);
        if (e.isRetired() && e.getRetireApptId() != null && e.getRetireDate().equals(req.retireDate())) {
            String reason = req.reasonCode().strip();
            if (!reason.equals(e.getRetireReasonCode())) {
                throw EmployeeException.conflict("퇴직 발령의 퇴직사유(" + e.getRetireReasonCode() + ")와 같은 사유로 등록해 주세요");
            }
            String detail = blankToNull(req.reasonDetail());
            if (detail != null) {
                e.retire(e.getRetireDate(), reason, detail, e.getRecordRetentionUntil(), e.getRetireApptId(), now());
                employees.saveAndFlush(e);
            }
            return EmployeeView.of(e, rrns.masked(enterCd, empId).orElse(null));
        }
        if (e.isRetired()) {
            throw EmployeeException.conflict("이미 퇴직 처리된 사원이에요(퇴직일 " + e.getRetireDate() + ")");
        }
        return record(e, req, null);
    }

    /** 근로자 명부 퇴직 기록(시행령 제20조 기재사항, 근로기준법 제42조 보존기한). apptId = 기록을 채운 퇴직 발령. */
    private EmployeeView record(Employee e, RetirementRequest req, Long apptId) {
        String enterCd = e.getEnterCd();
        long empId = e.getEmpId();
        if (req.retireDate().isBefore(e.getHireDate())) {
            throw EmployeeException.badRequest("퇴직일은 입사일(" + e.getHireDate() + ") 이후여야 해요");
        }
        String reason = req.reasonCode().strip();
        requireCode(e.getEnterCd(), CodeGroups.RETIREMENT_REASON, reason, "퇴직 사유", true);
        LocalDate until;
        try {
            until = retention.retentionUntil(req.retireDate());
        } catch (LegalRateException ex) {
            throw EmployeeException.conflict(
                    "근로자 명부 보존 기간 기준값(legal_rate " + ex.itemCode() + ")이 " + req.retireDate()
                            + " 기준으로 등록되어 있지 않아 퇴직 처리를 할 수 없어요. 관리자에게 기준값 입력을 요청해 주세요");
        }
        e.retire(req.retireDate(), reason, blankToNull(req.reasonDetail()), until, apptId, now());
        employees.saveAndFlush(e);
        events.publishEvent(WebhookEvent.of(e.getEnterCd(), WebhookEventType.EMPLOYEE_RETIRED, empId, empId));
        return EmployeeView.of(e, rrns.masked(enterCd, empId).orElse(null));
    }

    /**
     * 퇴직 발령 확정으로 근로자 명부 퇴직일·사유·보존기한을 채운다(2026-12-26). 이미 같은 퇴직일로 퇴직 처리돼 있으면 그대로 두고,
     * 다른 퇴직일이면 409(퇴직 처리 화면에서 넣은 값과 어긋나지 않게). 퇴직사유는 근로자 명부 기재사항(시행령 제20조)이라 필수다.
     * 직접 채운 경우에만 apptId 를 기록에 남겨, 그 발령 취소만 되돌리게 한다({@link #undoRetirementByAppointment}).
     */
    @Transactional
    public void retireByAppointment(String enterCd, long empId, LocalDate retireDate, String reasonCode, long apptId) {
        Employee e = loadForUpdate(enterCd, empId);
        if (e.isRetired()) {
            if (!e.getRetireDate().equals(retireDate)) {
                throw EmployeeException.conflict("이미 퇴직일 " + e.getRetireDate() + "로 퇴직 처리된 사원이에요. 이 발령의 퇴직일("
                        + retireDate + ")과 맞춰 주세요");
            }
            return;
        }
        if (reasonCode == null || reasonCode.isBlank()) {
            throw EmployeeException.badRequest("퇴직 발령을 확정하려면 퇴직사유를 선택해 주세요(근로자 명부 기재사항)");
        }
        record(e, new RetirementRequest(retireDate, reasonCode, null), apptId);
    }

    /**
     * 퇴직 발령 취소 확정으로 그 발령이 직접 채운 퇴직 기록을 되돌린다(2026-12-26). 퇴직 처리 화면·퇴직 API 로 먼저 넣은 기록을
     * 발령이 재사용했으면(기록의 발령 ID 가 다르거나 없으면) 건드리지 않는다. 퇴직 처리(체크리스트) 기록이 있는지는 호출자가 먼저 검사한다.
     */
    @Transactional
    public void undoRetirementByAppointment(String enterCd, long empId, long apptId) {
        Employee e = loadForUpdate(enterCd, empId);
        if (e.isRetired() && Long.valueOf(apptId).equals(e.getRetireApptId())) {
            e.cancelRetirement(now());
            employees.saveAndFlush(e);
        }
    }

    // ---------------------------------------------------------------- 검사

    /** 그 법인 사원만. 다른 법인 사원 ID 는 없는 사원과 같은 404(존재 여부를 드러내지 않음, docs/tenant-design.md 5.2). */
    Employee load(String enterCd, long empId) {
        return employees.findByEnterCdAndEmpId(enterCd, empId).orElseThrow(() -> EmployeeException.notFound(empId));
    }

    /** 쓰기용: 행을 잠가 읽는다(수정과 퇴직 처리가 서로의 결과를 덮어쓰지 않게). 그 법인 사원만. */
    private Employee loadForUpdate(String enterCd, long empId) {
        return employees.findForUpdate(enterCd, empId).orElseThrow(() -> EmployeeException.notFound(empId));
    }

    private static BasicInfo basicInfo(String name, String gender, LocalDate birthDate, String address,
            String careerHistory, String jobDescription, String jobFamilyCode, LocalDate renewalDate,
            LocalDate contractStartDate, LocalDate contractEndDate, String employmentTypeCode,
            Integer weeklyContractMinutes, String workLocationCode, String employmentNote, String otherNote) {
        return new BasicInfo(name.strip(), gender, birthDate, address.strip(), blankToNull(careerHistory),
                jobDescription.strip(), blankToNull(jobFamilyCode), renewalDate, contractStartDate, contractEndDate,
                employmentTypeCode.strip(), weeklyContractMinutes, blankToNull(workLocationCode),
                blankToNull(employmentNote), blankToNull(otherNote));
    }

    /**
     * 회사 이메일 정리·검사(#205). 앞뒤 공백을 빼고 소문자로 바꾼다(SSO 이메일 매핑이 소문자로 비교). 같은 고객사의 다른 사원이
     * 쓰고 있으면 409 — 고객사 안 유일(DB 는 법인 안 유일만 지킴, V071). 비어 있으면 null.
     *
     * @param empId 수정이면 그 사원(자기 자신은 제외), 등록이면 0
     */
    private String workEmail(String enterCd, String raw, long empId) {
        String v = blankToNull(raw);
        if (v == null) {
            return null;
        }
        v = v.toLowerCase(Locale.ROOT);
        if (employees.countWorkEmailInTenant(enterCd, v, empId) > 0) {
            throw EmployeeException.conflict("같은 회사에서 이미 쓰는 회사 이메일이에요");
        }
        return v;
    }

    /** 날짜 순서·코드 존재·계약기간 검사. DB CHECK(V009)와 같은 규칙을 먼저 검사해 알기 쉬운 메시지를 준다. */
    private void validate(String enterCd, BasicInfo i, LocalDate hireDate) {
        if (!i.birthDate().isBefore(hireDate)) {
            throw EmployeeException.badRequest("생년월일은 입사일보다 앞이어야 해요");
        }
        if (i.renewalDate() != null && i.renewalDate().isBefore(hireDate)) {
            throw EmployeeException.badRequest("고용갱신일은 입사일 이후여야 해요");
        }
        if (i.contractEndDate() != null && i.contractStartDate() == null) {
            throw EmployeeException.badRequest("계약 종료일을 쓰려면 계약 시작일도 입력해 주세요");
        }
        if (i.contractEndDate() != null && i.contractEndDate().isBefore(i.contractStartDate())) {
            throw EmployeeException.badRequest("계약 종료일은 계약 시작일 이후여야 해요");
        }
        CommonCode type = requireCode(enterCd, CodeGroups.EMPLOYMENT_TYPE, i.employmentTypeCode(), "고용형태", true);
        // 기간제법 제2조 제1호: 기간제근로자(처리방식 FIXED_TERM·FIXED_TERM_PART_TIME, #141)는 계약기간이 있어야 한다
        if (EmploymentType.of(type).fixedTerm() && i.contractEndDate() == null) {
            throw EmployeeException.badRequest("기간제 근로자는 계약기간(시작일·종료일)을 입력해 주세요");
        }
        requireCode(enterCd, CodeGroups.JOB_FAMILY, i.jobFamilyCode(), "직군", false);
        requireCode(enterCd, CodeGroups.WORK_LOCATION, i.workLocationCode(), "근무지", false);
    }

    /** 그 법인에서 사용 중인 공통코드인지. required=false 이면 null 을 허용한다. */
    private CommonCode requireCode(String enterCd, String group, String code, String label, boolean required) {
        if (code == null) {
            if (required) {
                throw EmployeeException.badRequest(label + "을(를) 선택해 주세요");
            }
            return null;
        }
        CommonCode c = codes.findByEnterCdAndGroupCodeAndCode(enterCd, group, code).orElse(null);
        if (c == null) {
            throw EmployeeException.badRequest("없는 " + label + " 코드예요: " + code);
        }
        if (!c.isActive()) {
            throw EmployeeException.badRequest("사용하지 않는 " + label + " 코드예요: " + code);
        }
        return c;
    }

    /**
     * 첫 소속 부서는 입사일에 이미 신설되어 있고, 폐지일이 정해지지 않은 부서여야 한다.
     * 입사 등록은 소속 종료일·퇴직일 없이 기한 없는 배정을 만들므로, 폐지(예정) 부서에 넣으면 폐지일 뒤에도
     * 재직자가 남는다. 재직자가 있는 부서의 폐지를 거부하는 규칙(OrgDeptService.close)과 맞춘다.
     */
    private void requireDeptOpenOn(String enterCd, long deptId, LocalDate d) {
        // 같은 법인 부서만(#122). 다른 법인 부서는 없는 부서와 같게 거부한다.
        OrgDept dept = depts.findByEnterCdAndDeptId(enterCd, deptId)
                .orElseThrow(() -> EmployeeException.badRequest("부서가 없어요: " + deptId));
        if (dept.getValidFrom().isAfter(d)) {
            throw EmployeeException.badRequest("부서 " + dept.getDeptCode() + "는 입사일(" + d + ")에 존속하지 않아요");
        }
        if (dept.getValidTo() != null) {
            throw EmployeeException.badRequest("부서 " + dept.getDeptCode() + "는 폐지되었거나 폐지가 예정되어 있어요(폐지일 "
                    + dept.getValidTo() + "). 다른 부서를 선택해 주세요");
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
