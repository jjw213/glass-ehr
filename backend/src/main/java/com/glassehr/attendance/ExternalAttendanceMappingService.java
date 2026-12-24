package com.glassehr.attendance;

import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 외부 근태 가져오기(#356) 매핑 관리: 외부 사번 → 사원, 외부 근무구분·휴가종류·근태구분 → Glass HR 코드. 모두 법인별.
 * 다른 법인 사원은 존재 여부를 드러내지 않고 404.
 */
@Service
public class ExternalAttendanceMappingService {

    public static final String WORK_TYPE = "WORK_TYPE";
    /** 공통코드 그룹 이름과 같다(V041). */
    public static final String LEAVE_TYPE = "LEAVE_TYPE";
    public static final String ATTENDANCE_TYPE = "ATTENDANCE_TYPE";
    static final Set<String> KINDS = Set.of(WORK_TYPE, LEAVE_TYPE, ATTENDANCE_TYPE);
    /** 근무구분 매핑 대상(V113 ck_att_import_code_map_work). */
    static final Set<String> WORK_TYPE_TARGETS = Set.of("WORK", "HOLIDAY_WORK", "LEAVE", "ABSENT", "OFF");
    static final int MAX_EXT_LENGTH = 50;

    private final ExternalAttendanceStore store;
    private final EmployeeRepository employees;
    private final Clock clock;

    @Autowired
    public ExternalAttendanceMappingService(ExternalAttendanceStore store, EmployeeRepository employees) {
        this(store, employees, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    ExternalAttendanceMappingService(ExternalAttendanceStore store, EmployeeRepository employees, Clock clock) {
        this.store = store;
        this.employees = employees;
        this.clock = clock.withZone(ZoneId.of("Asia/Seoul"));
    }

    public List<ExternalAttendanceStore.EmpMap> empMaps(String enterCd) {
        return store.empMaps(enterCd);
    }

    public List<ExternalAttendanceStore.CodeMap> codeMaps(String enterCd) {
        return store.codeMaps(enterCd);
    }

    @Transactional
    public void saveEmpMap(String enterCd, String extEmpNo, String empNo, String actor) {
        String ext = ext(extEmpNo, "외부사번");
        if (empNo == null || empNo.isBlank()) {
            throw AttendanceException.badRequest("Glass HR 사번을 써 주세요");
        }
        Employee e = employees.findByEnterCdAndEmpNo(enterCd, empNo.strip())
                .orElseThrow(() -> AttendanceException.notFound("없는 사번이에요: " + empNo.strip()));
        store.saveEmpMap(enterCd, ext, e.getEmpId(), actor, LocalDateTime.now(clock));
    }

    @Transactional
    public void deleteEmpMap(String enterCd, String extEmpNo) {
        if (store.deleteEmpMap(enterCd, ext(extEmpNo, "외부사번")) == 0) {
            throw AttendanceException.notFound("매핑이 없어요");
        }
    }

    @Transactional
    public void saveCodeMap(String enterCd, String kind, String extValue, String targetValue, String actor) {
        String k = kind(kind);
        String ext = ext(extValue, "외부 코드");
        if (targetValue == null || targetValue.isBlank()) {
            throw AttendanceException.badRequest("Glass HR 코드를 골라 주세요");
        }
        String target = targetValue.strip();
        boolean ok = WORK_TYPE.equals(k) ? WORK_TYPE_TARGETS.contains(target)
                : store.commonCodeExists(enterCd, k, target);
        if (!ok) {
            throw AttendanceException.badRequest("없는 Glass HR 코드예요: " + target);
        }
        store.saveCodeMap(enterCd, k, ext, target, actor, LocalDateTime.now(clock));
    }

    @Transactional
    public void deleteCodeMap(String enterCd, String kind, String extValue) {
        if (store.deleteCodeMap(enterCd, kind(kind), ext(extValue, "외부 코드")) == 0) {
            throw AttendanceException.notFound("매핑이 없어요");
        }
    }

    private static String kind(String kind) {
        if (kind == null || !KINDS.contains(kind)) {
            throw AttendanceException.badRequest("매핑 종류는 WORK_TYPE·LEAVE_TYPE·ATTENDANCE_TYPE 중 하나예요");
        }
        return kind;
    }

    private static String ext(String value, String label) {
        if (value == null || value.isBlank()) {
            throw AttendanceException.badRequest(label + "을(를) 써 주세요");
        }
        String s = value.strip();
        if (s.length() > MAX_EXT_LENGTH) {
            throw AttendanceException.badRequest(label + "은(는) " + MAX_EXT_LENGTH + "자까지 쓸 수 있어요");
        }
        return s;
    }
}
