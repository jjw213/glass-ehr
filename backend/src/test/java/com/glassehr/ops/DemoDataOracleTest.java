package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 데모 데이터 지우기·만들기 전체를 돌려 본다(테스트 끝에 롤백). 실행 조건: {@code ORACLE_IT=true}.
 * 단계별 결과를 실패 메시지에 모두 붙여 CI 로그에서 바로 원인을 볼 수 있게 한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class DemoDataOracleTest {

    @Autowired
    private DemoDataService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 고객사_데이터를_지우고_데모_사원_발령_급여정보_출퇴근을_만든다() {
        String tenant = jdbc.queryForObject("SELECT tenant_id FROM enter_company WHERE enter_cd = 'C001'", String.class);
        Integer holidaysBefore = jdbc.queryForObject("SELECT COUNT(*) FROM holiday WHERE enter_cd = 'C001'", Integer.class);

        DemoDataService.Result r = service.doRebuild("it-ops", tenant, new DemoDataService.Request("C001", List.of("admin"), null),
                "127.0.0.1");
        String log = String.join("\n", r.steps().stream().map(s -> (s.ok() ? "OK  " : "FAIL") + " " + s.step() + " — "
                + s.message()).toList());

        assertThat(r.steps()).as(log).filteredOn(s -> s.step().startsWith("사원 ") && s.ok()).hasSizeGreaterThanOrEqualTo(24);
        assertThat(r.steps()).as(log).filteredOn(s -> s.step().equals("부서 11개") || s.step().startsWith("사번 규칙")
                || s.step().equals("가족·학력·자격") || s.step().equals("부서장")).allMatch(DemoDataService.StepResult::ok);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE enter_cd = 'C001'", Integer.class)).as(log)
                .isEqualTo(r.steps().stream().filter(s -> s.step().startsWith("사원 ") && s.ok()).count());
        assertThat(jdbc.queryForList("SELECT emp_no FROM employee WHERE enter_cd = 'C001'", String.class)).as(log)
                .allMatch(no -> no.matches("^20[0-9]{2}[0-9]{3}$"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hr_appointment WHERE enter_cd = 'C001'", Integer.class))
                .isGreaterThan(40);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM holiday WHERE enter_cd = 'C001'", Integer.class))
                .isEqualTo(holidaysBefore);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE enter_cd = 'C001' AND login_id = 'admin'",
                Integer.class)).isLessThanOrEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM attendance_punch WHERE enter_cd = 'C001'", Integer.class))
                .as(log).isGreaterThan(500);
    }
}
