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
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.org.OrgWriteLock;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
 * </ul>
 * 법인은 세션 현재 법인만 쓴다. 다른 법인 사번은 없는 사번과 같다.
 */
@Component
public class AppointmentImportTarget implements ImportTarget<AppointmentImportTarget.Item> {

    public static final String KEY = "APPOINTMENT";

    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "S0120260001", true);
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

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, TYPE, DATE, DEPT_ID, GRADE, TITLE, REASON, LEAVE_START,
            LEAVE_END, LEAVE_TYPE, RETIRE_REASON);

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        return new ImportColumn(label, required, required ? "필수. " + description : description, example, shown);
    }

    /** 검사를 통과한 한 행: 사원과 발령 등록 요청. */
    public record Item(long empId, String empNo, AppointmentRequest request) {
    }

    private final AppointmentService appointments;
    private final EmployeeRepository employees;
    private final AppointmentTypeRules apptTypes;
    private final CommonCodeRepository codes;
    private final Validator validator;
    private final OrgWriteLock orgLock;
    private final JdbcTemplate jdbc;
    private final Clock clock;

    @Autowired
    public AppointmentImportTarget(AppointmentService appointments, EmployeeRepository employees,
            AppointmentTypeRules apptTypes, CommonCodeRepository codes, Validator validator, OrgWriteLock orgLock,
            JdbcTemplate jdbc) {
        this(appointments, employees, apptTypes, codes, validator, orgLock, jdbc,
                Clock.system(ZoneId.of("Asia/Seoul")));
    }

    AppointmentImportTarget(AppointmentService appointments, EmployeeRepository employees,
            AppointmentTypeRules apptTypes, CommonCodeRepository codes, Validator validator, OrgWriteLock orgLock,
            JdbcTemplate jdbc, Clock clock) {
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
                if (empNo == null) {
                    row.error("사번을 써 주세요");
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
        };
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
        try {
            AppointmentView created = appointments.create(enterCd, item.empId(), item.request());
            AppointmentView v = appointments.confirm(enterCd, created.apptId());
            return new Applied(v.apptId(), item.empNo() + " " + v.apptNo(), item.empId());
        } catch (AppointmentException e) {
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
        long empId = emp.get(0);
        jdbc.queryForList("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_id = ? FOR UPDATE", Long.class,
                enterCd, empId);
        Integer later = jdbc.queryForObject("SELECT COUNT(*) FROM hr_appointment WHERE enter_cd = ? AND emp_id = ?"
                + " AND appt_id > ?", Integer.class, enterCd, empId, apptId);
        if (later != null && later > 0) {
            throw new DataImportException(HttpStatus.CONFLICT,
                    "가져온 뒤 이 사원에게 다른 발령이 등록돼 되돌릴 수 없어요");
        }
        try {
            jdbc.update("DELETE FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", enterCd, apptId);
        } catch (DataIntegrityViolationException e) {
            throw new DataImportException(HttpStatus.CONFLICT,
                    "가져온 뒤 이 발령에 취소 발령·휴직 신청 등이 연결돼 되돌릴 수 없어요");
        }
        appointments.syncEmployee(enterCd, empId);
    }

    /** 같은 사원의 가져온 발령을 모두 지운 뒤 현재 정보를 한 번만 다시 맞춘다. */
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
            long empId = entry.getKey();
            List<UndoItem> employeeItems = entry.getValue();
            jdbc.queryForList("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_id = ? FOR UPDATE", Long.class,
                    enterCd, empId);
            long newestImportedId = employeeItems.stream().mapToLong(UndoItem::refId).max().orElseThrow();
            Integer later = jdbc.queryForObject("SELECT COUNT(*) FROM hr_appointment WHERE enter_cd = ? AND emp_id = ?"
                    + " AND appt_id > ?", Integer.class, enterCd, empId, newestImportedId);
            if (later != null && later > 0) {
                throw undoError(employeeItems.get(0), "가져온 뒤 이 사원에게 다른 발령이 등록돼 되돌릴 수 없어요");
            }
            try {
                for (UndoItem item : employeeItems) {
                    jdbc.update("DELETE FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", enterCd,
                            item.refId());
                }
            } catch (DataIntegrityViolationException e) {
                throw undoError(employeeItems.get(0), "가져온 뒤 이 발령에 취소 발령·휴직 신청 등이 연결돼 되돌릴 수 없어요");
            }
            appointments.syncEmployee(enterCd, empId);
        }
    }

    private static DataImportException undoError(UndoItem item, String message) {
        return new DataImportException(HttpStatus.CONFLICT,
                item.rowNo() + "행(" + item.refLabel() + "): " + message);
    }
}
