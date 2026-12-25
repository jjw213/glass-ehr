package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.LoginService;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 모듈 해지 예약(#429) Oracle 통합 테스트. 실행 조건: {@code ORACLE_IT=true}.
 * 급여만·근태만·둘 다 예약, 진행 중 작업 경고(409)와 알고 진행, 예약 취소, 필수 모듈 거부, 다른 고객사 격리,
 * 고객사 관리자 안내(/api/auth/me moduleEndings)를 본다. 가짜 고객사·법인만 쓴다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class OpsModuleTerminationOracleTest {

    private static final String COOKIE = "GHR_SESSION";
    private static final String OPS_PW = "it-only-ops-pass-1";
    private static final String PW = "it-only-pass-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private OpsAccountService accounts;

    private String opsId;
    private String secret;
    private String tenant;
    private String slug;
    private String enter;
    private String userId;
    private String endsAt;
    private String otherTenant;
    private String otherEnter;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        opsId = "it-opsm-" + suffix.toLowerCase();
        secret = accounts.create(opsId, OPS_PW).totpSecret();
        tenant = "IM" + suffix;
        slug = "it-opsm-" + suffix.toLowerCase();
        enter = "ZM" + suffix;
        otherTenant = "IN" + suffix;
        otherEnter = "ZN" + suffix;
        userId = "it-opsmu-" + suffix.toLowerCase();
        endsAt = LocalDate.now(ZoneId.of("Asia/Seoul")).plusDays(20).toString();
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, ?, ?, 'ACTIVE')",
                tenant, "IT 해지 예약 고객사 " + suffix + "(예시)", slug);
        com.glassehr.auth.TenantRoleService.copyDefaults(jdbc, tenant);
        for (String m : TenantModules.ALL) {
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at)"
                    + " VALUES (?, ?, 'Y', DATE '2026-01-01')", tenant, m);
        }
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, ?, ?, 'Y', 0, ?)", enter, "IT 해지 예약 법인 " + suffix + "(예시)",
                "95" + String.format("%08d", (long) (Math.random() * 100_000_000L)), tenant);
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at) "
                + "VALUES (?, ?, 'Y', ?, SYSTIMESTAMP)", enter, userId, LoginService.hash(PW));
        jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, 'ADMIN')", enter, userId);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME IN (?, ?)", "ops:" + opsId, enter + ":" + userId);
        jdbc.update("DELETE FROM ops_audit_log WHERE ops_login_id = ?", opsId);
        jdbc.update("DELETE FROM ops_account WHERE login_id = ?", opsId);
        jdbc.update("DELETE FROM privacy_access_log WHERE accessor_id = ? OR enter_cd = ?", userId, enter);
        jdbc.update("DELETE FROM login_access_log WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM pay_run WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM work_period WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM attendance_daily_summary WHERE enter_cd IN (?, ?)", enter, otherEnter);
        jdbc.update("DELETE FROM employee WHERE enter_cd IN (?, ?)", enter, otherEnter);
        jdbc.update("DELETE FROM biz_site WHERE enter_cd IN (?, ?)", enter, otherEnter);
        jdbc.update("DELETE FROM enter_company WHERE enter_cd = ?", otherEnter);
        jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ?", otherTenant);
        jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", otherTenant);
        jdbc.update("DELETE FROM app_user_role WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM app_user WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM enter_company WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM tenant_module_policy WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_role WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", tenant);
    }

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder b) {
        return b.header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    private Cookie opsSession() throws Exception {
        String code = Totp.code(secret, Totp.stepOf(System.currentTimeMillis()));
        Cookie c = mvc.perform(csrf(post("/api/ops/auth/login")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + opsId + "\",\"password\":\"" + OPS_PW + "\",\"totpCode\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(c).isNotNull();
        return c;
    }

    private Cookie customerSession() throws Exception {
        Cookie pre = mvc.perform(csrf(post("/api/auth/tenant")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + slug + "\"}")).andExpect(status().isOk()).andReturn().getResponse()
                .getCookie(COOKIE);
        return mvc.perform(csrf(post("/api/auth/login")).cookie(pre).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + enter + "\",\"loginId\":\"" + userId + "\",\"password\":\"" + PW + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
    }

    private ResultActions schedule(Cookie ops, String module, String json) throws Exception {
        return mvc.perform(csrf(put("/api/ops/tenants/" + tenant + "/modules/" + module + "/termination")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions cancel(Cookie ops, String module, String json) throws Exception {
        return mvc.perform(csrf(post("/api/ops/tenants/" + tenant + "/modules/" + module + "/termination/cancel"))
                .cookie(ops).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private String endsAtOf(String module) {
        return jdbc.queryForObject("SELECT TO_CHAR(ends_at, 'YYYY-MM-DD') FROM tenant_module WHERE tenant_id = ?"
                + " AND module_id = ?", String.class, tenant, module);
    }

    private void insertOpenPayRun() {
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, stage, created_by)"
                + " VALUES (?, '190301', 1, 'BONUS', 'IT 상여(예시)', DATE '1903-01-25', 'CALCULATED', 'it')", enter);
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, stage, created_by)"
                + " VALUES (?, '190301', 2, 'BONUS', 'IT 상여 지급(예시)', DATE '1903-01-25', 'PAID', 'it')", enter);
    }

    private void insertOpenAttendanceMonth() {
        jdbc.update("INSERT INTO work_period (enter_cd, period_kind, period_month, stage, updated_by)"
                + " VALUES (?, 'ATTENDANCE_MONTH', '190301', 'REVIEW', 'it')", enter);
        jdbc.update("INSERT INTO work_period (enter_cd, period_kind, period_month, stage, updated_by)"
                + " VALUES (?, 'ATTENDANCE_MONTH', '190302', 'CLOSED', 'it')", enter);
    }

    @Test
    void 급여만_예약하면_진행_중_차수를_경고하고_알고_진행하면_종료일이_정해진다() throws Exception {
        insertOpenPayRun();
        Cookie ops = opsSession();

        mvc.perform(get("/api/ops/tenants/" + tenant + "/modules/payroll/termination").cookie(ops))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pendingTotal").value(1))
                .andExpect(jsonPath("$.pending[0].key").value("PAYROLL_OPEN_RUNS"))
                .andExpect(jsonPath("$.endsAt").doesNotExist());

        // 사유 없으면 400, 진행 중 작업을 확인하지 않으면 409(건수만).
        schedule(ops, "payroll", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\" \"}").andExpect(status().isBadRequest());
        schedule(ops, "payroll", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"급여 해지 요청\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.pending[0].count").value(1));
        assertThat(endsAtOf("payroll")).isNull();
        // 과거 종료일은 거부.
        schedule(ops, "payroll", "{\"endsAt\":\"2000-01-01\",\"reason\":\"급여 해지 요청\",\"acknowledged\":true}")
                .andExpect(status().isBadRequest());

        schedule(ops, "payroll", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"급여 해지 요청\",\"acknowledged\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.endsAt").value(endsAt));
        assertThat(endsAtOf("payroll")).isEqualTo(endsAt);
        assertThat(endsAtOf("attendance")).isNull();
        assertThat(jdbc.queryForObject("SELECT detail FROM ops_audit_log WHERE ops_login_id = ? AND tenant_id = ?"
                + " AND action_code = 'TENANT_MODULE_CHANGE'", String.class, opsId, tenant))
                .isEqualTo("payroll 해지 예약 " + endsAt + " (진행 중 1건 알고 진행): 급여 해지 요청");

        // 종료일 전에는 계속 켜져 있고, 고객사 관리자에게 종료 예정일·남은 할 일이 보인다.
        Cookie customer = customerSession();
        mvc.perform(get("/api/auth/me").cookie(customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(Matchers.hasItem(TenantModules.PAYROLL)))
                .andExpect(jsonPath("$.moduleEndings.length()").value(1))
                .andExpect(jsonPath("$.moduleEndings[0].moduleId").value(TenantModules.PAYROLL))
                .andExpect(jsonPath("$.moduleEndings[0].endsAt").value(endsAt))
                .andExpect(jsonPath("$.moduleEndings[0].pending[0].count").value(1));
    }

    @Test
    void 근태만_예약하면_마감_안_된_월을_센다() throws Exception {
        insertOpenAttendanceMonth();
        Cookie ops = opsSession();
        mvc.perform(get("/api/ops/tenants/" + tenant + "/modules/attendance/termination").cookie(ops))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pending[0].key").value("ATTENDANCE_OPEN_MONTHS"))
                .andExpect(jsonPath("$.pending[0].count").value(1));
        schedule(ops, "attendance", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"근태 해지\",\"acknowledged\":true}")
                .andExpect(status().isOk());
        assertThat(endsAtOf("attendance")).isEqualTo(endsAt);
        assertThat(endsAtOf("payroll")).isNull();
    }

    @Test
    void 급여와_근태를_함께_예약하고_종료일을_바꾸고_취소한다() throws Exception {
        Cookie ops = opsSession();
        // 진행 중 작업이 없으면 확인 없이 예약된다.
        schedule(ops, "payroll", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"전체 해지\"}").andExpect(status().isOk());
        schedule(ops, "attendance", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"전체 해지\"}").andExpect(status().isOk());
        assertThat(endsAtOf("payroll")).isEqualTo(endsAt);
        assertThat(endsAtOf("attendance")).isEqualTo(endsAt);

        String later = LocalDate.parse(endsAt).plusDays(10).toString();
        schedule(ops, "payroll", "{\"endsAt\":\"" + later + "\",\"reason\":\"종료일 연장\"}").andExpect(status().isOk());
        assertThat(endsAtOf("payroll")).isEqualTo(later);

        // 취소: 사유 필수, 취소하면 종료일이 비고 다시 취소하면 400.
        cancel(ops, "attendance", "{\"reason\":\"\"}").andExpect(status().isBadRequest());
        cancel(ops, "attendance", "{\"reason\":\"계속 쓰기로 함\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.endsAt").doesNotExist());
        assertThat(endsAtOf("attendance")).isNull();
        cancel(ops, "attendance", "{\"reason\":\"다시\"}").andExpect(status().isBadRequest());
        assertThat(endsAtOf("payroll")).isEqualTo(later);

        // 종료일이 지난 모듈은 바꾸거나 취소할 수 없다(종료일 전까지).
        jdbc.update("UPDATE tenant_module SET ends_at = DATE '2026-06-30' WHERE tenant_id = ? AND module_id = 'payroll'",
                tenant);
        cancel(ops, "payroll", "{\"reason\":\"늦은 취소\"}").andExpect(status().isBadRequest());
        schedule(ops, "payroll", "{\"endsAt\":\"" + later + "\",\"reason\":\"늦은 변경\"}").andExpect(status().isBadRequest());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ops_audit_log WHERE ops_login_id = ? AND tenant_id = ?"
                + " AND action_code = 'TENANT_MODULE_CHANGE'", Integer.class, opsId, tenant)).isEqualTo(4);
    }

    @Test
    void 필수_모듈은_해지_예약할_수_없고_없는_고객사는_404다() throws Exception {
        Cookie ops = opsSession();
        for (String m : TenantModules.REQUIRED) {
            schedule(ops, m, "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"해지\",\"acknowledged\":true}")
                    .andExpect(status().isBadRequest());
            mvc.perform(get("/api/ops/tenants/" + tenant + "/modules/" + m + "/termination").cookie(ops))
                    .andExpect(status().isBadRequest());
        }
        assertThat(endsAtOf(TenantModules.HR)).isNull();
        schedule(ops, "nope", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"해지\"}").andExpect(status().isNotFound());
        mvc.perform(csrf(put("/api/ops/tenants/NOPE999/modules/payroll/termination")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"endsAt\":\"" + endsAt + "\",\"reason\":\"x\"}"))
                .andExpect(status().isNotFound());
        // 꺼진 모듈은 예약할 수 없다.
        jdbc.update("UPDATE tenant_module SET enabled = 'N' WHERE tenant_id = ? AND module_id = 'approval'", tenant);
        schedule(ops, "approval", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"해지\"}").andExpect(status().isBadRequest());
    }

    @Test
    void 다른_고객사의_모듈과_진행_중_작업은_섞이지_않는다() throws Exception {
        insertOpenPayRun();
        Cookie ops = opsSession();
        String before = jdbc.queryForObject("SELECT NVL(TO_CHAR(ends_at, 'YYYY-MM-DD'), '-') FROM tenant_module"
                + " WHERE tenant_id = 'T001' AND module_id = 'payroll'", String.class);
        schedule(ops, "payroll", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"해지\",\"acknowledged\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.pendingTotal").value(1));
        assertThat(jdbc.queryForObject("SELECT NVL(TO_CHAR(ends_at, 'YYYY-MM-DD'), '-') FROM tenant_module"
                + " WHERE tenant_id = 'T001' AND module_id = 'payroll'", String.class)).isEqualTo(before);
        // T001 은 이 고객사의 진행 중 차수를 세지 않는다(데모 시드 차수와 상관없이 이 고객사 건수는 1).
        Long t001 = jdbc.queryForObject("SELECT COUNT(*) FROM pay_run r JOIN enter_company c ON c.enter_cd = r.enter_cd"
                + " WHERE c.tenant_id = 'T001' AND r.stage <> 'PAID'", Long.class);
        mvc.perform(get("/api/ops/tenants/T001/modules/payroll/termination").cookie(ops)).andExpect(status().isOk())
                .andExpect(jsonPath("$.pendingTotal").value(t001.intValue()));
    }

    private void insertEmployee(String enterCd, Long empId) {
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", enterCd);
        String cols = "enter_cd, emp_no, site_code, emp_name, gender, birth_date, address, job_description, hire_date,"
                + " employment_type_code";
        // V009 ck_employee_emp_no(S00-0000-000 형식)와 ck_employee_emp_no_site(앞 세 글자 = site_code)를 지킨다.
        String vals = "?, 'S01-1903-001', 'S01', '예시사원해지', 'M', DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험',"
                + " DATE '1903-01-01', 'REGULAR'";
        if (empId == null) {
            jdbc.update("INSERT INTO employee (" + cols + ") VALUES (" + vals + ")", enterCd);
        } else {
            jdbc.update("INSERT INTO employee (emp_id, " + cols + ") VALUES (?, " + vals + ")", empId, enterCd);
        }
    }

    @Test
    void 다른_고객사에_같은_사원_ID의_근태_집계가_있어도_이_고객사_월로_세지_않는다() throws Exception {
        // 이 고객사 법인 사원과 같은 emp_id 를 가진 다른 고객사 법인 사원의 근태 집계만 있다.
        insertEmployee(enter, null);
        Long empId = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, enter);
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, ?, ?, 'ACTIVE')",
                otherTenant, "IT 다른 고객사(예시)", "it-opsn-" + otherTenant.toLowerCase());
        jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at)"
                + " VALUES (?, ?, 'Y', DATE '2026-01-01')", otherTenant, TenantModules.ATTENDANCE);
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, ?, ?, 'Y', 0, ?)", otherEnter, "IT 다른 법인(예시)",
                "96" + String.format("%08d", (long) (Math.random() * 100_000_000L)), otherTenant);
        insertEmployee(otherEnter, empId);
        jdbc.update("""
                INSERT INTO attendance_daily_summary (enter_cd, emp_id, work_date, day_kind, contract_minutes,
                    break_minutes, worked_minutes, recognized_minutes, regular_minutes, extra_minutes,
                    overtime_minutes, night_minutes, holiday_minutes, holiday_excess_minutes, overtime_rate,
                    night_rate, holiday_rate, holiday_excess_rate, calculated_by, calculated_at)
                VALUES (?, ?, DATE '1903-03-02', 'WORKDAY', 480, 60, 540, 540, 480, 0, 60, 0, 0, 0,
                        0, 0, 0, 0, 'it', TIMESTAMP '1903-03-02 18:00:00')
                """, otherEnter, empId);

        Cookie ops = opsSession();
        mvc.perform(get("/api/ops/tenants/" + tenant + "/modules/attendance/termination").cookie(ops))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pending[0].key").value("ATTENDANCE_OPEN_MONTHS"))
                .andExpect(jsonPath("$.pending[0].count").value(0));
        mvc.perform(get("/api/ops/tenants/" + otherTenant + "/modules/attendance/termination").cookie(ops))
                .andExpect(status().isOk()).andExpect(jsonPath("$.pending[0].count").value(1));
        // 이 고객사는 진행 중 작업이 없으므로 확인 없이 예약된다(불필요한 409 없음).
        schedule(ops, "attendance", "{\"endsAt\":\"" + endsAt + "\",\"reason\":\"근태 해지\"}")
                .andExpect(status().isOk());
    }
}
