package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.form.FormPayrollLink;
import com.glassehr.form.FormStore;
import com.glassehr.tenant.ModulePolicies;
import com.glassehr.tenant.SensitivePurges;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 민감정보 삭제 배치(#432) DB 확인. 실행 조건: {@code ORACLE_IT=true}.
 * 고객사 갑·을 모두 급여 모듈을 3월 1일에 끔(마지막 켜진 날 2월 28일), 읽기 전용 10일 → 마지막 날 3월 10일, 지우는 날 3월 11일.
 * 갑만 정책 '삭제'. 다른 고객사(을)의 계좌와 갑의 임금 이력은 늘 그대로여야 한다. 가짜 고객사·가짜 값만 쓴다.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class SensitivePurgeJobOracleTest {

    private static final String PAYROLL = TenantModules.PAYROLL;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate tx;

    @Autowired
    private SensitivePurgeJob job;

    @Autowired
    private ModulePolicies policies;

    @Autowired
    private SensitivePurges purges;

    @Autowired
    private FormStore forms;

    private String tenantA;
    private String tenantB;
    private String enterA;
    private String enterB;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        tenantA = "YA" + suffix;
        tenantB = "YB" + suffix;
        enterA = "WA" + suffix;
        enterB = "WB" + suffix;
        insertTenant(tenantA, enterA, "갑");
        insertTenant(tenantB, enterB, "을");
        policies.setTenant(tenantA, PAYROLL, ModulePolicies.READONLY_DAYS, "10", "it-ops");
        policies.setTenant(tenantB, PAYROLL, ModulePolicies.READONLY_DAYS, "10", "it-ops");
        policies.setTenant(tenantA, PAYROLL, ModulePolicies.SENSITIVE_AFTER_READONLY, ModulePolicies.DELETE, "it-ops");
        policies.setTenant(tenantB, PAYROLL, ModulePolicies.SENSITIVE_AFTER_READONLY, ModulePolicies.KEEP, "it-ops");
    }

    /** 고객사·법인·사업장·사원·임금 이력·지급 계좌(모두 가짜 값). 급여 모듈은 3월 1일에 바로 끔. */
    private void insertTenant(String tenant, String enter, String mark) {
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, ?, ?, 'ACTIVE')",
                tenant, "IT 민감정보 고객사 " + mark + "(예시)", "it-sp-" + tenant.toLowerCase());
        for (String m : TenantModules.ALL) {
            boolean payroll = PAYROLL.equals(m);
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at, disabled_on)"
                    + " VALUES (?, ?, ?, DATE '2026-01-01', ?)", tenant, m, payroll ? "N" : "Y",
                    payroll ? java.sql.Date.valueOf("2026-03-01") : null);
        }
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, ?, ?, 'Y', 0, ?)", enter, "IT 민감정보 법인 " + mark + "(예시)",
                "96" + String.format("%08d", (long) (Math.random() * 100_000_000L)), tenant);
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', ?)", enter, mark + " 본사(예시)");
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, 'S01-1903-902', 'S01', ?, 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", enter,
                "예시사원" + mark);
        long emp = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, enter);
        jdbc.update("INSERT INTO pay_emp_wage (enter_cd, emp_id, wage_type, amount, effective_from, created_by)"
                + " VALUES (?, ?, 'MONTHLY', 1, DATE '2026-01-01', 'it')", enter, emp);
        jdbc.update("INSERT INTO pay_emp_account (enter_cd, emp_id, bank_code, account_no_enc, key_version,"
                + " account_no_masked, holder_name, effective_from, created_by) VALUES (?, ?, 'IT_BANK',"
                + " HEXTORAW('00112233445566778899AABBCCDDEEFF00112233445566778899'), 1, '****0000', 'IT 예금주',"
                + " DATE '2026-01-01', 'it')", enter, emp);
    }

    @AfterEach
    void tearDown() {
        for (String[] te : List.of(new String[] {tenantA, enterA}, new String[] {tenantB, enterB})) {
            jdbc.update("DELETE FROM pay_emp_account WHERE enter_cd = ?", te[1]);
            jdbc.update("DELETE FROM pay_emp_wage WHERE enter_cd = ?", te[1]);
            jdbc.update("DELETE FROM employee WHERE enter_cd = ?", te[1]);
            jdbc.update("DELETE FROM biz_site WHERE enter_cd = ?", te[1]);
            jdbc.update("DELETE FROM enter_company WHERE enter_cd = ?", te[1]);
            jdbc.update("DELETE FROM sensitive_purge WHERE tenant_id = ?", te[0]);
            jdbc.update("DELETE FROM tenant_module_policy WHERE tenant_id = ?", te[0]);
            jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ?", te[0]);
            jdbc.update("DELETE FROM ops_audit_log WHERE tenant_id = ?", te[0]);
            jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", te[0]);
        }
    }

    private static LocalDate d(int day) {
        return LocalDate.of(2026, 3, day);
    }

    /** 두 고객사만 그날 배치(다른 테스트 고객사에 영향 없게 run 대신 고객사별 process). */
    private void go(LocalDate day) {
        tx.execute(s -> job.process(tenantA, day));
        tx.execute(s -> job.process(tenantB, day));
    }

    private int accounts(String enter) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_account WHERE enter_cd = ?", Integer.class, enter);
    }

    private int wages(String enter) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_wage WHERE enter_cd = ?", Integer.class, enter);
    }

    private List<String> audits(String tenant) {
        return jdbc.queryForList("SELECT action_code || ':' || detail FROM ops_audit_log WHERE tenant_id = ?"
                + " AND action_code LIKE 'SENSITIVE_PURGE%' ORDER BY log_id", String.class, tenant);
    }

    private String status(String tenant) {
        List<String> s = jdbc.queryForList("SELECT status FROM sensitive_purge WHERE tenant_id = ? AND module_id = ?",
                String.class, tenant, PAYROLL);
        return s.isEmpty() ? null : s.get(0);
    }

    private void assertOtherTenantUntouched() {
        assertThat(accounts(enterB)).isEqualTo(1);
        assertThat(wages(enterB)).isEqualTo(1);
        assertThat(status(tenantB)).isNull();
        assertThat(audits(tenantB)).isEmpty();
    }

    @Test
    void 신청서_이력은_남기고_계좌_암호문과_키_버전을_함께_지운다() {
        tx.executeWithoutResult(status -> {
            status.setRollbackOnly();
            var now = d(1).atStartOfDay();
            long emp = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, enterA);
            long form = forms.insertForm(enterA, "BANK", "예시 계좌 변경", null, null, "it", now);
            long version = forms.insertVersion(enterA, form, 1, "[]", FormPayrollLink.ACCOUNT, null, d(1), "it", now);
            long id = forms.insertRequest(enterA, form, version, emp, "예시 계좌 변경", "{}", now);
            assertThat(jdbc.update("UPDATE form_request SET account_no_enc = HEXTORAW('00112233'),"
                    + " account_key_version = 1 WHERE enter_cd = ? AND request_id = ?", enterA, id)).isOne();

            job.process(tenantA, d(4));
            job.process(tenantA, d(11));

            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM form_request WHERE enter_cd = ? AND request_id = ?"
                    + " AND account_no_enc IS NULL AND account_key_version IS NULL", Integer.class, enterA, id)).isOne();
            assertThat(audits(tenantA)).last().asString().contains("PAY_ACCOUNT=2");
        });
    }

    @Test
    void 삭제_정책이면_7일_안내_뒤_지우는_날에_계좌만_지우고_다시_돌아도_그대로다() {
        go(d(3));
        assertThat(status(tenantA)).isNull();
        go(d(4));
        assertThat(status(tenantA)).isEqualTo(SensitivePurges.NOTICED);
        assertThat(purges.noticed(tenantA)).isEqualTo(Map.of(PAYROLL, d(11)));
        assertThat(purges.noticed(tenantB)).isEmpty();
        go(d(10));
        assertThat(accounts(enterA)).isEqualTo(1);

        go(d(11));
        assertThat(accounts(enterA)).isZero();
        assertThat(wages(enterA)).isEqualTo(1); // 임금 이력(보존 대상)은 지우지 않는다
        assertThat(status(tenantA)).isEqualTo(SensitivePurges.PURGED);
        Map<String, Object> row = jdbc.queryForMap("SELECT policy_set_by, counts, done_at FROM sensitive_purge"
                + " WHERE tenant_id = ?", tenantA);
        assertThat(row.get("POLICY_SET_BY")).isEqualTo("it-ops");
        assertThat(row.get("COUNTS")).isEqualTo("PAY_ACCOUNT=1");
        assertThat(row.get("DONE_AT")).isNotNull();
        assertThat(purges.noticed(tenantA)).isEmpty();

        List<String> before = audits(tenantA);
        assertThat(before).hasSize(2);
        assertThat(before.get(1)).startsWith("SENSITIVE_PURGE:").contains("it-ops", "PAY_ACCOUNT=1")
                .doesNotContain("****0000", "IT 예금주");
        // 재실행: 같은 날·다음 날 모두 할 일 없음
        go(d(11));
        go(d(12));
        assertThat(audits(tenantA)).isEqualTo(before);
        assertOtherTenantUntouched();
    }

    @Test
    void 유지_정책이면_기간이_끝나도_아무것도_하지_않는다() {
        go(d(4));
        go(d(11));
        go(d(30));
        assertOtherTenantUntouched();
    }

    @Test
    void 안내_중_재구독하면_지우지_않는다() {
        go(d(4));
        jdbc.update("UPDATE tenant_module SET enabled = 'Y', disabled_on = NULL WHERE tenant_id = ? AND module_id = ?",
                tenantA, PAYROLL);
        go(d(11));
        assertThat(accounts(enterA)).isEqualTo(1);
        assertThat(status(tenantA)).isEqualTo(SensitivePurges.CANCELLED);
        assertThat(audits(tenantA)).last().asString().startsWith("SENSITIVE_PURGE_CANCEL:");
        go(d(20));
        assertThat(accounts(enterA)).isEqualTo(1);
        assertOtherTenantUntouched();
    }

    @Test
    void 지우기_직전_정책이_유지로_바뀌면_지우지_않고_다시_삭제가_되면_안내_7일을_새로_거친다() {
        go(d(4));
        policies.setTenant(tenantA, PAYROLL, ModulePolicies.SENSITIVE_AFTER_READONLY, ModulePolicies.KEEP, "it-ops2");
        go(d(11));
        assertThat(accounts(enterA)).isEqualTo(1);
        assertThat(status(tenantA)).isEqualTo(SensitivePurges.CANCELLED);

        policies.setTenant(tenantA, PAYROLL, ModulePolicies.SENSITIVE_AFTER_READONLY, ModulePolicies.DELETE, "it-ops3");
        go(d(12));
        assertThat(purges.noticed(tenantA)).isEqualTo(Map.of(PAYROLL, d(19)));
        go(d(18));
        assertThat(accounts(enterA)).isEqualTo(1);
        go(d(19));
        assertThat(accounts(enterA)).isZero();
        assertThat(jdbc.queryForObject("SELECT policy_set_by FROM sensitive_purge WHERE tenant_id = ?", String.class,
                tenantA)).isEqualTo("it-ops3");
        assertOtherTenantUntouched();
    }

    @Test
    void 기간이_끝난_뒤_삭제로_바꾼_고객사도_안내_7일을_거친다() {
        policies.setTenant(tenantA, PAYROLL, ModulePolicies.SENSITIVE_AFTER_READONLY, ModulePolicies.KEEP, "it-ops");
        go(d(20));
        assertThat(status(tenantA)).isNull();
        policies.setTenant(tenantA, PAYROLL, ModulePolicies.SENSITIVE_AFTER_READONLY, ModulePolicies.DELETE, "it-ops");
        go(d(20));
        assertThat(purges.noticed(tenantA)).isEqualTo(Map.of(PAYROLL, d(27)));
        go(d(26));
        assertThat(accounts(enterA)).isEqualTo(1);
        go(d(27));
        assertThat(accounts(enterA)).isZero();
        assertOtherTenantUntouched();
    }
}
