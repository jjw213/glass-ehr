package com.glassehr.hrrecord;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportCodes;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportRow;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.hrrecord.HrRecordDtos.EducationRequest;
import com.glassehr.hrrecord.HrRecordDtos.EducationView;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 학력 정보 가져오기(#292). 이미 등록된 사원(사번)의 학력을 넣는다. 입학·졸업은 YYYY-MM(또는 YYYY-MM-DD). */
@Component
public class EducationImportTarget implements ImportTarget<EducationImportTarget.Item> {

    public static final String KEY = "EDUCATION";

    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "S0120260001", true);
    static final ImportColumn SCHOOL_TYPE = col("학교종류", true, "공통코드 학교 종류의 코드 또는 이름", "UNIVERSITY", true);
    static final ImportColumn SCHOOL_NAME = col("학교명", true, "", "", true);
    static final ImportColumn MAJOR = col("전공", false, "", "", false);
    static final ImportColumn ENTER_YM = col("입학연월", false, "YYYY-MM. YYYY-MM-DD도 받음(일은 버림)", "2015-03", true);
    static final ImportColumn GRAD_YM = col("졸업연월", false, "YYYY-MM. YYYY-MM-DD도 받음(일은 버림)", "2019-02", false);
    static final ImportColumn GRADUATE_TYPE = col("졸업구분", false, "공통코드 졸업 구분의 코드 또는 이름. 비우면 빈칸", "GRADUATED",
            false);
    static final ImportColumn NOTE = col("메모", false, "", "", false);

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, SCHOOL_TYPE, SCHOOL_NAME, MAJOR, ENTER_YM, GRAD_YM,
            GRADUATE_TYPE, NOTE);

    /** YYYY-MM 또는 YYYY-MM-DD. */
    private static final Pattern YM = Pattern.compile("^(\\d{4})[-./](\\d{1,2})(?:[-./](\\d{1,2}))?$");

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        String d = required ? (description.isEmpty() ? "필수" : "필수. " + description) : description;
        return new ImportColumn(label, required, d, example, shown);
    }

    /** 검사를 통과한 한 행. */
    public record Item(long empId, String empNo, EducationRequest request) {
    }

    private final HrRecordService service;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final Validator validator;
    private final JdbcTemplate jdbc;

    @Autowired
    public EducationImportTarget(HrRecordService service, EmployeeRepository employees, CommonCodeRepository codes,
            Validator validator, JdbcTemplate jdbc) {
        this.service = service;
        this.employees = employees;
        this.codes = codes;
        this.validator = validator;
        this.jdbc = jdbc;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "education-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        ImportCodes codeOf = new ImportCodes(codes, enterCd);
        Map<String, Optional<Employee>> byNo = new HashMap<>();
        return row -> {
            String empNo = row.text(EMP_NO);
            EducationRequest req = new EducationRequest(codeOf.resolve(row, SCHOOL_TYPE, CodeGroups.SCHOOL_TYPE,
                    "학교 종류"), row.text(SCHOOL_NAME), row.text(MAJOR), yearMonth(row, ENTER_YM),
                    yearMonth(row, GRAD_YM), codeOf.resolve(row, GRADUATE_TYPE, CodeGroups.GRADUATION_TYPE,
                            "졸업 구분"),
                    row.text(NOTE));
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            if (row.errors().isEmpty()) {
                validator.validate(req).stream().map(ConstraintViolation::getMessage).sorted().forEach(row::error);
            }
            Employee e = empNo == null ? null
                    : byNo.computeIfAbsent(empNo, no -> employees.findByEnterCdAndEmpNo(enterCd, no)).orElse(null);
            if (empNo != null && e == null) {
                row.error("없는 사번이에요: " + empNo);
                return null;
            }
            if (e == null || !row.errors().isEmpty()) {
                return null;
            }
            try {
                service.checkEducation(enterCd, req);
            } catch (HrRecordException ex) {
                row.error(ex.getMessage());
            }
            return row.errors().isEmpty() ? new Item(e.getEmpId(), e.getEmpNo(), req) : null;
        };
    }

    /** 연월열. YYYY-MM 또는 YYYY-MM-DD → 그 달 1일. 형식이 다르면 오류. */
    private static LocalDate yearMonth(ImportRow row, ImportColumn column) {
        String s = row.text(column);
        if (s == null) {
            return null;
        }
        Matcher m = YM.matcher(s);
        if (!m.matches()) {
            row.error(column.label() + "은(는) YYYY-MM 형식으로 써 주세요");
            return null;
        }
        int month = Integer.parseInt(m.group(2));
        if (month < 1 || month > 12) {
            row.error(column.label() + "의 달이 올바르지 않아요: " + s);
            return null;
        }
        return LocalDate.of(Integer.parseInt(m.group(1)), month, 1);
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        try {
            EducationView v = service.createEducation(enterCd, item.empId(), item.request(), actor.actorId());
            return new Applied(v.educationId(), item.empNo() + " " + v.schoolName(), item.empId());
        } catch (HrRecordException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        }
    }

    @Override
    public void undo(String enterCd, long educationId, String label, RequestActor actor) {
        List<Long> emp = jdbc.queryForList("SELECT emp_id FROM hr_education WHERE enter_cd = ? AND education_id = ? FOR UPDATE",
                Long.class, enterCd, educationId);
        if (emp.isEmpty()) {
            throw new DataImportException(HttpStatus.CONFLICT, "학력 기록이 이미 없어요");
        }
        try {
            jdbc.update("DELETE FROM hr_education WHERE enter_cd = ? AND education_id = ?", enterCd, educationId);
        } catch (DataIntegrityViolationException e) {
            throw new DataImportException(HttpStatus.CONFLICT, "가져온 뒤 이 학력 기록을 쓰는 데이터가 생겨 되돌릴 수 없어요");
        }
        service.logImportUndo(enterCd, emp.get(0), HrRecordChangeLog.Kind.EDUCATION, educationId,
                actor.actorId(), label);
    }
}