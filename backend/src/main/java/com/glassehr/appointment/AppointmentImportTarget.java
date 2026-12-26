package com.glassehr.appointment;

import com.glassehr.appointment.AppointmentDtos.AppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.appointment.HrAppointment.Snapshot;
import com.glassehr.code.AppointmentTypeRules;
import com.glassehr.code.AppointmentTypeRules.ApptCode;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CodeSysTypes.AppointmentType;
import com.glassehr.code.CodeSysTypes.AppointmentType.Field;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportCodes;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportRow;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.dataimport.ImportTarget.UndoItem;
import com.glassehr.appointment.AppointmentDtos.NewHireRequest;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeException;
import com.glassehr.employee.EmployeeImportTarget;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.org.OrgWriteLock;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 과거 발령 이력 가져오기(#207). 다른 시스템에서 옮겨 오는 고객이 이미 있는 사원(사번)의 지난 발령을 확정 발령으로 넣는다.
 *
 * <ul>
 *   <li>행마다 발령 등록({@link AppointmentService#create})과 확정({@link AppointmentService#confirm})을 파일 순서대로 한다.
 *       유형별 규칙(근로기준법 제23조 제1항·제27조 사유 규칙 포함)은 그 두 메서드가 그대로 검사한다.</li>
 *   <li>과거 발령만 받는다(발령일이 오늘 이후면 오류). 한 사원의 행은 발령일 순서여야 하고, 이미 확정된 발령보다 앞설 수 없다
 *       (확정 발령 이력의 이전 값이 어긋나지 않게, {@link AppointmentService#confirm}과 같은 규칙).</li>
 *   <li>발령 이력이 없는 사원은 입사 발령부터 써야 한다. 이력이 없으면 이전 값을 사원 현재 정보로 채우므로
 *       (AppointmentHistory) 입사 발령 없이 넣은 지난 전보·승진의 이전 값이 틀어진다.</li>
 *   <li>사원 현재 정보와 일치 검사: 한 사원의 마지막 행까지 반영한 소속·직급·직책·재직상태가 사원의 지금 값과 같아야 한다.
 *       다르면 그 사원의 마지막 행을 오류로 막는다(가져오기가 사원 현재 정보를 바꾸지 않게).</li>
 *   <li>신규 입사자(#447): 사번이 비어 있고 발령유형이 입사인 행은 신규 입사자 칸으로 사원을 만들고(#446 신규 입사 발령과 같은 경로)
 *       그 입사 발령을 확정한다. 다른 행과 같은 확정 트랜잭션이고, 묶음 되돌리기 때 함께 만든 사원도 지운다
 *       (다른 데이터가 붙었으면 거부). 같은 파일 안 성명+생년월일이 같은 신규 입사자는 경고한다.</li>
 * </ul>
 * 법인은 세션 현재 법인만 쓴다. 다른 법인 사번은 없는 사번과 같다.
 */
@Component
public class AppointmentImportTarget implements ImportTarget<AppointmentImportTarget.Item> {

    public static final String KEY = "APPOINTMENT";

    static final ImportColumn EMP_NO = new ImportColumn("사번", false,
            "이미 등록된 사원은 필수. 신규 입사자(발령유형 입사)는 비우고 아래 신규 입사자 칸을 써 주세요", "S0120260001", true);
    static final ImportColumn TYPE = col("발령유형", true, "공통코드 발령유형의 코드 또는 이름", "HIRE", true);
    static final ImportColumn DATE = col("발령일", true, "YYYY-MM-DD. 오늘 이전 날짜만", "2020-03-02", true);
    static final ImportColumn DEPT_ID = col("발령후부서ID", false, "입사·전보 발령은 필수(숫자)", "10", false);
    static final ImportColumn GRADE = col("발령후직급", false, "공통코드 직급의 코드 또는 이름. 입사·직급 발령은 필수", "STAFF",
            false);
    static final ImportColumn TITLE = col("발령후직책", false, "공통코드 직책의 코드 또는 이름. 직책 발령에서 비우면 해제", "",
            false);
    static final ImportColumn REASON = col("사유", false, "전보·휴직 등 사유가 필요한 발령은 필수", "", false);
    static final ImportColumn LEAVE_START = col("휴직시작일", false, "YYYY-MM-DD. 휴직 발령만", "", false);
    static final ImportColumn LEAVE_END = col("휴직종료예정일", false, "YYYY-MM-DD. 휴직 발령만", "", false);
    static final ImportColumn LEAVE_TYPE = col("휴직유형", false, "공통코드 휴직 유형의 코드 또는 이름. 휴직 발령은 필수", "", false);
    static final ImportColumn RETIRE_REASON = col("퇴직사유", false, "공통코드 퇴직사유의 코드 또는 이름. 퇴직 발령만", "",
            false);

    // 신규 입사자 칸(#447). 사번을 비운 입사 발령 행에만 쓴다. 근로자 명부 항목은 사원 일괄 등록과 같은 이름·규칙이고,
    // 입사일은 발령일, 소속·직급·직책은 발령후 칸을 쓴다. 주민등록번호는 받지 않는다(인사정보의 보호 흐름에서 입력, #446과 같음).
    static final ImportColumn SITE_CODE = newHire("사업장코드", "필수. 사업장 코드", false);
    static final ImportColumn NAME = newHire("성명", "필수", true);
    static final ImportColumn GENDER = newHire("성별(M/F)", "필수. M 또는 F", false);
    static final ImportColumn BIRTH_DATE = newHire("생년월일", "필수. YYYY-MM-DD", false);
    static final ImportColumn ADDRESS = newHire("주소", "필수. 쉼표가 있으면 칸 전체를 따옴표로 감싸 주세요", false);
    static final ImportColumn JOB_DESCRIPTION = newHire("종사업무", "필수", false);
    static final ImportColumn EMPLOYMENT_TYPE = newHire("고용형태코드", "필수. 공통코드 고용형태의 코드 또는 이름", false);
    static final ImportColumn WORK_LOCATION = newHire("근무지코드", "공통코드 근무지의 코드 또는 이름", false);
    static final ImportColumn CONTRACT_START = newHire("계약시작일", "YYYY-MM-DD. 기간제는 필수", false);
    static final ImportColumn CONTRACT_END = newHire("계약종료일", "YYYY-MM-DD. 기간제는 필수", false);
    static final ImportColumn WEEKLY_MINUTES = newHire("1주소정근로시간(분)", "분 단위 정수", false);

    static final List<ImportColumn> NEW_HIRE_COLUMNS = List.of(SITE_CODE, NAME, GENDER, BIRTH_DATE, ADDRESS,
            JOB_DESCRIPTION, EMPLOYMENT_TYPE, WORK_LOCATION, CONTRACT_START, CONTRACT_END, WEEKLY_MINUTES);

    static final List<ImportColumn> COLUMNS = java.util.stream.Stream.concat(
            java.util.stream.Stream.of(EMP_NO, TYPE, DATE, DEPT_ID, GRADE, TITLE, REASON, LEAVE_START, LEAVE_END,
                    LEAVE_TYPE, RETIRE_REASON),
            NEW_HIRE_COLUMNS.stream()).toList();

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        return new ImportColumn(label, required, required ? "필수. " + description : description, example, shown);
    }

    private static ImportColumn newHire(String label, String description, boolean shown) {
        return new ImportColumn(label, false, "신규 입사자만(사번을 비운 입사 행). " + description, "", shown);
    }

    /**
     * 검사를 통과한 한 행: 사원과 발령 등록 요청. 신규 입사자 행(#447)은 empId·empNo 가 null 이고 newHire 에 사원 정보가 있다.
     */
    public record Item(Long empId, String empNo, AppointmentRequest request, EmployeeCreateRequest newHire) {
        public Item(long empId, String empNo, AppointmentRequest request) {
            this(Long.valueOf(empId), empNo, request, null);
        }
    }

    private final AppointmentService appointments;
    private final EmployeeRepository employees;
    private final AppointmentTypeRules apptTypes;
    private final CommonCodeRepository codes;
    private final Validator validator;
    private final OrgWriteLock orgLock;
    private final JdbcTemplate jdbc;
    private final EmployeeImportTarget employeeImports;
    private final Clock clock;

    @Autowired
    public AppointmentImportTarget(AppointmentService appointments, EmployeeRepository employees,
            AppointmentTypeRules apptTypes, CommonCodeRepository codes, Validator validator, OrgWriteLock orgLock,
            JdbcTemplate jdbc, EmployeeImportTarget employeeImports) {
        this(appointments, employees, apptTypes, codes, validator, orgLock, jdbc, employeeImports,
                Clock.system(ZoneId.of("Asia/Seoul")));
    }

    AppointmentImportTarget(AppointmentService appointments, EmployeeRepository employees,
            AppointmentTypeRules apptTypes, CommonCodeRepository codes, Validator validator, OrgWriteLock orgLock,
            JdbcTemplate jdbc, EmployeeImportTarget employeeImports, Clock clock) {
        this.employeeImports = employeeImports;
        this.appointments = appointments;
        this.employees = employees;
        this.apptTypes = apptTypes;
        this.codes = codes;
        this.validator = validator;
        this.orgLock = orgLock;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "appointment-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    /** 일반 발령 확정과 같은 순서로, 사원 행을 읽거나 잠그기 전에 조직 잠금을 잡는다. */
    @Override
    public void beforeConfirm() {
        orgLock.acquire();
    }

    /** 한 사원의 검사 상태. state 가 null 이면 아직 발령 이력이 없다. broken 이면 앞 행 오류로 이어서 계산할 수 없다. */
    private static final class EmpState {
        final Employee employee;
        Snapshot state;
        LocalDate lastDate;
        boolean fromFile;
        ImportRow lastRow;
        boolean broken;

        EmpState(Employee employee) {
            this.employee = employee;
        }
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        ImportCodes codeOf = new ImportCodes(codes, enterCd);
        LocalDate today = LocalDate.now(clock);
        Map<String, Optional<EmpState>> byNo = new LinkedHashMap<>();
        Map<String, Integer> newHirePeople = new HashMap<>();
        int[] newHires = new int[1]; // 오류 없는 신규 입사자 행 수
        return new Checker<>() {
            @Override
            public Item check(ImportRow row) {
                String empNo = row.text(EMP_NO);
                String typeCode = codeOf.resolve(row, TYPE, CodeGroups.APPOINTMENT_TYPE, "발령유형");
                LocalDate date = row.date(DATE);
                AppointmentRequest req = new AppointmentRequest(typeCode, date, row.longValue(DEPT_ID),
                        codeOf.resolve(row, GRADE, CodeGroups.JOB_GRADE, "직급"),
                        codeOf.resolve(row, TITLE, CodeGroups.JOB_TITLE, "직책"), row.text(REASON),
                        row.date(LEAVE_START), row.date(LEAVE_END),
                        codeOf.resolve(row, RETIRE_REASON, CodeGroups.RETIREMENT_REASON, "퇴직사유"),
                        codeOf.resolve(row, LEAVE_TYPE, CodeGroups.LEAVE_OF_ABSENCE_TYPE, "휴직 유형"));
                boolean newHireCells = NEW_HIRE_COLUMNS.stream().anyMatch(c -> row.text(c) != null);
                if (empNo == null && !newHireCells) {
                    row.error("사번을 써 주세요. 신규 입사자는 사번을 비우고 입사 발령과 신규 입사자 칸을 써 주세요");
                }
                if (empNo != null && newHireCells) {
                    row.error("사번이 있는 행에는 신규 입사자 칸(성명 등)을 비워 주세요. 신규 입사자는 사번을 비워 주세요");
                }
                if (row.errors().isEmpty()) {
                    validator.validate(req).stream().map(ConstraintViolation::getMessage).sorted()
                            .forEach(row::error);
                }
                if (date != null && date.isAfter(today)) {
                    row.error("오늘 이후 발령은 가져올 수 없어요. 지난 발령만 올려 주세요");
                }
                AppointmentType type = null;
                if (row.errors().isEmpty()) {
                    Optional<ApptCode> code = apptTypes.find(enterCd, typeCode);
                    if (code.isEmpty()) {
                        row.error("없는 발령유형이에요: " + typeCode);
                    } else if (!code.get().code().isActive()) {
                        row.error("사용하지 않는 발령유형이에요: " + typeCode);
                    }
                    type = code.map(ApptCode::type).orElse(null);
                }
                if (empNo == null) {
                    if (!row.errors().isEmpty() || type == null) {
                        return null;
                    }
                    if (type != AppointmentType.HIRE) {
                        row.error("사번을 비울 수 있는 건 신규 입사자의 입사 발령뿐이에요. 기존 사원은 사번을 써 주세요");
                        return null;
                    }
                    EmployeeCreateRequest emp = newHire(enterCd, codeOf, row, req, newHirePeople);
                    if (row.errors().isEmpty()) {
                        newHires[0]++;
                    }
                    return new Item(null, null, req, emp);
                }
                EmpState st = empNo == null ? null : byNo.computeIfAbsent(empNo, no -> load(enterCd, no)).orElse(null);
                if (empNo != null && st == null) {
                    row.error("없는 사번이에요: " + empNo);
                    return null;
                }
                if (st == null) {
                    return null;
                }
                st.lastRow = row;
                if (!st.broken && row.errors().isEmpty() && type != null) {
                    simulate(st, type, req, row);
                }
                if (!row.errors().isEmpty()) {
                    st.broken = true;
                }
                return new Item(st.employee.getEmpId(), st.employee.getEmpNo(), req);
            }

            @Override
            public void finish() {
                for (Optional<EmpState> o : byNo.values()) {
                    o.filter(st -> !st.broken && st.fromFile).ifPresent(AppointmentImportTarget::matchCurrent);
                }
            }

            /** 확정하면 함께 만들 신규 사원 수(#447, 오류 없는 신규 입사자 행). 기존 사원 발령은 전체 행 수로 보인다. */
            @Override
            public List<String> summary() {
                return newHires[0] == 0 ? List.of() : List.of("신규 사원 " + newHires[0] + "명 생성");
            }
        };
    }

    /**
     * 신규 입사자 행(#447): 사번을 비운 입사 발령. 사원 정보 형식·명부 검사는 사원 일괄 등록과 같은 검사
     * ({@link EmployeeImportTarget#checkNewEmployee})를 쓰고, 입사일은 발령일로 둔다(#446 과 같음). 소속·직급·직책은 발령 칸에만 쓴다.
     * 같은 파일 안에서 성명+생년월일이 같은 신규 입사자는 같은 사람을 두 번 올렸을 수 있어 경고한다(동명이인이 있을 수 있어 막지는 않음).
     */
    private EmployeeCreateRequest newHire(String enterCd, ImportCodes codeOf, ImportRow row, AppointmentRequest req,
            Map<String, Integer> people) {
        EmployeeCreateRequest emp = new EmployeeCreateRequest(row.text(SITE_CODE), row.text(NAME), row.text(GENDER),
                row.date(BIRTH_DATE), row.text(ADDRESS), null, row.text(JOB_DESCRIPTION), null, req.effectiveDate(),
                null, row.date(CONTRACT_START), row.date(CONTRACT_END),
                codeOf.resolve(row, EMPLOYMENT_TYPE, CodeGroups.EMPLOYMENT_TYPE, "고용형태"),
                row.integer(WEEKLY_MINUTES),
                codeOf.resolve(row, WORK_LOCATION, CodeGroups.WORK_LOCATION, "근무지"), null, null, null, null, null,
                null);
        if (row.errors().isEmpty()) {
            validator.validate(emp).stream().map(ConstraintViolation::getMessage).sorted().forEach(row::error);
        }
        if (row.errors().isEmpty()) {
            employeeImports.checkNewEmployee(enterCd, emp, row);
        }
        if (emp.name() != null && emp.birthDate() != null) {
            Integer first = people.putIfAbsent(emp.name() + "\u0000" + emp.birthDate(), row.rowNo());
            if (first != null) {
                row.warn(first + "행과 성명·생년월일이 같아요. 같은 사람을 두 번 올리지 않았는지 확인해 주세요");
            }
        }
        return emp;
    }

    private Optional<EmpState> load(String enterCd, String empNo) {
        return employees.findByEnterCdAndEmpNo(enterCd, empNo).map(e -> {
            EmpState st = new EmpState(e);
            // 이미 확정된 발령(취소 여부와 관계없이)의 가장 늦은 발령일. 그보다 앞선 발령은 확정할 수 없다.
            st.lastDate = appointments.listByEmployee(enterCd, e.getEmpId()).stream()
                    .filter(AppointmentView::confirmed).map(AppointmentView::effectiveDate)
                    .max(LocalDate::compareTo).orElse(null);
            if (st.lastDate != null) {
                AppointmentDtos.AssignmentView a = appointments.assignmentOn(enterCd, e.getEmpId(), st.lastDate);
                st.state = new Snapshot(a.deptId(), a.jobGradeCode(), a.jobTitleCode(), a.empStatus());
            }
            return st;
        });
    }

    /** 한 행을 반영한 뒤의 소속·직급·직책·재직상태를 계산한다. 유형별 세부 규칙은 저장 때 AppointmentService 가 검사한다. */
    private static void simulate(EmpState st, AppointmentType type, AppointmentRequest req, ImportRow row) {
        LocalDate date = req.effectiveDate();
        Employee e = st.employee;
        if (st.lastDate != null && date.isBefore(st.lastDate)) {
            row.error(st.fromFile ? "같은 사원의 발령은 발령일 순서로 써 주세요"
                    : "이미 확정된 발령(" + st.lastDate + ")보다 앞선 발령은 가져올 수 없어요");
            return;
        }
        if (type == AppointmentType.HIRE) {
            if (st.state != null) {
                row.error("이 사원에게는 이미 입사 발령이 있어요");
                return;
            }
            if (!date.equals(e.getHireDate())) {
                row.error("입사 발령일은 입사일(" + e.getHireDate() + ")과 같아야 해요");
                return;
            }
            st.state = new Snapshot(req.afterDeptId(), req.afterJobGradeCode(), req.afterJobTitleCode(),
                    EmpStatus.ACTIVE);
        } else {
            if (st.state == null) {
                row.error("발령 이력이 없는 사원은 입사 발령부터 써 주세요");
                return;
            }
            Snapshot b = st.state;
            st.state = new Snapshot(type.changes(Field.DEPT) ? req.afterDeptId() : b.deptId(),
                    type.changes(Field.GRADE) ? req.afterJobGradeCode() : b.jobGradeCode(),
                    type.changes(Field.TITLE) ? req.afterJobTitleCode() : b.jobTitleCode(),
                    switch (type) {
                        case LEAVE -> EmpStatus.ON_LEAVE;
                        case RETURN -> EmpStatus.ACTIVE;
                        case RETIREMENT -> EmpStatus.RETIRED;
                        default -> b.status();
                    });
        }
        st.lastDate = date;
        st.fromFile = true;
    }

    /** 사원 현재 정보와 일치 검사: 마지막 행까지 반영한 값이 사원의 지금 값과 다르면 마지막 행 오류. */
    private static void matchCurrent(EmpState st) {
        Employee e = st.employee;
        Snapshot s = st.state;
        List<String> diff = new ArrayList<>();
        if (!Objects.equals(s.deptId(), e.getCurrentDeptId())) {
            diff.add("소속");
        }
        if (!Objects.equals(s.jobGradeCode(), e.getJobGradeCode())) {
            diff.add("직급");
        }
        if (!Objects.equals(s.jobTitleCode(), e.getJobTitleCode())) {
            diff.add("직책");
        }
        if (s.status() == null || !s.status().name().equals(e.getEmpStatus())) {
            diff.add("재직상태");
        }
        if (!diff.isEmpty()) {
            st.lastRow.error("이 사원의 마지막 발령 결과가 사원 현재 정보와 달라요(" + String.join("·", diff)
                    + "). 파일이나 사원 정보를 확인해 주세요");
        }
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        if (item.newHire() != null) {
            // 신규 입사자(#447): 사원 + 입사 발령을 #446 과 같은 경로로 만들고 바로 확정한다. 같은 확정 트랜잭션이라 실패하면 모두 되돌린다.
            try {
                AppointmentView created = appointments.createNewHire(enterCd,
                        new NewHireRequest(item.newHire(), item.request()), actor);
                AppointmentView v = appointments.confirm(enterCd, created.apptId());
                String empNo = employees.findByEnterCdAndEmpId(enterCd, v.empId()).map(Employee::getEmpNo).orElse("신규");
                return new Applied(v.apptId(), empNo + " " + v.apptNo(), v.empId());
            } catch (AppointmentException e) {
                throw new DataImportException(e.status(), "신규 입사자: " + e.getMessage());
            } catch (EmployeeException e) {
                throw new DataImportException(e.status(), "신규 입사자: " + e.getMessage());
            }
        }
        try {
            AppointmentView created = appointments.create(enterCd, item.empId(), item.request());
            AppointmentView v = appointments.confirm(enterCd, created.apptId());
            return new Applied(v.apptId(), item.empNo() + " " + v.apptNo(), item.empId());
        } catch (AppointmentException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        } catch (EmployeeException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        }
    }

    /**
     * 가져온 발령을 지운다. 확정 발령은 평소 지울 수 없지만(취소 발령으로 되돌림), 가져오기 되돌리기는 잘못 옮긴 기록을
     * 묶음째 없애는 일이라 가져오기가 만든 행만 지운다. 가져온 뒤 그 사원에게 다른 발령이 생겼거나(이력의 이전 값이 어긋남)
     * 취소 발령·가족돌봄 휴직 신청이 이 발령을 가리키면 409 로 거부한다. 지운 뒤 사원 현재 값을 이력으로 다시 맞춘다.
     */
    @Override
    public void undo(String enterCd, long apptId, String label, RequestActor actor) {
        List<Long> emp = jdbc.queryForList("SELECT emp_id FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?",
                Long.class, enterCd, apptId);
        if (emp.isEmpty()) {
            throw new DataImportException(HttpStatus.CONFLICT, "발령이 이미 없어요");
        }
        undoEmployee(enterCd, emp.get(0), List.of(apptId),
                message -> new DataImportException(HttpStatus.CONFLICT, message));
    }

    /**
     * 한 사원의 가져온 발령을 모두 지운 뒤 현재 정보를 한 번만 다시 맞춘다. 가져오기가 함께 만든 신규 사원(#447, new_hire_yn = Y)이면
     * 현재 정보를 맞추는 대신 그 사원도 지운다. 그 사원이 퇴직 처리돼 명부 보존기한이 남았으면 409 로 거부한다. 가져온 뒤
     * 계정·근태·계약·주민등록번호 등 다른 데이터가 그 사원을 가리키면 FK 가 막으므로
     * 409 로 거부한다(그 데이터는 지우지 않는다). 사번 순번은 되돌리지 않는다(사원 가져오기 되돌리기·#446 과 같음).
     */
    private void undoEmployee(String enterCd, long empId, List<Long> apptIds,
            Function<String, DataImportException> conflict) {
        // 사원 행을 잠그면서 퇴직 명부 보존기한이 남았는지 함께 본다(사원 가져오기 되돌리기와 같은 검사).
        List<Integer> retained = jdbc.queryForList("SELECT CASE WHEN retire_date IS NOT NULL"
                + " AND record_retention_until >= TRUNC(SYSDATE) THEN 1 ELSE 0 END"
                + " FROM employee WHERE enter_cd = ? AND emp_id = ? FOR UPDATE", Integer.class, enterCd, empId);
        long newestImportedId = apptIds.stream().mapToLong(Long::longValue).max().orElseThrow();
        Integer later = jdbc.queryForObject("SELECT COUNT(*) FROM hr_appointment WHERE enter_cd = ? AND emp_id = ?"
                + " AND appt_id > ?", Integer.class, enterCd, empId, newestImportedId);
        if (later != null && later > 0) {
            throw conflict.apply("가져온 뒤 이 사원에게 다른 발령이 등록돼 되돌릴 수 없어요");
        }
        boolean newHire = apptIds.stream().anyMatch(id -> jdbc.queryForList(
                "SELECT new_hire_yn FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", String.class, enterCd, id)
                .contains("Y"));
        // 근로기준법 제42조: 근로자 명부는 보존기한(퇴직일 + legal_rate 보존 연수, EmployeeService.retire 가 저장)까지 보존한다.
        // 퇴직 처리는 발령·참조 행을 만들지 않아 FK 로 막히지 않으므로, 보존기한이 남은 신규 사원은 지우지 않고 거부한다.
        if (newHire && retained.contains(1)) {
            throw conflict.apply("보존기한이 남은 퇴직 사원이라 되돌릴 수 없어요");
        }
        try {
            for (long id : apptIds) {
                jdbc.update("DELETE FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", enterCd, id);
            }
        } catch (DataIntegrityViolationException e) {
            throw conflict.apply("가져온 뒤 이 발령에 취소 발령·휴직 신청 등이 연결돼 되돌릴 수 없어요");
        }
        if (!newHire) {
            appointments.syncEmployee(enterCd, empId);
            return;
        }
        try {
            jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", enterCd, empId);
        } catch (DataIntegrityViolationException e) {
            throw conflict.apply("가져오기로 만든 신규 사원에게 계정·근태·계약·주민등록번호 등 다른 데이터가 생겨 되돌릴 수 없어요");
        }
    }

    /** 같은 사원의 가져온 발령을 모두 지운 뒤 현재 정보를 한 번만 다시 맞춘다(신규 사원이면 사원도 지운다, #447). */
    @Override
    public void undoBatch(String enterCd, List<UndoItem> items, RequestActor actor) {
        Map<Long, List<UndoItem>> byEmployee = new LinkedHashMap<>();
        for (UndoItem item : items) {
            List<Long> emp = jdbc.queryForList(
                    "SELECT emp_id FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", Long.class,
                    enterCd, item.refId());
            if (emp.isEmpty()) {
                throw undoError(item, "발령이 이미 없어요");
            }
            byEmployee.computeIfAbsent(emp.get(0), ignored -> new ArrayList<>()).add(item);
        }
        for (Map.Entry<Long, List<UndoItem>> entry : byEmployee.entrySet()) {
            List<UndoItem> employeeItems = entry.getValue();
            undoEmployee(enterCd, entry.getKey(), employeeItems.stream().map(UndoItem::refId).toList(),
                    message -> undoError(employeeItems.get(0), message));
        }
    }

    private static DataImportException undoError(UndoItem item, String message) {
        return new DataImportException(HttpStatus.CONFLICT,
                item.rowNo() + "행(" + item.refLabel() + "): " + message);
    }
}
