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
import com.glassehr.hrrecord.HrRecordDtos.FamilyRequest;
import com.glassehr.hrrecord.HrRecordDtos.FamilyView;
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

/** 가족 정보 가져오기(#292). 이미 등록된 사원(사번)의 가족을 넣는다. 행마다 가족 등록과 같은 검사. */
@Component
public class FamilyImportTarget implements ImportTarget<FamilyImportTarget.Item> {

    public static final String KEY = "FAMILY";

    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "S0120260001", true);
    static final ImportColumn RELATION = col("관계", true, "공통코드 가족 관계의 코드 또는 이름", "SPOUSE", true);
    static final ImportColumn NAME = col("이름", true, "", "", true);
    static final ImportColumn BIRTH_DATE = col("생년월일", false, "YYYY-MM-DD", "1990-01-02", false);
    static final ImportColumn LIVE = col("동거", false, "Y 또는 N. 비우면 N", "Y", false);
    static final ImportColumn SUPPORT = col("부양", false, "Y 또는 N. 비우면 N", "Y", false);
    static final ImportColumn NOTE = col("메모", false, "", "", false);

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, RELATION, NAME, BIRTH_DATE, LIVE, SUPPORT, NOTE);

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        String d = required ? (description.isEmpty() ? "필수" : "필수. " + description) : description;
        return new ImportColumn(label, required, d, example, shown);
    }

    /** 검사를 통과한 한 행. */
    public record Item(long empId, String empNo, FamilyRequest request) {
    }

    private final HrRecordService service;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final Validator validator;
    private final JdbcTemplate jdbc;

    @Autowired
    public FamilyImportTarget(HrRecordService service, EmployeeRepository employees, CommonCodeRepository codes,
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
        return "family-import-template.csv";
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
            FamilyRequest req = new FamilyRequest(codeOf.resolve(row, RELATION, CodeGroups.FAMILY_RELATION, "가족 관계"),
                    row.text(NAME), row.date(BIRTH_DATE), flag(row, LIVE), flag(row, SUPPORT), row.text(NOTE));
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
                service.checkFamily(enterCd, req);
            } catch (HrRecordException ex) {
                row.error(ex.getMessage());
            }
            return row.errors().isEmpty() ? new Item(e.getEmpId(), e.getEmpNo(), req) : null;
        };
    }

    /** Y/N. 비우면 false. 다른 값은 오류. */
    static boolean flag(ImportRow row, ImportColumn column) {
        String s = row.text(column);
        if (s == null) {
            return false;
        }
        if ("Y".equalsIgnoreCase(s)) {
            return true;
        }
        if ("N".equalsIgnoreCase(s)) {
            return false;
        }
        row.error(column.label() + "은(는) Y 또는 N으로 써 주세요");
        return false;
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        try {
            FamilyView v = service.createFamily(enterCd, item.empId(), item.request(), actor.actorId());
            return new Applied(v.familyId(), item.empNo() + " " + v.name(), item.empId());
        } catch (HrRecordException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        }
    }

    @Override
    public void undo(String enterCd, long familyId, String label, RequestActor actor) {
        List<Long> emp = jdbc.queryForList("SELECT emp_id FROM hr_family WHERE enter_cd = ? AND family_id = ? FOR UPDATE",
                Long.class, enterCd, familyId);
        if (emp.isEmpty()) {
            throw new DataImportException(HttpStatus.CONFLICT, "가족 기록이 이미 없어요");
        }
        try {
            jdbc.update("DELETE FROM hr_family WHERE enter_cd = ? AND family_id = ?", enterCd, familyId);
        } catch (DataIntegrityViolationException e) {
            throw new DataImportException(HttpStatus.CONFLICT, "가져온 뒤 이 가족 기록을 쓰는 데이터가 생겨 되돌릴 수 없어요");
        }
        service.logImportUndo(enterCd, emp.get(0), HrRecordChangeLog.Kind.FAMILY, familyId,
                actor.actorId(), label);
    }
}