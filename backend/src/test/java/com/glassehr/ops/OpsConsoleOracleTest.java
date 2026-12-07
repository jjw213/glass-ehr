package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.LoginService;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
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
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 운영자 계정·콘솔(#176) Oracle 통합 테스트. 실행 조건: {@code ORACLE_IT=true}.
 * 운영자/고객사 세션이 서로의 API 에 접근하면 401, TOTP 없이 로그인 불가, 감사 기록이 남는지 본다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class OpsConsoleOracleTest {

    private static final String COOKIE = "GHR_SESSION";
    private static final String OPS_PW = "it-only-ops-pass-1";
    private static final String PW = "it-only-pass-1";
    private static final String A = "C001";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private OpsAccountService accounts;

    private String opsId;
    private String secret;
    private String custId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        opsId = "it-ops-" + suffix;
        custId = "it-opsc-" + suffix;
        secret = accounts.create(opsId, OPS_PW).totpSecret();
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at) "
                + "VALUES (?, ?, 'Y', ?, SYSTIMESTAMP)", A, custId, LoginService.hash(PW));
        jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, 'ADMIN')", A, custId);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME IN (?, ?)", "ops:" + opsId, A + ":" + custId);
        jdbc.update("DELETE FROM ops_audit_log WHERE ops_login_id = ?", opsId);
        jdbc.update("DELETE FROM ops_account WHERE login_id = ?", opsId);
        jdbc.update("DELETE FROM login_access_log WHERE login_id = ?", custId);
        jdbc.update("DELETE FROM privacy_access_log WHERE accessor_id = ?", custId);
        jdbc.update("DELETE FROM app_user_role WHERE login_id = ?", custId);
        jdbc.update("DELETE FROM app_user WHERE login_id = ?", custId);
    }

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder b) {
        return b.header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    private static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private String codeAt(int offset) {
        return Totp.code(secret, Totp.stepOf(System.currentTimeMillis()) + offset);
    }

    private ResultActions opsLogin(String password, String code) throws Exception {
        String totp = code == null ? "" : ",\"totpCode\":\"" + code + "\"";
        return mvc.perform(csrf(post("/api/ops/auth/login")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + opsId + "\",\"password\":\"" + password + "\"" + totp + "}"));
    }

    private Cookie opsSession() throws Exception {
        Cookie c = opsLogin(OPS_PW, codeAt(0)).andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(c).isNotNull();
        return c;
    }

    private Cookie customerSession() throws Exception {
        String slug = jdbc.queryForObject("SELECT slug FROM tenant WHERE tenant_id = 'T001'", String.class);
        Cookie pre = mvc.perform(csrf(post("/api/auth/tenant")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + slug + "\"}")).andExpect(status().isOk()).andReturn().getResponse()
                .getCookie(COOKIE);
        Cookie c = mvc.perform(csrf(post("/api/auth/login")).cookie(pre).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + A + "\",\"loginId\":\"" + custId + "\",\"password\":\"" + PW + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(c).isNotNull();
        return c;
    }

    private int audits(String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM ops_audit_log WHERE ops_login_id = ? AND action_code = ?",
                Integer.class, opsId, action);
        return n == null ? 0 : n;
    }

    @Test
    void TOTP_없이는_로그인할_수_없고_실패도_감사_기록에_남는다() throws Exception {
        opsLogin(OPS_PW, null).andExpect(status().isBadRequest());
        assertThat(opsLogin(OPS_PW, "000000").andExpect(status().isUnauthorized()).andReturn().getResponse()
                .getCookie(COOKIE)).isNull();
        opsLogin("wrong-password-xx", codeAt(0)).andExpect(status().isUnauthorized());
        assertThat(audits("LOGIN_FAIL")).isEqualTo(2);
        assertThat(audits("ACCOUNT_CREATE")).isEqualTo(1);

        // 비밀번호 + TOTP 가 맞으면 로그인. 같은 코드는 다시 쓸 수 없다.
        String code = codeAt(0);
        opsLogin(OPS_PW, code).andExpect(status().isOk()).andExpect(jsonPath("$.loginId").value(opsId));
        opsLogin(OPS_PW, code).andExpect(status().isUnauthorized());
        assertThat(audits("LOGIN_SUCCESS")).isEqualTo(1);
    }

    @Test
    void 연속으로_실패하면_잠긴다() throws Exception {
        for (int i = 0; i < 4; i++) {
            opsLogin(OPS_PW, "000000").andExpect(status().isUnauthorized());
        }
        opsLogin(OPS_PW, "000000").andExpect(status().isLocked());
        opsLogin(OPS_PW, codeAt(0)).andExpect(status().isLocked());
    }

    @Test
    void 운영자_세션은_고객사_목록과_감사_기록을_보고_조회도_감사_기록에_남는다() throws Exception {
        Cookie ops = opsSession();
        mvc.perform(get("/api/ops/auth/me").cookie(ops)).andExpect(status().isOk())
                .andExpect(jsonPath("$.loginId").value(opsId));
        String tenants = body(mvc.perform(get("/api/ops/tenants").cookie(ops)).andExpect(status().isOk()));
        assertThat(tenants).contains("\"tenantId\":\"T001\"").contains("\"enterCount\"").contains("\"employeeCount\"")
                .contains("\"status\"").contains("\"trialEndsAt\"");
        assertThat(audits("TENANT_LIST_VIEW")).isEqualTo(1);
        String logs = body(mvc.perform(get("/api/ops/audit-logs").cookie(ops)).andExpect(status().isOk()));
        assertThat(logs).contains(opsId).contains("TENANT_LIST_VIEW").contains("LOGIN_SUCCESS");
        assertThat(audits("AUDIT_LOG_VIEW")).isEqualTo(1);

        mvc.perform(csrf(post("/api/ops/auth/logout")).cookie(ops)).andExpect(status().isNoContent());
        assertThat(audits("LOGOUT")).isEqualTo(1);
        mvc.perform(get("/api/ops/tenants").cookie(ops)).andExpect(status().isUnauthorized());
    }

    @Test
    void 운영자_세션으로_고객사_업무_API를_부르면_401() throws Exception {
        Cookie ops = opsSession();
        mvc.perform(get("/api/auth/me").cookie(ops)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/employees").cookie(ops)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/enter-settings").cookie(ops)).andExpect(status().isUnauthorized());
    }

    @Test
    void 고객사_세션으로_운영자_API를_부르면_401() throws Exception {
        Cookie customer = customerSession();
        mvc.perform(get("/api/auth/me").cookie(customer)).andExpect(status().isOk());
        String res = body(mvc.perform(get("/api/ops/tenants").cookie(customer)).andExpect(status().isUnauthorized()));
        assertThat(res).doesNotContain("T001");
        mvc.perform(get("/api/ops/audit-logs").cookie(customer)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/ops/auth/me").cookie(customer)).andExpect(status().isUnauthorized());
        // 고객사 세션으로 운영자 로그아웃을 불러도 고객사 세션은 끊기지 않는다.
        mvc.perform(csrf(post("/api/ops/auth/logout")).cookie(customer)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").cookie(customer)).andExpect(status().isOk());
    }
}
