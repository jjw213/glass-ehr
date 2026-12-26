package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.auth.DemoAccountSeeder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import org.springframework.core.io.ClassPathResource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 데모 데이터 지우기·만들기 전체를 돌려 본다(테스트 끝에 롤백). 실행 조건: {@code ORACLE_IT=true}.
 * 단계별 결과를 실패 메시지에 모두 붙여 CI 로그에서 바로 원인을 볼 수 있게 한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class DemoDataOracleTest {

    // 시작 시 테스트 트랜잭션 밖에서 계정을 생성하지 않는다.
    @MockitoBean
    private DemoAccountSeeder seeder;

    // 급여 계좌 암호화용으로 테스트 컨텍스트에서만 쓸 키를 만든다.
    @DynamicPropertySource
    static void keys(DynamicPropertyRegistry registry) {
        SecureRandom random = new SecureRandom();
        String enc = Base64.getEncoder().encodeToString(random.generateSeed(32));
        String hmac = Base64.getEncoder().encodeToString(random.generateSeed(32));
        String demoPassword = Base64.getEncoder().encodeToString(random.generateSeed(24));
        registry.add("glassehr.auth.demo-password", () -> demoPassword);
        registry.add("glassehr.rrn.enc-keys", () -> "1:" + enc);
        registry.add("glassehr.rrn.current-key-version", () -> "1");
        registry.add("glassehr.rrn.hmac-key", () -> hmac);
    }

    @Autowired
    private DemoDataService service;

    @Autowired
    private JdbcTemplate jdbc;

    // SQL*Plus 명령과 COMMIT을 제외하고 기존 시드의 PL/SQL 블록만 테스트 트랜잭션에서 실행한다.
    private void seed(String name, String item) throws IOException {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM legal_rate WHERE item_code = ?", Integer.class, item) == 0) {
            String sql = new ClassPathResource("db/oracle/seed/legal_rate_" + name + ".sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            int start = sql.indexOf("\nDECLARE");
            jdbc.execute(sql.substring(start < 0 ? sql.indexOf("\nBEGIN") : start, sql.lastIndexOf("END;") + 4));
        }
    }

    // hr_current 전체 시드는 대상 중 한 항목만 있어도 중단한다. 근무 집계에 필요한 항목만 준비한다.
    private void seedWorkHoursRates() throws IOException {
        String sql = new ClassPathResource("db/oracle/seed/legal_rate_hr_current.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        for (String item : List.of("HOLIDAY_PREMIUM_THRESHOLD_HOURS", "NIGHT_WORK_START_HOUR", "NIGHT_WORK_END_HOUR",
                "OVERTIME_PREMIUM_RATE", "NIGHT_PREMIUM_RATE", "HOLIDAY_PREMIUM_RATE", "HOLIDAY_EXCESS_PREMIUM_RATE")) {
            if (jdbc.queryForObject("SELECT COUNT(*) FROM legal_rate WHERE item_code = ?", Integer.class, item) == 0) {
                String call = sql.lines().map(String::strip)
                        .filter(line -> line.startsWith("legal_rate_api.insert_period('" + item + "',"))
                        .findFirst().orElseThrow(() -> new IllegalStateException(item));
                jdbc.execute("BEGIN " + call + " END;");
            }
        }
    }

    @Test
    void 고객사_데이터를_지우고_데모_사원_발령_급여정보_출퇴근을_만든다() throws IOException {
        seed("work_pattern", "DAILY_STANDARD_WORK_HOURS");
        seed("part_time", "SHORT_TIME_WORKER_WEEKLY_HOURS_THRESHOLD");
        seedWorkHoursRates();
        seed("payroll_nontax", "NONTAX_MEAL_MONTHLY_LIMIT");
        // 퇴직 발령 흐름용 가상 입력(RecordRetentionCalculatorTest와 동일, 법령 정답값 아님).
        if (jdbc.queryForObject("SELECT COUNT(*) FROM legal_rate WHERE item_code = 'EMPLOYEE_RECORD_RETENTION_YEARS'",
                Integer.class) == 0) {
            jdbc.execute("BEGIN legal_rate_api.insert_period('EMPLOYEE_RECORD_RETENTION_YEARS', DATE '2000-01-01',"
                    + " NULL, 7, 'YEARS', 'test', 'https://example.com/test', 'test'); END;");
        }
        jdbc.update("INSERT INTO approval_template (enter_cd, request_type, valid_from, created_by)"
                + " VALUES ('C001', 'DEMO_TEST', DATE '2020-01-01', 'test')");
        jdbc.update("INSERT INTO approval_template_step (enter_cd, template_id, step_no, approver_kind, approver_ref)"
                + " SELECT enter_cd, template_id, 1, 'EMPLOYEE', '9999999999' FROM approval_template"
                + " WHERE enter_cd = 'C001' AND request_type = 'DEMO_TEST'");
        String tenant = jdbc.queryForObject("SELECT tenant_id FROM enter_company WHERE enter_cd = 'C001'", String.class);
        Integer holidaysBefore = jdbc.queryForObject("SELECT COUNT(*) FROM holiday WHERE enter_cd = 'C001'", Integer.class);

        DemoDataService.Result r = service.doRebuild("it-ops", tenant, new DemoDataService.Request("C001", List.of("admin"), null),
                "127.0.0.1");
        String log = String.join("\n", r.steps().stream().map(s -> (s.ok() ? "OK  " : "FAIL") + " " + s.step() + " — "
                + s.message()).toList());

        assertThat(jdbc.queryForList("""
                SELECT login_id FROM app_user WHERE enter_cd = 'C001' AND emp_id IS NOT NULL
                  AND active_yn = 'Y' AND password_hash IS NOT NULL AND login_id IN ('hr', 'payroll', 'head', 'emp')
                """, String.class)).as(log).containsExactlyInAnyOrder("hr", "payroll", "head", "emp");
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
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM approval_template_step s
                JOIN approval_template t ON t.enter_cd = s.enter_cd AND t.template_id = s.template_id
                JOIN employee e ON e.enter_cd = s.enter_cd AND TO_CHAR(e.emp_id) = s.approver_ref
                WHERE s.enter_cd = 'C001' AND t.request_type = 'DEMO_TEST' AND e.emp_name = '박지훈'
                """, Integer.class)).as(log).isOne();
        assertThat(jdbc.queryForList("""
                SELECT (CAST(p.punched_at AS DATE) - p.work_date) * 1440
                       - CASE p.punch_type WHEN 'IN' THEN w.work_start_min ELSE w.work_end_min END
                FROM employee e JOIN emp_work_pattern a ON a.enter_cd = e.enter_cd AND a.emp_id = e.emp_id
                JOIN work_pattern w ON w.enter_cd = a.enter_cd AND w.pattern_id = a.pattern_id
                JOIN attendance_punch p ON p.enter_cd = e.enter_cd AND p.emp_id = e.emp_id
                WHERE e.enter_cd = 'C001' AND e.emp_name = '고은지' AND w.weekly_contract_minutes = 1200
                  AND w.daily_contract_minutes = 240
                """, Integer.class)).as(log).isNotEmpty().containsOnly(0);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_account WHERE enter_cd = 'C001'",
                Integer.class)).as(log).isGreaterThanOrEqualTo(24);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pay_item WHERE enter_cd = 'C001'"
                + " AND item_code IN ('MEAL_ALLOW', 'CAR_ALLOW')", Integer.class)).as(log).isEqualTo(2);
    }
}
