package com.glassehr.employee;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportCodes;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportRow;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeDtos.EmployeeView;
import com.glassehr.org.OrgWriteLock;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 사원 일괄 등록(#20)을 데이터 가져오기 공통 부품(#206)의 대상으로. 행마다 입사 등록({@link EmployeeService#create})과
 * 같은 검사를 하고, 확정하면 입사 등록으로 저장한다. 공통코드 칸(고용형태·직군·근무지·직급·직책)은 코드 또는 이름으로 받는다.
 * 미리보기에는 성명·사업장·입사일만 보여 준다(주민등록번호·생년월일·주소 값은 응답·오류에 넣지 않는다).
 */
@Component
public class EmployeeImportTarget implements ImportTarget<EmployeeCreateRequest> {

    public static final String KEY = "EMPLOYEE";

    static final ImportColumn SITE_CODE = col("사업장코드", true, "사업장 코드", "S01", true);
    static final ImportColumn NAME = col("성명", true, "", "예시사원", true);
    static final ImportColumn GENDER = col("성별(M/F)", true, "M 또는 F", "F", false);
    static final ImportColumn BIRTH_DATE = col("생년월일", true, "YYYY-MM-DD", "1990-01-01", false);
    static final ImportColumn ADDRESS = col("주소", true, "쉼표가 있으면 칸 전체를 따옴표로 감싸 주세요", "가상시 예시구 샘플로 1", false);
    static final ImportColumn CAREER_HISTORY = col("이력", false, "", "", false);
    static final ImportColumn JOB_DESCRIPTION = col("종사업무", true, "", "개발", false);
    static final ImportColumn JOB_FAMILY_CODE = col("직군코드", false, "공통코드 직군의 코드 또는 이름", "", false);
    static final ImportColumn HIRE_DATE = col("입사일", true, "YYYY-MM-DD", "2026-03-02", true);
    static final ImportColumn RENEWAL_DATE = col("고용갱신일", false, "YYYY-MM-DD", "", false);
    static final ImportColumn CONTRACT_START_DATE = col("계약시작일", false, "YYYY-MM-DD. 기간제는 필수", "", false);
    static final ImportColumn CONTRACT_END_DATE = col("계약종료일", false, "YYYY-MM-DD. 기간제는 필수", "", false);
    static final ImportColumn EMPLOYMENT_TYPE_CODE = col("고용형태코드", true, "공통코드 고용형태의 코드 또는 이름", "REGULAR", false);
    static final ImportColumn WEEKLY_CONTRACT_MINUTES = col("1주소정근로시간(분)", false, "분 단위 정수", "2400", false);
    static final ImportColumn WORK_LOCATION_CODE = col("근무지코드", false, "공통코드 근무지의 코드 또는 이름", "", false);
    static final ImportColumn EMPLOYMENT_NOTE = col("고용메모", false, "", "", false);
    static final ImportColumn OTHER_NOTE = col("기타사항", false, "", "", false);
    static final ImportColumn DEPT_ID = col("부서ID", false, "첫 소속 부서 ID(숫자)", "", false);
    static final ImportColumn JOB_GRADE_CODE = col("직급코드", false, "공통코드 직급의 코드 또는 이름", "", false);
    static final ImportColumn JOB_TITLE_CODE = col("직책코드", false, "공통코드 직책의 코드 또는 이름", "", false);
    static final ImportColumn RRN = col("주민등록번호", false, "숫자 6자리-숫자 7자리. 암호화해 저장하고 화면에 보여 주지 않아요", "", false);

    static final List<ImportColumn> COLUMNS = List.of(SITE_CODE, NAME, GENDER, BIRTH_DATE, ADDRESS, CAREER_HISTORY,
            JOB_DESCRIPTION, JOB_FAMILY_CODE, HIRE_DATE, RENEWAL_DATE, CONTRACT_START_DATE, CONTRACT_END_DATE,
            EMPLOYMENT_TYPE_CODE, WEEKLY_CONTRACT_MINUTES, WORK_LOCATION_CODE, EMPLOYMENT_NOTE, OTHER_NOTE, DEPT_ID,
            JOB_GRADE_CODE, JOB_TITLE_CODE, RRN);

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        String d = required ? (description.isEmpty() ? "필수" : "필수. " + description) : description;
        return new ImportColumn(label, required, d, example, shown);
    }

    private final EmployeeService employees;
    private final RrnService rrns;
    private final BizSiteRepository sites;
    private final CommonCodeRepository codes;
    private final Validator validator;
    private final OrgWriteLock orgLock;
    private final JdbcTemplate jdbc;

    public EmployeeImportTarget(EmployeeService employees, RrnService rrns, BizSiteRepository sites,
            CommonCodeRepository codes, Validator validator, OrgWriteLock orgLock, JdbcTemplate jdbc) {
        this.employees = employees;
        this.rrns = rrns;
        this.sites = sites;
        this.codes = codes;
        this.validator = validator;
        this.orgLock = orgLock;
        this.jdbc = jdbc;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "employee-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    /**
     * 검사(checkCreate)가 부서를 이 트랜잭션의 영속성 컨텍스트에 먼저 올리므로, 그 전에 조직 쓰기 잠금을 잡는다.
     * 잠금 없이 먼저 읽으면 그 사이 부서 폐지(OrgDeptService.close)가 커밋돼도 create() 가 캐시된 폐지 전 부서를 보고 통과한다.
     */
    @Override
    public void beforeConfirm() {
        orgLock.acquire();
    }

    @Override
    public Checker<EmployeeCreateRequest> checker(String enterCd) {
        ImportCodes codeOf = new ImportCodes(codes, enterCd);
        Map<Rrn, Integer> rrnRows = new HashMap<>();
        return row -> {
            EmployeeCreateRequest req = new EmployeeCreateRequest(row.text(SITE_CODE), row.text(NAME),
                    row.text(GENDER), row.date(BIRTH_DATE), row.text(ADDRESS), row.text(CAREER_HISTORY),
                    row.text(JOB_DESCRIPTION),
                    codeOf.resolve(row, JOB_FAMILY_CODE, CodeGroups.JOB_FAMILY, "직군"),
                    row.date(HIRE_DATE), row.date(RENEWAL_DATE), row.date(CONTRACT_START_DATE),
                    row.date(CONTRACT_END_DATE),
                    codeOf.resolve(row, EMPLOYMENT_TYPE_CODE, CodeGroups.EMPLOYMENT_TYPE, "고용형태"),
                    row.integer(WEEKLY_CONTRACT_MINUTES),
                    codeOf.resolve(row, WORK_LOCATION_CODE, CodeGroups.WORK_LOCATION, "근무지"),
                    row.text(EMPLOYMENT_NOTE), row.text(OTHER_NOTE), row.longValue(DEPT_ID),
                    codeOf.resolve(row, JOB_GRADE_CODE, CodeGroups.JOB_GRADE, "직급"),
                    codeOf.resolve(row, JOB_TITLE_CODE, CodeGroups.JOB_TITLE, "직책"), rrn(row));
            boolean parsedOk = row.errors().isEmpty();
            List<String> beanErrors = validator.validate(req).stream()
                    .map(ConstraintViolation::getMessage)
                    .sorted()
                    .toList();
            beanErrors.forEach(row::error);
            if (parsedOk && beanErrors.isEmpty()) {
                checkNewEmployee(enterCd, req, row);
            }
            if (req.rrn() != null) {
                Integer first = rrnRows.putIfAbsent(req.rrn(), row.rowNo());
                if (first != null) {
                    row.error("주민등록번호가 " + first + "행과 같아요");
                } else if (rrns.isRegistered(enterCd, req.rrn())) {
                    row.error("이미 다른 사원에게 등록된 주민등록번호예요");
                }
            }
            return req;
        };
    }

    private static Rrn rrn(ImportRow row) {
        String s = row.text(RRN);
        if (s == null) {
            return null;
        }
        try {
            return Rrn.parse(s);
        } catch (IllegalArgumentException e) {
            row.error(e.getMessage()); // Rrn.parse 메시지에는 값이 없다
            return null;
        }
    }

    /**
     * 형식 검사를 통과한 입사 등록 한 행의 사업장·명부 검사(저장 없음). 일괄 발령 가져오기의 신규 입사자 행(#447)도 같은 검사를 쓴다.
     */
    public void checkNewEmployee(String enterCd, EmployeeCreateRequest req, ImportRow row) {
        checkSite(enterCd, req.siteCode(), row);
        try {
            employees.checkCreate(enterCd, req);
        } catch (EmployeeException e) {
            row.error(e.getMessage());
        }
    }

    private void checkSite(String enterCd, String siteCode, ImportRow row) {
        BizSite site = sites.findByEnterCdAndSiteCode(enterCd, siteCode).orElse(null);
        if (site == null) {
            row.error("사업장이 없어요: " + siteCode);
        } else if (!site.isActive()) {
            row.error("사용하지 않는 사업장이에요: " + siteCode);
        }
    }

    @Override
    public Applied apply(String enterCd, EmployeeCreateRequest item, RequestActor actor) {
        try {
            EmployeeView v = employees.create(enterCd, item, actor);
            return new Applied(v.empId(), v.empNo(), v.empId());
        } catch (EmployeeException e) {
            throw new DataImportException(e.status(), e.getMessage());
        }
    }

    /**
     * 가져온 사원을 지운다. 입사 등록이 만든 행(employee, emp_rrn, 아직 쓰지 않은 자동 계정 #445)만 지우고, 가져온 뒤 생긴 계정·발령·근태·결재·계약 등이
     * 그 사원을 가리키면 FK 가 막으므로 409 로 거부한다(그 데이터를 함께 지우지 않는다).
     * 주민등록번호 열람 기록(rrn_access_log)은 지우지 않는다(개인정보 처리 기록은 남긴다).
     * 사번 순번(emp_no_seq)은 되돌리지 않는다 — 지운 사번을 다른 사원에게 다시 주지 않기 위해서다.
     */
    @Override
    public void undo(String enterCd, long empId, String empNo, RequestActor actor) {
        try {
            List<Integer> retained = jdbc.queryForList("SELECT CASE WHEN retire_date IS NOT NULL"
                    + " AND record_retention_until >= TRUNC(SYSDATE) THEN 1 ELSE 0 END"
                    + " FROM employee WHERE enter_cd = ? AND emp_id = ? FOR UPDATE",
                    Integer.class, enterCd, empId);
            if (retained.isEmpty()) {
                throw new DataImportException(HttpStatus.CONFLICT, "사원이 이미 없어요");
            }
            if (retained.get(0) == 1) {
                throw new DataImportException(HttpStatus.CONFLICT,
                        "보존기한이 남은 퇴직 사원이 포함되어 되돌릴 수 없어요");
            }
            // #445: 가져오기(입사 등록)가 자동으로 만든 계정은 아직 쓰지 않았으면 함께 지운다. 쓴 계정은 FK 가 막는다.
            employees.discardAutoAccountForImportUndo(enterCd, empId);
            jdbc.update("DELETE FROM emp_rrn WHERE enter_cd = ? AND emp_id = ?", enterCd, empId);
            int n = jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", enterCd, empId);
            if (n == 0) {
                throw new DataImportException(HttpStatus.CONFLICT, "사원이 이미 없어요");
            }
        } catch (DataIntegrityViolationException e) {
            throw new DataImportException(HttpStatus.CONFLICT,
                    "가져온 뒤 이 사원의 계정·발령·근태·결재 등 다른 데이터가 생겨 되돌릴 수 없어요");
        }
    }
}
