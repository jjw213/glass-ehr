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
import com.glassehr.hrrecord.HrRecordDtos.LicenseRequest;
import com.glassehr.hrrecord.HrRecordDtos.LicenseView;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 자격 정보 가져오기(#292). 이미 등록된 사원(사번)의 자격을 넣는다. 행마다 자격 등록과 같은 검사. */
@Component
public class LicenseImportTarget implements ImportTarget<LicenseImportTarget.Item> {

    public static final String KEY = "LICENSE";

    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "S0120260001", true);
    static final ImportColumn LICENSE_TYPE = col("자격종류", true, "공통코드 자격 종류의 코드 또는 이름", "NATIONAL_TECHNICAL", true);
    static final ImportColumn LICENSE_NAME = col("자격명", true, "", "", true);
    static final ImportColumn ISSUER = col("발급기관", false, "", "", false);
    static final ImportColumn ACQUIRED_DATE = col("취득일", false, "YYYY-MM-DD", "2020-05-01", false);
    static final ImportColumn EXPIRY_DATE = col("만료일", false, "YYYY-MM-DD. 비우면 유효기간 없음", "2027-05-01", true);
    static final ImportColumn LICENSE_NO = col("자격증번호", false, "", "", false);

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, LICENSE_TYPE, LICENSE_NAME, ISSUER, ACQUIRED_DATE,
            EXPIRY_DATE, LICENSE_NO);

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        String d = required ? (description.isEmpty() ? "필수" : "필수. " + description) : description;
        return new ImportColumn(label, required, d, example, shown);
    }

    /** 검사를 통과한 한 행. */
    public record Item(long empId, String empNo, LicenseRequest request) {
    }

    private final HrRecordService service;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final Validator validator;
    private final JdbcTemplate jdbc;

    @Autowired
    public LicenseImportTarget(HrRecordService service, EmployeeRepository employees, CommonCodeRepository codes,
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
        return "license-import-template.csv";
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
            LicenseRequest req = new LicenseRequest(
                    codeOf.resolve(row, LICENSE_TYPE, CodeGroups.LICENSE_TYPE, "자격 종류"),
                    row.text(LICENSE_NAME), row.text(ISSUER), row.date(ACQUIRED_DATE), row.date(EXPIRY_DATE),
                    row.text(LICENSE_NO));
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
                service.checkLicense(enterCd, req);
            } catch (HrRecordException ex) {
                row.error(ex.getMessage());
            }
            return row.errors().isEmpty() ? new Item(e.getEmpId(), e.getEmpNo(), req) : null;
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        try {
            LicenseView v = service.createLicense(enterCd, item.empId(), item.request(), actor.actorId());
            return new Applied(v.licenseId(), item.empNo() + " " + v.licenseName(), item.empId());
        } catch (HrRecordException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        }
    }

    @Override
    public void undo(String enterCd, long licenseId, String label, RequestActor actor) {
        List<Long> emp = jdbc.queryForList("SELECT emp_id FROM hr_license WHERE enter_cd = ? AND license_id = ? FOR UPDATE",
                Long.class, enterCd, licenseId);
        if (emp.isEmpty()) {
            throw new DataImportException(HttpStatus.CONFLICT, "자격 기록이 이미 없어요");
        }
        try {
            jdbc.update("DELETE FROM hr_license WHERE enter_cd = ? AND license_id = ?", enterCd, licenseId);
        } catch (DataIntegrityViolationException e) {
            throw new DataImportException(HttpStatus.CONFLICT, "가져온 뒤 이 자격 기록을 쓰는 데이터가 생겨 되돌릴 수 없어요");
        }
        service.logImportUndo(enterCd, emp.get(0), HrRecordChangeLog.Kind.LICENSE, licenseId,
                actor.actorId(), label);
    }
}