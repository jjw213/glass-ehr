package com.glassehr.appointment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.appointment.AppointmentDtos.AppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeService;
import com.glassehr.employee.RequestActor;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 V014·JPA 매핑(ddl-auto: validate)·시퀀스 채번·DB 제약을 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 각 테스트는 롤백한다(시퀀스 번호는 되돌아가지 않는다).
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class AppointmentOracleTest {

    private static final LocalDate D0 = LocalDate.of(1903, 1, 1);
    private static final RequestActor HR = new RequestActor("it-hr", RequestActor.Role.HR, "127.0.0.1", "C001");

    @Autowired
    private AppointmentService service;

    @Autowired
    private EmployeeService employees;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private com.glassehr.org.OrgDeptService orgs;

    private long employee() {
        return employees.create("C001", new EmployeeCreateRequest("S01", "예시사원IT", "F", LocalDate.of(1880, 1, 1),
                "가상시 예시구 샘플로 0", null, "시험", null, D0, null, null, null, "REGULAR", 2400, null, null, null,
                null, "STAFF", null, null), HR).empId();
    }

    @Test
    void 휴직_등록_확정_조회가_된다() {
        long emp = employee();
        AppointmentView v = service.create("C001", emp, new AppointmentRequest("LEAVE", D0.plusDays(10), null, null, null,
                "육아휴직 신청", D0.plusDays(10), D0.plusMonths(6), null, "PARENTAL_LEAVE"));
        assertThat(v.apptNo()).matches(AppointmentNoGenerator.APPT_NO_PATTERN);
        service.confirm("C001", v.apptId());
        assertThat(service.listByEmployee("C001", emp)).singleElement().satisfies(a -> {
            assertThat(a.confirmed()).isTrue();
            assertThat(a.confirmedAt()).isNotNull();
            assertThat(a.after().status()).isEqualTo(EmpStatus.ON_LEAVE);
            assertThat(a.leaveEndDate()).isEqualTo(D0.plusMonths(6));
            assertThat(a.leaveTypeCode()).isEqualTo("PARENTAL_LEAVE");
        });
    }

    @Test
    void 미래_전입이_확정된_빈_부서는_폐지할_수_없다() {
        long emp = employee();
        long dept = orgs.create("C001", new com.glassehr.org.OrgDtos.DeptCreateRequest(
                "IT_FUTURE_APPT", "예시 미래 전입 부서", null, null, 0, D0, "IT 가상 부서")).deptId();
        LocalDate future = LocalDate.of(2199, 1, 1);
        long appt = service.create("C001", emp, new AppointmentRequest("TRANSFER", future, dept, null, null,
                "IT 미래 전입", null, null)).apptId();
        service.confirm("C001", appt);
        assertThat(service.countDeptMembersOnOrAfter("C001", dept, future.minusDays(1))).isEqualTo(1);
        assertThatThrownBy(() -> orgs.close("C001", dept,new com.glassehr.org.OrgDtos.DeptCloseRequest(
                future.minusDays(1), "IT 폐지 시도")))
                .isInstanceOfSatisfying(com.glassehr.org.OrgException.class, e -> {
                    assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("소속 재직자가 1명");
                });
    }

    private AppointmentView newHire(String name, long dept) {
        return service.createNewHire("C001", new AppointmentDtos.NewHireRequest(new EmployeeCreateRequest("S01", name,
                "M", LocalDate.of(1880, 2, 29), "가상시 예시구 샘플로 0", null, "시험", null, D0, null, null, null,
                "REGULAR", 2400, null, null, null, null, null, null, null),
                new AppointmentRequest("HIRE", D0, dept, "STAFF", null, null, null, null)), HR);
    }

    private long itDept(String code) {
        return orgs.create("C001", new com.glassehr.org.OrgDtos.DeptCreateRequest(code, "예시 입사 부서", null, null, 0, D0,
                "IT 가상 부서")).deptId();
    }

    @Test
    void 신규_입사자_발령은_입사예정_사원과_발령을_만들고_사번이_겹치지_않고_확정하면_반영된다() {
        // #446
        long dept = itDept("IT_NEW_HIRE_A");
        AppointmentView a = newHire("예시입사자가", dept);
        AppointmentView b = newHire("예시입사자나", dept);
        assertThat(a.newHire()).isTrue();
        assertThat(jdbc.queryForObject("SELECT new_hire_yn FROM hr_appointment WHERE appt_id = ?", String.class,
                a.apptId())).isEqualTo("Y");
        String noA = jdbc.queryForObject("SELECT emp_no FROM employee WHERE emp_id = ?", String.class, a.empId());
        String noB = jdbc.queryForObject("SELECT emp_no FROM employee WHERE emp_id = ?", String.class, b.empId());
        assertThat(noA).isNotEqualTo(noB).startsWith("S01-1903-");
        // 확정 전: 소속 없음
        assertThat(jdbc.queryForObject("SELECT current_dept_id FROM employee WHERE emp_id = ?", Long.class, a.empId()))
                .isNull();
        service.confirm("C001", a.apptId());
        assertThat(jdbc.queryForObject("SELECT current_dept_id FROM employee WHERE emp_id = ?", Long.class, a.empId()))
                .isEqualTo(dept);
        assertThat(jdbc.queryForObject("SELECT emp_status FROM employee WHERE emp_id = ?", String.class, a.empId()))
                .isEqualTo("ACTIVE");
    }

    @Test
    void 확정_전_신규_입사_발령을_지우면_사원도_지우고_다른_데이터가_붙었으면_막는다() {
        long dept = itDept("IT_NEW_HIRE_B");
        AppointmentView a = newHire("예시입사자다", dept);
        service.delete("C001", a.apptId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE emp_id = ?", Integer.class, a.empId()))
                .isZero();

        // 기존 사원 입사 발령은 지워도 사원이 남는다(회귀)
        long emp = employee();
        AppointmentView old = service.create("C001", emp, new AppointmentRequest("HIRE", D0, dept, "STAFF", null, null,
                null, null));
        service.delete("C001", old.apptId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE emp_id = ?", Integer.class, emp)).isOne();

        // 입사예정 사원에 다른 발령이 붙으면 FK 가 막아 409, 발령도 남는다(마지막에 둔다: 실패한 flush 뒤라 롤백만 한다)
        AppointmentView b = newHire("예시입사자라", dept);
        service.create("C001", b.empId(), new AppointmentRequest("TRANSFER", D0.plusDays(3), itDept("IT_NEW_HIRE_C"),
                null, null, "IT 전보", null, null));
        assertThatThrownBy(() -> service.delete("C001", b.apptId()))
                .isInstanceOfSatisfying(com.glassehr.employee.EmployeeException.class,
                        e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.CONFLICT));
    }

    @Test
    void DB는_빈_사유와_휴직일_없는_휴직과_확정일시_없는_확정을_거부한다() {
        long emp = employee();
        AppointmentView v = service.create("C001", emp, new AppointmentRequest("LEAVE", D0.plusDays(1), null, null, null,
                "사유", D0.plusDays(1), D0.plusDays(2), null, "OTHER"));
        assertThatThrownBy(() -> jdbc.update("UPDATE hr_appointment SET reason = ' ' WHERE appt_id = ?", v.apptId()))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE hr_appointment SET leave_end_date = NULL WHERE appt_id = ?",
                v.apptId())).isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE hr_appointment SET confirmed_yn = 'Y' WHERE appt_id = ?",
                v.apptId())).isInstanceOf(DataIntegrityViolationException.class);
    }
}
