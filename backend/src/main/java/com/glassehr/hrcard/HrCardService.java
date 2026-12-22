package com.glassehr.hrcard;

import com.glassehr.auth.AuthUser;
import com.glassehr.code.CodeGroups;
import com.glassehr.contract.EmploymentContract;
import com.glassehr.contract.EmploymentContractRepository;
import com.glassehr.document.DocKind;
import com.glassehr.document.DocumentService;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeException;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RrnAccessLog;
import com.glassehr.employee.RrnService;
import com.glassehr.hrrecord.HrEducation;
import com.glassehr.hrrecord.HrEducationRepository;
import com.glassehr.hrrecord.HrFamily;
import com.glassehr.hrrecord.HrFamilyRepository;
import com.glassehr.hrrecord.HrLicense;
import com.glassehr.hrrecord.HrLicenseRepository;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 인사기록카드 PDF 출력(#295). 문서 양식 엔진(DocKind.HR_CARD, 고객사가 문서 양식 화면에서 고칠 수 있음)으로 사원마다
 * 한 장을 만들고, 개인(SINGLE)·여러 명 한 PDF(MERGED)·사원별 PDF 묶음(ZIP)으로 돌려준다.
 *
 * <ul>
 *   <li>주민등록번호는 기본 마스킹 값. 원문은 요청자가 고르고 RrnService.reveal 을 통과할 때만(인사·급여 담당자,
 *       개인정보 보호법 제24조의2 제2항·제29조 접근 통제) 넣고, 사원마다 rrn_access_log(HR_CARD_PRINT)를 남긴다.</li>
 *   <li>출력할 때마다 대상 사원마다 hr_card_print_log 한 행(누가·누구를·언제). PDF 는 보관하지 않는다.</li>
 *   <li>법인은 세션의 현재 법인만 쓴다. 다른 법인 사원·부서는 없는 것과 같은 404.</li>
 * </ul>
 */
@Service
public class HrCardService {

    /** 한 번에 출력할 수 있는 최대 인원(PDF 생성 시간·메모리 보호). */
    public static final int MAX_BATCH = 300;

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyy.MM");
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm");
    static final String RRN_NONE = "미등록";

    /** 출력 형식(V106 ck_hr_card_print_kind). */
    public enum OutputKind {
        SINGLE,
        MERGED,
        ZIP
    }

    /** 여러 명 출력 대상: 사원 목록, 또는 부서(현재 소속)·퇴직자 포함 조건. 둘 다 없으면 법인 전체. */
    public record BatchTarget(List<Long> empIds, Long deptId, boolean includeRetired) {
    }

    /** 내려줄 파일. */
    public record Output(String fileName, String contentType, byte[] bytes, List<Long> empIds) {
    }

    private final EmployeeRepository employees;
    private final HrFamilyRepository families;
    private final HrEducationRepository educations;
    private final HrLicenseRepository licenses;
    private final EmploymentContractRepository contracts;
    private final RrnService rrns;
    private final HrCardStore store;
    private final DocumentService documents;
    private final Clock clock;

    @Autowired
    public HrCardService(EmployeeRepository employees, HrFamilyRepository families, HrEducationRepository educations,
            HrLicenseRepository licenses, EmploymentContractRepository contracts, RrnService rrns, HrCardStore store,
            DocumentService documents) {
        this(employees, families, educations, licenses, contracts, rrns, store, documents, Clock.system(SEOUL));
    }

    HrCardService(EmployeeRepository employees, HrFamilyRepository families, HrEducationRepository educations,
            HrLicenseRepository licenses, EmploymentContractRepository contracts, RrnService rrns, HrCardStore store,
            DocumentService documents, Clock clock) {
        this.employees = employees;
        this.families = families;
        this.educations = educations;
        this.licenses = licenses;
        this.contracts = contracts;
        this.rrns = rrns;
        this.store = store;
        this.documents = documents;
        this.clock = clock.withZone(SEOUL);
    }

    /** 한 사람. */
    @Transactional
    public Output printOne(AuthUser user, long empId, boolean rrnFull) {
        Employee e = employees.findByEnterCdAndEmpId(user.enterCd(), empId)
                .orElseThrow(() -> HrCardException.notFound("사원이 없어요: " + empId));
        return print(user, List.of(e), OutputKind.SINGLE, rrnFull);
    }

    /** 여러 명(MERGED·ZIP). */
    @Transactional
    public Output printBatch(AuthUser user, BatchTarget target, OutputKind kind, boolean rrnFull) {
        if (kind == OutputKind.SINGLE) {
            throw HrCardException.badRequest("여러 명 출력은 한 PDF(MERGED) 또는 ZIP 으로 골라 주세요");
        }
        List<Employee> list = targets(user.enterCd(), target);
        if (list.isEmpty()) {
            throw HrCardException.badRequest("조건에 맞는 사원이 없어요");
        }
        if (list.size() > MAX_BATCH) {
            throw HrCardException.badRequest("한 번에 " + MAX_BATCH + "명까지 출력할 수 있어요. 조건을 좁혀 주세요");
        }
        return print(user, list, kind, rrnFull);
    }

    @Transactional(readOnly = true)
    public List<HrCardStore.PrintLog> logs(String enterCd, Long empId, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw HrCardException.badRequest("조회 기간을 확인해 주세요");
        }
        return store.logs(enterCd, empId, from.atStartOfDay(), to.plusDays(1).atStartOfDay(), 500);
    }

    private List<Employee> targets(String enterCd, BatchTarget t) {
        if (t.empIds() != null && !t.empIds().isEmpty()) {
            Set<Long> ids = new LinkedHashSet<>(t.empIds());
            if (ids.size() > MAX_BATCH) {
                throw HrCardException.badRequest("한 번에 " + MAX_BATCH + "명까지 출력할 수 있어요. 조건을 좁혀 주세요");
            }
            List<Employee> found = new ArrayList<>(employees.findByEnterCdAndEmpIdIn(enterCd, ids));
            if (found.size() != ids.size()) {
                // 다른 법인 사원이 섞여 있어도 누구인지 알리지 않는다
                throw HrCardException.notFound("없는 사원이 있어요");
            }
            found.sort((a, b) -> a.getEmpNo().compareTo(b.getEmpNo()));
            return found;
        }
        List<Employee> list = t.deptId() != null
                ? employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(enterCd, t.deptId())
                : t.includeRetired() ? employees.findByEnterCdOrderByEmpNoAsc(enterCd)
                        : employees.findByEnterCdAndRetireDateIsNullOrderByEmpNoAsc(enterCd);
        if (t.deptId() != null && !t.includeRetired()) {
            list = list.stream().filter(e -> e.getRetireDate() == null).toList();
        }
        return list;
    }

    private Output print(AuthUser user, List<Employee> list, OutputKind kind, boolean rrnFull) {
        String enterCd = user.enterCd();
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDate today = now.toLocalDate();
        Names names = new Names(store, enterCd);
        String enterName = store.enterName(enterCd);
        List<Map<String, Object>> docs = new ArrayList<>();
        for (Employee e : list) {
            docs.add(data(user, e, names, enterName, today, rrnFull));
        }
        List<Long> ids = list.stream().map(Employee::getEmpId).toList();
        String stamp = STAMP.format(now);
        Output out;
        if (kind == OutputKind.ZIP) {
            out = new Output("hr-cards-" + stamp + ".zip", "application/zip", zip(enterCd, list, docs, user), ids);
        } else {
            String name = kind == OutputKind.SINGLE ? "hr-card-" + list.get(0).getEmpNo() + "-" + stamp + ".pdf"
                    : "hr-cards-" + stamp + ".pdf";
            out = new Output(name, "application/pdf",
                    documents.renderUnstored(enterCd, DocKind.HR_CARD, docs, DocKind.HR_CARD.label(), user.loginId()),
                    ids);
        }
        store.insertLogs(enterCd, UUID.randomUUID().toString(), ids, kind.name(), rrnFull, actorId(user), now,
                user.clientIp());
        return out;
    }

    private byte[] zip(String enterCd, List<Employee> list, List<Map<String, Object>> docs, AuthUser user) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(buf)) {
            for (int i = 0; i < list.size(); i++) {
                zip.putNextEntry(new ZipEntry("hr-card-" + list.get(i).getEmpNo() + ".pdf"));
                zip.write(documents.renderUnstored(enterCd, DocKind.HR_CARD, List.of(docs.get(i)),
                        DocKind.HR_CARD.label(), user.loginId()));
                zip.closeEntry();
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return buf.toByteArray();
    }

    /** 지원 전환 중이면 실제로 출력한 관리자를 남긴다. */
    private static String actorId(AuthUser user) {
        return user.support() == null ? user.loginId() : user.support().actorLoginId();
    }

    private Map<String, Object> data(AuthUser user, Employee e, Names names, String enterName, LocalDate today,
            boolean rrnFull) {
        String enterCd = user.enterCd();
        long empId = e.getEmpId();
        Map<String, Object> d = new HashMap<>();
        d.put("enter.name", enterName);
        d.put("document.issueDate", today);
        d.put("document.printedBy", user.loginId());
        d.put("employee.name", e.getName());
        d.put("employee.empNo", e.getEmpNo());
        d.put("employee.gender", "M".equals(e.getGender()) ? "남" : "F".equals(e.getGender()) ? "여" : e.getGender());
        d.put("employee.birthDate", e.getBirthDate());
        d.put("employee.rrn", rrn(user, empId, rrnFull));
        d.put("employee.address", e.getAddress());
        d.put("employee.workEmail", e.getWorkEmail());
        d.put("employee.deptName", store.deptName(enterCd, e.getCurrentDeptId(), today));
        d.put("employee.jobGrade", names.of(CodeGroups.JOB_GRADE, e.getJobGradeCode()));
        d.put("employee.jobTitle", names.of(CodeGroups.JOB_TITLE, e.getJobTitleCode()));
        d.put("employee.employmentType", names.of(CodeGroups.EMPLOYMENT_TYPE, e.getEmploymentTypeCode()));
        d.put("employee.hireDate", e.getHireDate());
        d.put("employee.retireDate", e.getRetireDate());

        EmploymentContract c = contract(enterCd, empId, today);
        if (c != null) {
            EmploymentContract.Terms t = c.terms();
            d.put("contract.type", names.of(CodeGroups.EMPLOYMENT_TYPE, t.contractTypeCode()));
            d.put("contract.period", t.startDate() + " ~ " + (t.endDate() == null ? "기간의 정함 없음" : t.endDate()));
            d.put("contract.contractDate", t.contractDate());
            d.put("contract.weeklyHours", hours(t.weeklyContractMinutes()));
            d.put("contract.workPlace", t.workPlace());
            d.put("contract.jobDuty", t.jobDuty());
            d.put("contract.deliveredDate", c.getWrittenDeliveredDate());
        }

        d.put("hr.appointments", store.appointments(enterCd, empId).stream().<Map<String, Object>>map(a -> row(
                "date", a.effectiveDate(), "type", a.typeName(), "dept", a.deptName(), "grade", a.gradeName(),
                "title", a.titleName(), "reason", a.reason())).toList());
        List<Map<String, Object>> fam = new ArrayList<>();
        for (HrFamily f : families.findByEnterCdAndEmpIdOrderByFamilyIdAsc(enterCd, empId)) {
            fam.add(row("relation", names.of(CodeGroups.FAMILY_RELATION, f.getRelationCode()), "name", f.getName(),
                    "birthDate", f.getBirthDate(), "live", f.isLive() ? "동거" : "", "support", f.isSupport() ? "부양" : ""));
        }
        d.put("hr.families", fam);
        List<Map<String, Object>> edu = new ArrayList<>();
        for (HrEducation x : educations.findByEnterCdAndEmpIdOrderByEnterYmAscEducationIdAsc(enterCd, empId)) {
            edu.add(row("schoolType", names.of(CodeGroups.SCHOOL_TYPE, x.getSchoolTypeCode()),
                    "schoolName", x.getSchoolName(), "major", x.getMajor(),
                    "period", ym(x.getEnterYm()) + " ~ " + ym(x.getGradYm()),
                    "graduate", names.of(CodeGroups.GRADUATION_TYPE, x.getGraduateTypeCode())));
        }
        d.put("hr.educations", edu);
        List<Map<String, Object>> lic = new ArrayList<>();
        for (HrLicense l : licenses.findByEnterCdAndEmpIdOrderByExpiryDateAscLicenseIdAsc(enterCd, empId)) {
            lic.add(row("type", names.of(CodeGroups.LICENSE_TYPE, l.getLicenseTypeCode()), "name", l.getLicenseName(),
                    "issuer", l.getIssuer(), "acquiredDate", l.getAcquiredDate(), "expiryDate", l.getExpiryDate(),
                    "licenseNo", l.getLicenseNo()));
        }
        d.put("hr.licenses", lic);
        return d;
    }

    /** 기본 마스킹 값. 원문은 RrnService 가 권한 검사·조회 로그를 맡는다(권한 없으면 403). */
    private String rrn(AuthUser user, long empId, boolean full) {
        if (!full) {
            return rrns.masked(user.enterCd(), empId).orElse(RRN_NONE);
        }
        try {
            return rrns.reveal(user.enterCd(), empId, user.toActor(), RrnAccessLog.Purpose.HR_CARD_PRINT).plain();
        } catch (EmployeeException ex) {
            if (ex.status() == HttpStatus.NOT_FOUND) {
                return RRN_NONE;
            }
            throw ex;
        }
    }

    /** 오늘 적용 중인 계약, 없으면 가장 최근에 시작한 계약. */
    private EmploymentContract contract(String enterCd, long empId, LocalDate today) {
        List<EmploymentContract> list = contracts.findByEnterCdAndEmpIdOrderByStartDateAsc(enterCd, empId);
        EmploymentContract last = null;
        for (EmploymentContract c : list) {
            if (!c.getStartDate().isAfter(today) && (c.getEndDate() == null || !c.getEndDate().isBefore(today))) {
                return c;
            }
            last = c;
        }
        return last;
    }

    private static String hours(Integer minutes) {
        if (minutes == null) {
            return null;
        }
        int h = minutes / 60;
        int m = minutes % 60;
        return m == 0 ? h + "시간" : h + "시간 " + m + "분";
    }

    private static String ym(LocalDate d) {
        return d == null ? "" : YM.format(d);
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1] == null ? "" : kv[i + 1]);
        }
        return m;
    }

    /** 공통코드 이름(그룹마다 한 번 읽음). 이름이 없으면 코드 그대로. */
    private static final class Names {
        private final HrCardStore store;
        private final String enterCd;
        private final Map<String, Map<String, String>> cache = new HashMap<>();

        Names(HrCardStore store, String enterCd) {
            this.store = store;
            this.enterCd = enterCd;
        }

        String of(String group, String code) {
            if (code == null) {
                return null;
            }
            return cache.computeIfAbsent(group, g -> store.codeNames(enterCd, g)).getOrDefault(code, code);
        }
    }
}
