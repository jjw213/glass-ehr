package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB에서 V143 법인별 사번 규칙과 채번을 본다. 실행 조건: {@code ORACLE_IT=true}. 각 테스트는 롤백한다. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class EmpNoRuleOracleTest {

    private static final RequestActor HR = new RequestActor("it-hr", RequestActor.Role.HR, "127.0.0.1", "C001");

    @Autowired
    private EmpNoRuleService rules;

    @Autowired
    private EmployeeService employees;

    @Autowired
    private JdbcTemplate jdbc;

    private String create(LocalDate hire) {
        return employees.create("C001", new EmployeeCreateRequest("S01", "예시사원IT", "F", LocalDate.of(1880, 1, 1),
                "가상시 예시구 샘플로 0", null, "시험", null, hire, null, null, null, "REGULAR", 2400,
                null, null, null, null, "STAFF", null, null), HR).empNo();
    }

    @Test
    void 연도_순번_규칙으로_채번하고_기본_형식으로_되돌린다() {
        assertThat(rules.view("C001").custom()).isFalse();
        EmpNoRuleService.RuleView v = rules.save("C001", new EmpNoRuleService.RuleRequest("{YYYY}{SEQ}", 3), "it-hr");
        assertThat(v.custom()).isTrue();
        assertThat(v.sample()).matches("^[0-9]{4}001$");

        assertThat(create(LocalDate.of(2098, 3, 2))).isEqualTo("2098001");
        assertThat(create(LocalDate.of(2098, 5, 1))).isEqualTo("2098002");
        assertThat(jdbc.queryForObject("SELECT last_seq FROM emp_no_seq WHERE enter_cd = 'C001' AND site_code = '*'"
                + " AND hire_year = 2098", Integer.class)).isEqualTo(2);

        assertThat(rules.save("C001", new EmpNoRuleService.RuleRequest("", null), "it-hr").custom()).isFalse();
        assertThat(create(LocalDate.of(2098, 6, 1))).startsWith("S01-2098-");
    }

    @Test
    void 잘못된_형식과_DB_규칙에_맞지_않는_사번은_막는다() {
        assertThatThrownBy(() -> rules.save("C001", new EmpNoRuleService.RuleRequest("A/{SEQ}", 3), "it-hr"))
                .isInstanceOf(EmployeeException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date,"
                + " address, job_description, hire_date, employment_type_code) VALUES ('C001', '-bad', 'S01', '예시', 'M',"
                + " DATE '1880-01-01', '가상', '시험', DATE '2098-01-01', 'REGULAR')"))
                .hasMessageContaining("CK_EMPLOYEE_EMP_NO");
    }
}
