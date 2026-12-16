package com.glassehr.contract;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.contract.ContractDtos.ContractRequest;
import com.glassehr.contract.ContractDtos.ContractView;
import com.glassehr.contract.ContractDtos.DeliveryRequest;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportCodes;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportRow;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 근로계약 가져오기(#207). 이미 등록된 사원(사번)의 지난·현재 근로계약(기간·임금·1주 소정근로시간 등 명시사항)을 넣는다.
 *
 * <ul>
 *   <li>행마다 계약 등록({@link ContractService#create})과 같은 검사(고용형태 코드, 종료일 ≥ 시작일, 기간제 종료일 필수 —
 *       기간제법 제2조 제1호, 입사일·퇴직일 범위)를 {@link ContractService#checkImport}로 하고, 확정하면 계약 등록으로 저장한다.
 *       명시사항(근로기준법 제17조, 시행령 제8조) 누락은 계약 등록처럼 막지 않고 계약 화면에서 경고한다.</li>
 *   <li>이미 있는 계약과 기간이 겹치면 오류다(기존 계약의 종료일을 바꾸지 않는다). 같은 파일 안 한 사원의 행은 시작일 순서여야 하고,
 *       앞 행이 기간 없는 계약이면 계약 등록처럼 새 계약 시작 전날로 끝낸다(근로조건 변경으로 새 계약서를 쓴 경우).</li>
 *   <li>서면 교부일(근로기준법 제17조 제2항, 기간제법 제17조)은 선택. 있으면 체결일 이후·오늘 이전이어야 하고 계약과 함께 기록한다.</li>
 * </ul>
 * 금액은 원 단위 정수로만 받는다(쉼표 허용, 소수 불가).
 */
@Component
public class ContractImportTarget implements ImportTarget<ContractImportTarget.Item> {

    public static final String KEY = "CONTRACT";

    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "S0120260001", true);
    static final ImportColumn TYPE = col("계약유형", true, "공통코드 고용형태의 코드 또는 이름", "REGULAR", true);
    static final ImportColumn CONTRACT_DATE = col("계약체결일", true, "YYYY-MM-DD", "2020-02-20", false);
    static final ImportColumn START = col("계약시작일", true, "YYYY-MM-DD", "2020-03-02", true);
    static final ImportColumn END = col("계약종료일", false, "YYYY-MM-DD. 기간제는 필수", "", true);
    static final ImportColumn WAGE = col("임금액", false, "원 단위 정수", "3000000", false);
    static final ImportColumn WAGE_UNIT = col("임금지급단위", false, "시급·일급·주급·월급·연봉 또는 HOURLY·DAILY·WEEKLY·MONTHLY·ANNUAL",
            "월급", false);
    static final ImportColumn WEEKLY_MINUTES = col("1주소정근로시간(분)", false, "분 단위 정수", "2400", false);
    static final ImportColumn WAGE_COMPONENTS = col("임금구성항목", false, "", "", false);
    static final ImportColumn WAGE_CALC = col("임금계산방법", false, "", "", false);
    static final ImportColumn WAGE_PAYMENT = col("임금지급방법", false, "", "", false);
    static final ImportColumn WORK_HOURS = col("근로시간·휴게", false, "", "", false);
    static final ImportColumn WORK_DAYS = col("근로일", false, "", "", false);
    static final ImportColumn HOLIDAY = col("휴일", false, "", "", false);
    static final ImportColumn LEAVE = col("휴가", false, "", "", false);
    static final ImportColumn WORK_PLACE = col("취업장소", false, "", "", false);
    static final ImportColumn JOB_DUTY = col("업무", false, "", "", false);
    static final ImportColumn OTHER = col("그밖의근로조건", false, "", "", false);
    static final ImportColumn DELIVERED = col("서면교부일", false, "YYYY-MM-DD. 계약서를 준 날", "", false);

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, TYPE, CONTRACT_DATE, START, END, WAGE, WAGE_UNIT,
            WEEKLY_MINUTES, WAGE_COMPONENTS, WAGE_CALC, WAGE_PAYMENT, WORK_HOURS, WORK_DAYS, HOLIDAY, LEAVE, WORK_PLACE,
            JOB_DUTY, OTHER, DELIVERED);

    /** 임금 지급 단위 이름 → 코드(ContractRequest 의 형식). */
    private static final Map<String, String> WAGE_UNITS = Map.of("시급", "HOURLY", "일급", "DAILY", "주급", "WEEKLY",
            "월급", "MONTHLY", "연봉", "ANNUAL");

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        String d = required ? (description.isEmpty() ? "필수" : "필수. " + description) : description;
        return new ImportColumn(label, required, d, example, shown);
    }

    /** 검사를 통과한 한 행. deliveredDate 는 없으면 null. */
    public record Item(long empId, String empNo, ContractRequest request, LocalDate deliveredDate) {
    }

    private final ContractService contracts;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final Validator validator;
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final ThreadLocal<Set<Long>> createdInBatch = ThreadLocal.withInitial(HashSet::new);

    @Autowired
    public ContractImportTarget(ContractService contracts, EmployeeRepository employees, CommonCodeRepository codes,
            Validator validator, JdbcTemplate jdbc) {
        this(contracts, employees, codes, validator, jdbc, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    ContractImportTarget(ContractService contracts, EmployeeRepository employees, CommonCodeRepository codes,
            Validator validator, JdbcTemplate jdbc, Clock clock) {
        this.contracts = contracts;
        this.employees = employees;
        this.codes = codes;
        this.validator = validator;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "contract-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        ImportCodes codeOf = new ImportCodes(codes, enterCd);
        LocalDate today = LocalDate.now(clock);
        Map<String, Optional<Employee>> byNo = new HashMap<>();
        // 사번 → 이 파일에서 앞서 받은 그 사원의 계약 요청(오류 없는 행만)
        Map<String, ContractRequest> previous = new HashMap<>();
        return row -> {
            String empNo = row.text(EMP_NO);
            ContractRequest req = new ContractRequest(codeOf.resolve(row, TYPE, CodeGroups.EMPLOYMENT_TYPE, "고용형태"),
                    row.date(CONTRACT_DATE), row.date(START), row.date(END), wage(row), wageUnit(row),
                    row.text(WAGE_COMPONENTS), row.text(WAGE_CALC), row.text(WAGE_PAYMENT), row.integer(WEEKLY_MINUTES),
                    row.text(WORK_HOURS), row.text(WORK_DAYS), row.text(HOLIDAY), row.text(LEAVE),
                    row.text(WORK_PLACE), row.text(JOB_DUTY), row.text(OTHER));
            LocalDate delivered = row.date(DELIVERED);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            if (row.errors().isEmpty()) {
                validator.validate(req).stream().map(ConstraintViolation::getMessage).sorted().forEach(row::error);
            }
            if (delivered != null && req.contractDate() != null && delivered.isBefore(req.contractDate())) {
                row.error("서면 교부일은 계약 체결일 이후여야 해요");
            }
            if (delivered != null && delivered.isAfter(today)) {
                row.error("서면 교부일은 오늘 이후로 쓸 수 없어요");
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
                contracts.checkImport(enterCd, e.getEmpId(), req);
            } catch (ContractException ex) {
                row.error(ex.getMessage());
            }
            ContractRequest prev = previous.get(empNo);
            if (prev != null) {
                if (req.startDate().isBefore(prev.startDate())) {
                    row.error("같은 사원의 계약은 시작일 순서로 써 주세요");
                } else if (prev.endDate() != null ? !prev.endDate().isBefore(req.startDate())
                        : !prev.startDate().isBefore(req.startDate())) {
                    // 앞 행이 기간 없는 계약이고 먼저 시작했으면 계약 등록이 앞 계약을 끝낸다(겹침 아님)
                    row.error("같은 파일의 앞 계약(" + prev.startDate() + " ~ "
                            + (prev.endDate() == null ? "기간 없음" : prev.endDate()) + ")과 기간이 겹쳐요");
                }
            }
            if (row.errors().isEmpty()) {
                previous.put(empNo, req);
            }
            return new Item(e.getEmpId(), e.getEmpNo(), req, delivered);
        };
    }

    /** 원 단위 정수. 천 단위 쉼표는 떼고, 소수·글자는 오류. */
    private static Long wage(ImportRow row) {
        String s = row.text(WAGE);
        if (s == null) {
            return null;
        }
        try {
            return Long.valueOf(s.replace(",", ""));
        } catch (NumberFormatException e) {
            row.error(WAGE.label() + "은(는) 원 단위 정수로 써 주세요");
            return null;
        }
    }

    private static String wageUnit(ImportRow row) {
        String s = row.text(WAGE_UNIT);
        return s == null ? null : WAGE_UNITS.getOrDefault(s, s.toUpperCase(Locale.ROOT));
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        try {
            ContractView v = contracts.createImport(enterCd, item.empId(), item.request(), createdInBatch.get());
            createdInBatch.get().add(v.contractId());
            if (item.deliveredDate() != null) {
                contracts.recordDelivery(enterCd, v.contractId(), new DeliveryRequest(item.deliveredDate()));
            }
            return new Applied(v.contractId(), item.empNo() + " " + v.startDate(), item.empId());
        } catch (ContractException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        }
    }

    @Override
    public void beforeConfirm() {
        createdInBatch.get().clear();
    }

    /**
     * 가져온 계약을 지운다. 근로계약은 평소 지우지 않지만(근로기준법 제42조, {@link ContractService}), 가져오기 되돌리기는
     * 잘못 옮긴 기록을 묶음째 없애는 일이라 가져오기가 만든 행만 지운다(원본 계약서 보존은 고객사의 원래 기록 몫).
     * 가져온 뒤 그 사원에게 새 계약이 등록됐으면(새 계약이 이 계약을 끝냈을 수 있음) 409 로 거부한다.
     */
    @Override
    public void undo(String enterCd, long contractId, String label, RequestActor actor) {
        List<Long> emp = jdbc.queryForList("SELECT emp_id FROM employment_contract WHERE enter_cd = ?"
                + " AND contract_id = ?", Long.class, enterCd, contractId);
        if (emp.isEmpty()) {
            throw new DataImportException(HttpStatus.CONFLICT, "근로계약이 이미 없어요");
        }
        long empId = emp.get(0);
        jdbc.queryForList("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_id = ? FOR UPDATE", Long.class,
                enterCd, empId);
        Integer later = jdbc.queryForObject("SELECT COUNT(*) FROM employment_contract WHERE enter_cd = ?"
                + " AND emp_id = ? AND contract_id > ?", Integer.class, enterCd, empId, contractId);
        if (later != null && later > 0) {
            throw new DataImportException(HttpStatus.CONFLICT, "가져온 뒤 이 사원에게 다른 근로계약이 등록돼 되돌릴 수 없어요");
        }
        try {
            jdbc.update("DELETE FROM employment_contract WHERE enter_cd = ? AND contract_id = ?", enterCd, contractId);
        } catch (DataIntegrityViolationException e) {
            throw new DataImportException(HttpStatus.CONFLICT, "가져온 뒤 이 계약을 쓰는 데이터가 생겨 되돌릴 수 없어요");
        }
    }
}
