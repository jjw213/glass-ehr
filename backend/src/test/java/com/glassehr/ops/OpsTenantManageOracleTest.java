package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.LoginService;
import com.glassehr.auth.TenantUnavailableException;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.UUID;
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
 * 운영자 콘솔 고객사 관리(#177) Oracle 통합 테스트. 실행 조건: {@code ORACLE_IT=true}.
 * 시험용 고객사를 따로 만들어 상태 변경(정지 → 로그인 거부·남은 세션 끊김)·모듈 켜기/끄기·상세·감사 기록을 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class OpsTenantManageOracleTest {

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

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        opsId = "it-opst-" + suffix.toLowerCase();
        secret = accounts.create(opsId, OPS_PW).totpSecret();
        tenant = "IT" + suffix;
        slug = "it-opst-" + suffix.toLowerCase();
        enter = "ZT" + suffix;
        userId = "it-opstu-" + suffix.toLowerCase();
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, ?, ?, 'ACTIVE')",
                tenant, "IT 운영 고객사 " + suffix + "(예시)", slug);
        com.glassehr.auth.TenantRoleService.copyDefaults(jdbc, tenant);
        for (String m : TenantModules.ALL) {
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at)"
                    + " VALUES (?, ?, 'Y', DATE '2026-01-01')", tenant, m);
        }
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, ?, ?, 'Y', 0, ?)", enter, "IT 운영 법인 " + suffix + "(예시)",
                "93" + String.format("%08d", (long) (Math.random() * 100_000_000L)), tenant);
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
        jdbc.update("DELETE FROM app_user_role WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM app_user WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM enter_company WHERE enter_cd = ?", enter);
        jdbc.update("DELETE FROM tenant_module_gap WHERE tenant_id = ?", tenant);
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

    private ResultActions customerLogin() throws Exception {
        Cookie pre = mvc.perform(csrf(post("/api/auth/tenant")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + slug + "\"}")).andExpect(status().isOk()).andReturn().getResponse()
                .getCookie(COOKIE);
        return mvc.perform(csrf(post("/api/auth/login")).cookie(pre).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + enter + "\",\"loginId\":\"" + userId + "\",\"password\":\"" + PW + "\"}"));
    }

    private ResultActions putStatus(Cookie ops, String json) throws Exception {
        return mvc.perform(csrf(put("/api/ops/tenants/" + tenant + "/status")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions putModule(Cookie ops, String module, String json) throws Exception {
        return mvc.perform(csrf(put("/api/ops/tenants/" + tenant + "/modules/" + module)).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private String tenantStatus() {
        return jdbc.queryForObject("SELECT status FROM tenant WHERE tenant_id = ?", String.class, tenant);
    }

    private int audits(String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM ops_audit_log WHERE ops_login_id = ? AND tenant_id = ?"
                + " AND action_code = ?", Integer.class, opsId, tenant, action);
        return n == null ? 0 : n;
    }

    @Test
    void 정지하면_로그인이_거부되고_남은_세션도_끊기며_다시_계약하면_로그인된다() throws Exception {
        Cookie customer = customerLogin().andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        Cookie ops = opsSession();

        // 사유 없으면 거부, 상태 그대로.
        putStatus(ops, "{\"status\":\"SUSPENDED\",\"reason\":\" \"}").andExpect(status().isBadRequest());
        assertThat(tenantStatus()).isEqualTo("ACTIVE");

        putStatus(ops, "{\"status\":\"SUSPENDED\",\"reason\":\"요금 미납\"}").andExpect(status().isNoContent());
        assertThat(tenantStatus()).isEqualTo("SUSPENDED");
        assertThat(audits("TENANT_STATUS_CHANGE")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT detail FROM ops_audit_log WHERE ops_login_id = ? AND action_code"
                + " = 'TENANT_STATUS_CHANGE'", String.class, opsId)).isEqualTo("ACTIVE→SUSPENDED: 요금 미납");

        customerLogin().andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value(TenantUnavailableException.MESSAGE));
        mvc.perform(get("/api/auth/me").cookie(customer)).andExpect(status().isUnauthorized());

        putStatus(ops, "{\"status\":\"ACTIVE\",\"reason\":\"입금 확인\"}").andExpect(status().isNoContent());
        customerLogin().andExpect(status().isOk());
    }

    @Test
    void 해지로는_바꿀_수_없고_해지된_고객사도_되돌릴_수_없다() throws Exception {
        Cookie ops = opsSession();
        putStatus(ops, "{\"status\":\"TERMINATED\",\"reason\":\"해지 요청\"}").andExpect(status().isBadRequest());
        assertThat(tenantStatus()).isEqualTo("ACTIVE");

        jdbc.update("UPDATE tenant SET status = 'TERMINATED' WHERE tenant_id = ?", tenant);
        putStatus(ops, "{\"status\":\"ACTIVE\",\"reason\":\"재계약\"}").andExpect(status().isBadRequest());
        assertThat(tenantStatus()).isEqualTo("TERMINATED");
        assertThat(audits("TENANT_STATUS_CHANGE")).isZero();

        mvc.perform(csrf(put("/api/ops/tenants/NOPE999/status")).cookie(ops).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"ACTIVE\",\"reason\":\"x\"}")).andExpect(status().isNotFound());
    }

    @Test
    void 무료체험은_미래_종료_시각이_필요하다() throws Exception {
        Cookie ops = opsSession();
        putStatus(ops, "{\"status\":\"TRIAL\",\"reason\":\"체험\"}").andExpect(status().isBadRequest());
        putStatus(ops, "{\"status\":\"TRIAL\",\"reason\":\"체험\",\"trialEndsAt\":\"2000-01-01T00:00:00\"}")
                .andExpect(status().isBadRequest());
        String end = LocalDateTime.now().plusDays(14).withNano(0).toString();
        putStatus(ops, "{\"status\":\"TRIAL\",\"reason\":\"체험\",\"trialEndsAt\":\"" + end + "\"}")
                .andExpect(status().isNoContent());
        assertThat(tenantStatus()).isEqualTo("TRIAL");
        customerLogin().andExpect(status().isOk());
        // TRIAL 이 아니게 바꾸면 체험 종료 시각은 지운다.
        putStatus(ops, "{\"status\":\"ACTIVE\",\"reason\":\"계약\"}").andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ? AND trial_ends_at IS NULL",
                Integer.class, tenant)).isEqualTo(1);
    }

    @Test
    void 모듈을_끄면_그_고객사_API가_막히고_필수_모듈은_끌_수_없다() throws Exception {
        Cookie customer = customerLogin().andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        Cookie ops = opsSession();

        putModule(ops, "hr", "{\"enabled\":false}").andExpect(status().isBadRequest());
        putModule(ops, "hr", "{\"enabled\":true,\"endsAt\":\"2099-12-31\"}").andExpect(status().isBadRequest());
        putModule(ops, "nope", "{\"enabled\":false}").andExpect(status().isNotFound());
        putModule(ops, "payroll", "{\"enabled\":true,\"startedAt\":\"2026-02-01\",\"endsAt\":\"2026-01-01\"}")
                .andExpect(status().isBadRequest());

        putModule(ops, "attendance", "{\"enabled\":false}").andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        assertThat(audits("TENANT_MODULE_CHANGE")).isEqualTo(1);
        // 날짜 없이 끄면 기존 시작일은 그대로, 끈 날만 오늘(#428: 읽기 전용 기간이 사라지지 않게).
        assertThat(jdbc.queryForObject("SELECT TO_CHAR(started_at, 'YYYY-MM-DD') FROM tenant_module"
                + " WHERE tenant_id = ? AND module_id = 'attendance'", String.class, tenant)).isEqualTo("2026-01-01");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_module WHERE tenant_id = ?"
                + " AND module_id = 'attendance' AND disabled_on IS NOT NULL", Integer.class, tenant)).isEqualTo(1);
        mvc.perform(get("/api/auth/me").cookie(customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.hasItem("attendance"))));
        // 다른 고객사(T001) 모듈은 그대로.
        assertThat(jdbc.queryForObject("SELECT enabled FROM tenant_module WHERE tenant_id = 'T001'"
                + " AND module_id = 'attendance'", String.class)).isEqualTo("Y");

        // 다시 켜고 기간을 준다(끈 행은 지우지 않고 갱신).
        String today = LocalDate.now().toString();
        putModule(ops, "attendance", "{\"enabled\":true,\"startedAt\":\"" + today + "\",\"endsAt\":\"2099-12-31\"}")
                .andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(org.hamcrest.Matchers.hasItem("attendance")));
    }

    @Test
    void 끝난_근태를_다시_켜면_비어_있던_기간을_남긴다() throws Exception {
        // #430: 근태가 오늘-40일에 끝났다(종료일 지남). 시작일을 생략하고 다시 켜면 종료일 다음 날 ~ 어제가 빈 기간.
        Cookie ops = opsSession();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        LocalDate end = today.minusDays(40);
        jdbc.update("UPDATE tenant_module SET enabled = 'Y', started_at = ?, ends_at = ?, disabled_on = NULL"
                + " WHERE tenant_id = ? AND module_id = 'attendance'", java.sql.Date.valueOf(end.minusDays(100)),
                java.sql.Date.valueOf(end), tenant);
        putModule(ops, "attendance", "{\"enabled\":true}").andExpect(status().isOk());
        assertThat(jdbc.queryForList("SELECT TO_CHAR(off_from, 'YYYY-MM-DD') || '~' || TO_CHAR(off_to, 'YYYY-MM-DD')"
                + " FROM tenant_module_gap WHERE tenant_id = ? AND module_id = 'attendance'", String.class, tenant))
                .containsExactly(end.plusDays(1) + "~" + today.minusDays(1));
        // 이미 켜져 쓰는 중이면 다시 저장해도 빈 기간을 더 만들지 않는다.
        putModule(ops, "attendance", "{\"enabled\":true}").andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_module_gap WHERE tenant_id = ?", Integer.class,
                tenant)).isEqualTo(1);
    }

    @Test
    void 미래_시작일로_재구독한_뒤_시작일을_바꾸면_미리_남긴_빈_기간도_맞춘다() throws Exception {
        // #430 리뷰: 오늘-10일에 끝난 근태를 오늘+20일 시작으로 다시 켜면 빈 기간은 끝 다음 날 ~ 시작 전날.
        Cookie ops = opsSession();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        LocalDate end = today.minusDays(10);
        jdbc.update("UPDATE tenant_module SET enabled = 'Y', started_at = ?, ends_at = ?, disabled_on = NULL"
                + " WHERE tenant_id = ? AND module_id = 'attendance'", java.sql.Date.valueOf(end.minusDays(100)),
                java.sql.Date.valueOf(end), tenant);
        String gapSql = "SELECT TO_CHAR(off_from, 'YYYY-MM-DD') || '~' || TO_CHAR(off_to, 'YYYY-MM-DD')"
                + " FROM tenant_module_gap WHERE tenant_id = ? AND module_id = 'attendance'";
        putModule(ops, "attendance", "{\"enabled\":true,\"startedAt\":\"" + today.plusDays(20) + "\"}")
                .andExpect(status().isOk());
        assertThat(jdbc.queryForList(gapSql, String.class, tenant))
                .containsExactly(end.plusDays(1) + "~" + today.plusDays(19));
        // 시작일을 오늘로 앞당기면 빈 기간은 어제까지로 줄어든다(오늘부터의 출퇴근은 집계).
        putModule(ops, "attendance", "{\"enabled\":true,\"startedAt\":\"" + today + "\"}").andExpect(status().isOk());
        assertThat(jdbc.queryForList(gapSql, String.class, tenant))
                .containsExactly(end.plusDays(1) + "~" + today.minusDays(1));
    }

    @Test
    void 오늘_시작으로_재구독한_뒤_시작일을_미래로_미루면_빈_기간을_늘린다() throws Exception {
        // #430 리뷰: 오늘-10일에 끝난 근태를 오늘 시작으로 다시 켜면 빈 기간은 끝 다음 날 ~ 어제.
        Cookie ops = opsSession();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        LocalDate end = today.minusDays(10);
        jdbc.update("UPDATE tenant_module SET enabled = 'Y', started_at = ?, ends_at = ?, disabled_on = NULL"
                + " WHERE tenant_id = ? AND module_id = 'attendance'", java.sql.Date.valueOf(end.minusDays(100)),
                java.sql.Date.valueOf(end), tenant);
        String gapSql = "SELECT TO_CHAR(off_from, 'YYYY-MM-DD') || '~' || TO_CHAR(off_to, 'YYYY-MM-DD')"
                + " FROM tenant_module_gap WHERE tenant_id = ? AND module_id = 'attendance'";
        putModule(ops, "attendance", "{\"enabled\":true,\"startedAt\":\"" + today + "\"}").andExpect(status().isOk());
        assertThat(jdbc.queryForList(gapSql, String.class, tenant))
                .containsExactly(end.plusDays(1) + "~" + today.minusDays(1));
        // 같은 날 시작일을 오늘+20일로 미루면 새로 쓰지 않게 된 오늘 ~ 오늘+19일도 빈 기간에 들어간다.
        putModule(ops, "attendance", "{\"enabled\":true,\"startedAt\":\"" + today.plusDays(20) + "\"}")
                .andExpect(status().isOk());
        assertThat(jdbc.queryForList(gapSql, String.class, tenant))
                .containsExactly(end.plusDays(1) + "~" + today.plusDays(19));
        // 시작일을 생략하고 다시 저장해도(시작일 그대로) 빈 기간은 바뀌지 않는다.
        putModule(ops, "attendance", "{\"enabled\":true}").andExpect(status().isOk());
        assertThat(jdbc.queryForList(gapSql, String.class, tenant))
                .containsExactly(end.plusDays(1) + "~" + today.plusDays(19));
    }

    @Test
    void 과거_빈_기간_뒤_정상_사용_중에_시작일을_미루면_새로_빈_날만_따로_남긴다() throws Exception {
        // #430 리뷰: 옛 빈 기간(오늘-40 ~ 오늘-31) 뒤 오늘-30부터 쓰는 중에(같은 날 껐다 켠 경우 포함) 시작일을
        // 오늘+5로 미루면, 정상 사용한 오늘-30 ~ 어제는 빈 기간에 넣지 않고 오늘 ~ 오늘+4만 새로 남긴다.
        Cookie ops = opsSession();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Seoul"));
        jdbc.update("UPDATE tenant_module SET enabled = 'Y', started_at = ?, ends_at = NULL, disabled_on = NULL"
                + " WHERE tenant_id = ? AND module_id = 'attendance'", java.sql.Date.valueOf(today.minusDays(30)),
                tenant);
        jdbc.update("INSERT INTO tenant_module_gap (tenant_id, module_id, off_from, off_to)"
                + " VALUES (?, 'attendance', ?, ?)", tenant, java.sql.Date.valueOf(today.minusDays(40)),
                java.sql.Date.valueOf(today.minusDays(31)));
        String gapSql = "SELECT TO_CHAR(off_from, 'YYYY-MM-DD') || '~' || TO_CHAR(off_to, 'YYYY-MM-DD')"
                + " FROM tenant_module_gap WHERE tenant_id = ? AND module_id = 'attendance' ORDER BY off_from";
        putModule(ops, "attendance", "{\"enabled\":true,\"startedAt\":\"" + today.plusDays(5) + "\"}")
                .andExpect(status().isOk());
        assertThat(jdbc.queryForList(gapSql, String.class, tenant)).containsExactly(
                today.minusDays(40) + "~" + today.minusDays(31), today + "~" + today.plusDays(4));
    }

    @Test
    void 고객사_상세에_법인_사원_수_최근_로그인_모듈이_나오고_조회도_기록된다() throws Exception {
        customerLogin().andExpect(status().isOk());
        Cookie ops = opsSession();
        mvc.perform(get("/api/ops/tenants/" + tenant).cookie(ops)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(tenant))
                .andExpect(jsonPath("$.slug").value(slug))
                .andExpect(jsonPath("$.enters[0].enterCd").value(enter))
                .andExpect(jsonPath("$.employeeCount").value(0))
                .andExpect(jsonPath("$.lastLoginAt").isNotEmpty())
                .andExpect(jsonPath("$.modules.length()").value(TenantModules.ALL.size()))
                .andExpect(jsonPath("$.modules[?(@.moduleId == 'hr')].required").value(true));
        assertThat(audits("TENANT_DETAIL_VIEW")).isEqualTo(1);
        mvc.perform(get("/api/ops/tenants/NOPE999").cookie(ops)).andExpect(status().isNotFound());
    }
}
