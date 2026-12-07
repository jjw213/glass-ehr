package com.glassehr.sso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.LoginService;
import com.glassehr.auth.TenantRoleService;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.Cookie;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Map;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 가짜 OIDC 서버로 SSO 로그인 통합 테스트(#205 완료 기준). 실행 조건: {@code ORACLE_IT=true}.
 * 고객사 둘(A·B)을 새로 만들고 각 법인에 사원·계정을 둔다. A 의 그룹 관리자가 설정 API 로 SSO 를 켜고,
 * 회사 코드로 A 를 식별한 로그인 화면에서 시작 → 가짜 발급자 → 콜백으로 세션이 생기는지 본다.
 * 다른 고객사(B) 사원의 이메일·사번·법인으로는 연결되지 않아야 한다. 가짜 서버는 http 127.0.0.1 이라
 * {@code glassehr.sso.allow-insecure-urls=true}로 주소 검사를 끈다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "glassehr.tenant.multi-company-enabled=true",
        "glassehr.sso.allow-insecure-urls=true",
        "glassehr.rrn.enc-keys=1:AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
        "glassehr.rrn.current-key-version=1",
        "glassehr.rrn.hmac-key=CQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQk="})
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class SsoOracleTest {

    private static final String PW = "it-only-pass-1";
    private static final String COOKIE = "GHR_SESSION";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    private FakeOidcServer idp;
    private String tenantA;
    private String tenantB;
    private String entA;
    private String entB;
    private String adminA;
    private String userA;
    private String userB;

    @BeforeEach
    void setUp() throws Exception {
        idp = new FakeOidcServer();
        String s = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        tenantA = "SA" + s;
        tenantB = "SB" + s;
        entA = "QA" + s;
        entB = "QB" + s;
        adminA = "sso-adm-" + s.toLowerCase();
        userA = "sso-a-" + s.toLowerCase();
        userB = "sso-b-" + s.toLowerCase();
        insertTenant(tenantA, entA, s);
        insertTenant(tenantB, entB, s);
        long empA = insertEmployee(entA, "S01-1903-801", "kim@a.example");
        long empB = insertEmployee(entB, "S01-1903-802", "lee@b.example");
        insertUser(entA, adminA, null, "ADMIN", "GROUP_ADMIN");
        insertUser(entA, userA, empA);
        insertUser(entB, userB, empB);
    }

    private void insertTenant(String tenantId, String enterCd, String s) {
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, ?, ?, 'ACTIVE')",
                tenantId, "SSO 시험 고객사 " + tenantId + "(예시)", tenantId.toLowerCase());
        TenantRoleService.copyDefaults(jdbc, tenantId);
        for (String m : TenantModules.ALL) {
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at)"
                    + " VALUES (?, ?, 'Y', DATE '2026-01-01')", tenantId, m);
        }
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, ?, ?, 'Y', 0, ?)", enterCd, "SSO 시험 법인 " + enterCd + "(예시)",
                "93" + String.format("%08d", (long) (Math.random() * 100_000_000L)), tenantId);
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', '본사(예시)')", enterCd);
    }

    private long insertEmployee(String enterCd, String empNo, String email) {
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code, work_email) VALUES (?, ?, 'S01', '예시사원', 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR', ?)",
                enterCd, empNo, email);
        return jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_no = ?", Long.class,
                enterCd, empNo);
    }

    private void insertUser(String enterCd, String loginId, Long empId, String... roles) {
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at, emp_id)"
                + " VALUES (?, ?, 'Y', ?, SYSTIMESTAMP, ?)", enterCd, loginId, LoginService.hash(PW), empId);
        for (String r : roles) {
            jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, ?)", enterCd, loginId, r);
        }
    }

    @AfterEach
    void tearDown() {
        idp.close();
        jdbc.update("DELETE FROM tenant_sso_config WHERE tenant_id IN (?, ?)", tenantA, tenantB);
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME IN (?, ?, ?)", entA + ":" + adminA,
                entA + ":" + userA, entB + ":" + userB);
        jdbc.update("DELETE FROM privacy_access_log WHERE enter_cd IN (?, ?) OR accessor_enter_cd IN (?, ?)",
                entA, entB, entA, entB);
        jdbc.update("DELETE FROM login_access_log WHERE enter_cd IN (?, ?)", entA, entB);
        jdbc.update("DELETE FROM app_user_role WHERE enter_cd IN (?, ?)", entA, entB);
        jdbc.update("DELETE FROM app_user WHERE enter_cd IN (?, ?)", entA, entB);
        jdbc.update("DELETE FROM employee WHERE enter_cd IN (?, ?)", entA, entB);
        jdbc.update("DELETE FROM biz_site WHERE enter_cd IN (?, ?)", entA, entB);
        jdbc.update("DELETE FROM enter_company WHERE enter_cd IN (?, ?)", entA, entB);
        for (String t : new String[] {tenantA, tenantB}) {
            jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ?", t);
            jdbc.update("DELETE FROM tenant_role WHERE tenant_id = ?", t);
            jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ?", t);
            jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", t);
        }
    }

    // ---------------------------------------------------------------- 도우미

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder b) {
        return b.header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    /** 회사 코드로 고객사를 정한 로그인 전 세션. */
    private Cookie preLogin(String tenantId) throws Exception {
        Cookie c = mvc.perform(csrf(post("/api/auth/tenant")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + tenantId.toLowerCase() + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(c).isNotNull();
        return c;
    }

    private MvcResult passwordLogin(String tenantId, String enterCd, String loginId) throws Exception {
        return mvc.perform(csrf(post("/api/auth/login")).cookie(preLogin(tenantId))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + enterCd + "\",\"loginId\":\"" + loginId + "\",\"password\":\"" + PW + "\"}"))
                .andReturn();
    }

    /** A 의 그룹 관리자로 설정을 저장한다. */
    private MvcResult saveConfig(String json) throws Exception {
        MvcResult login = passwordLogin(tenantA, entA, adminA);
        assertThat(login.getResponse().getStatus()).isEqualTo(200);
        return saveConfig(login.getResponse().getCookie(COOKIE), json);
    }

    private MvcResult saveConfig(Cookie session, String json) throws Exception {
        return mvc.perform(csrf(put("/api/admin/sso")).cookie(session)
                .contentType(MediaType.APPLICATION_JSON).content(json)).andReturn();
    }

    private String emailConfig(boolean enforced) {
        return "{\"issuer\":\"" + idp.issuer() + "\",\"clientId\":\"" + FakeOidcServer.CLIENT_ID
                + "\",\"clientSecret\":\"" + FakeOidcServer.CLIENT_SECRET + "\",\"matchBy\":\"EMAIL\","
                + "\"allowedDomains\":[\"a.example\",\"B.example\"],\"enabled\":true,\"enforced\":" + enforced
                + (enforced ? ",\"breakGlassEnterCd\":\"" + entA + "\",\"breakGlassLoginId\":\"" + adminA + "\"" : "")
                + "}";
    }

    /** 고객사 tenantId 로 식별한 로그인 화면에서 법인 enterCd 로 SSO 를 시작해 발급자 인가 주소까지. */
    private record Flow(Cookie cookie, MvcResult start) {
    }

    private Flow start(String tenantId, String enterCd) throws Exception {
        Cookie pre = preLogin(tenantId);
        MvcResult r = mvc.perform(get("/api/auth/sso/start").param("enterCd", enterCd).cookie(pre)).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(302);
        return new Flow(pre, r);
    }

    /** 발급자 화면에서 로그인한 것처럼 claims 를 담아 콜백까지 간다. 콜백 응답을 돌려준다. */
    private MvcResult completeWith(Flow f, Map<String, Object> claims) throws Exception {
        URI auth = URI.create(f.start().getResponse().getRedirectedUrl());
        assertThat(auth.toString()).startsWith(idp.issuer());
        URI cb = idp.authorize(auth, claims);
        MvcResult r = mvc.perform(get(cb.getPath() + "?" + cb.getRawQuery()).cookie(f.cookie())).andReturn();
        assertThat(r.getResponse().getStatus()).isEqualTo(302);
        return r;
    }

    private static String location(MvcResult r) {
        return r.getResponse().getRedirectedUrl();
    }

    // ---------------------------------------------------------------- 사례

    @Test
    void 회사_이메일로_연결된_사원이_가짜_OIDC_서버로_로그인한다() throws Exception {
        MvcResult saved = saveConfig(emailConfig(false));
        assertThat(saved.getResponse().getStatus()).isEqualTo(200);
        String body = saved.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(FakeOidcServer.CLIENT_SECRET).contains("\"hasClientSecret\":true")
                .contains("b.example");

        MvcResult cb = completeWith(start(tenantA, entA), Map.of("email", "Kim@A.example", "email_verified", true));
        assertThat(location(cb)).doesNotContain("sso_error");
        Cookie session = cb.getResponse().getCookie(COOKIE);
        assertThat(session).isNotNull();
        mvc.perform(get("/api/auth/me").cookie(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.loginId").value(userA));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM login_access_log WHERE enter_cd = ? AND login_id = ?"
                + " AND auth_method = 'SSO' AND event_code = 'LOGIN_SUCCESS'", Integer.class, entA, userA)).isEqualTo(1);
    }

    @Test
    void 다른_고객사_사원은_이메일_사번_법인_어느_것으로도_연결되지_않는다() throws Exception {
        assertThat(saveConfig(emailConfig(false)).getResponse().getStatus()).isEqualTo(200);

        // 허용 도메인이지만 이메일 주인은 고객사 B 의 사원
        MvcResult byEmail = completeWith(start(tenantA, entA), Map.of("email", "lee@b.example"));
        assertThat(location(byEmail)).contains("sso_error=SSO_NO_MATCH");
        assertThat(byEmail.getResponse().getCookie(COOKIE)).isNull();

        // 고객사 A 로 식별한 화면에서 B 의 법인으로 시작
        MvcResult other = mvc.perform(get("/api/auth/sso/start").param("enterCd", entB).cookie(preLogin(tenantA)))
                .andReturn();
        assertThat(location(other)).contains("sso_error=SSO_NO_MATCH");

        // B 는 SSO 를 설정하지 않았다
        MvcResult notB = mvc.perform(get("/api/auth/sso/start").param("enterCd", entB).cookie(preLogin(tenantB)))
                .andReturn();
        assertThat(location(notB)).contains("sso_error=SSO_NOT_ENABLED");

        // 사번 매핑: B 사원의 사번 클레임은 A 에서 연결되지 않고, A 사원의 사번은 연결된다
        String empNoCfg = "{\"issuer\":\"" + idp.issuer() + "\",\"clientId\":\"" + FakeOidcServer.CLIENT_ID
                + "\",\"matchBy\":\"EMP_NO\",\"empNoClaim\":\"employee_number\",\"enabled\":true}";
        assertThat(saveConfig(empNoCfg).getResponse().getStatus()).isEqualTo(200);
        MvcResult byEmpNo = completeWith(start(tenantA, entA), Map.of("employee_number", "S01-1903-802"));
        assertThat(location(byEmpNo)).contains("sso_error=SSO_NO_MATCH");
        MvcResult ok = completeWith(start(tenantA, entA), Map.of("employee_number", "S01-1903-801"));
        assertThat(location(ok)).doesNotContain("sso_error");
    }

    @Test
    void 허용하지_않은_도메인이나_다른_client_토큰이나_state_재사용은_거부한다() throws Exception {
        assertThat(saveConfig(emailConfig(false)).getResponse().getStatus()).isEqualTo(200);

        assertThat(location(completeWith(start(tenantA, entA), Map.of("email", "kim@evil.example"))))
                .contains("sso_error=SSO_NO_MATCH");
        assertThat(location(completeWith(start(tenantA, entA),
                Map.of("email", "kim@a.example", "email_verified", false)))).contains("sso_error=SSO_NO_MATCH");

        idp.tamper(b -> b.audience("someone-else"));
        assertThat(location(completeWith(start(tenantA, entA), Map.of("email", "kim@a.example"))))
                .contains("sso_error=SSO_FAILED");
        idp.tamper(b -> { });

        // 같은 콜백을 두 번 부르면 두 번째는 state 가 세션에 없다
        Flow f = start(tenantA, entA);
        URI cb = idp.authorize(URI.create(f.start().getResponse().getRedirectedUrl()), Map.of("email", "kim@a.example"));
        mvc.perform(get(cb.getPath() + "?" + cb.getRawQuery()).cookie(f.cookie())).andReturn();
        MvcResult again = mvc.perform(get(cb.getPath() + "?" + cb.getRawQuery()).cookie(f.cookie())).andReturn();
        assertThat(location(again)).contains("sso_error=SSO_STATE");

        // 시작하지 않은 세션으로 콜백
        MvcResult forged = mvc.perform(get("/api/auth/sso/callback").param("code", "x").param("state", "y")
                .cookie(preLogin(tenantA))).andReturn();
        assertThat(location(forged)).contains("sso_error=SSO_STATE");
    }

    @Test
    void SSO_강제면_비상용_그룹_관리자만_비밀번호로_들어온다() throws Exception {
        // 비상용 계정 없이 강제는 거부
        String noBreakGlass = emailConfig(false).replace("\"enforced\":false", "\"enforced\":true");
        assertThat(saveConfig(noBreakGlass).getResponse().getStatus()).isEqualTo(400);
        // 비상용 계정은 이 고객사의 그룹 관리자여야 한다
        String wrongBg = emailConfig(false).replace("\"enforced\":false", "\"enforced\":true,\"breakGlassEnterCd\":\""
                + entA + "\",\"breakGlassLoginId\":\"" + userA + "\"");
        assertThat(saveConfig(wrongBg).getResponse().getStatus()).isEqualTo(400);
        // 비밀번호가 없으면 그룹 관리자여도 발급자 장애 때 비상 로그인을 할 수 없다
        MvcResult adminSession = passwordLogin(tenantA, entA, adminA);
        assertThat(adminSession.getResponse().getStatus()).isEqualTo(200);
        jdbc.update("UPDATE app_user SET password_hash = NULL WHERE enter_cd = ? AND login_id = ?", entA, adminA);
        assertThat(saveConfig(adminSession.getResponse().getCookie(COOKIE), emailConfig(true)).getResponse().getStatus())
                .isEqualTo(400);
        jdbc.update("UPDATE app_user SET password_hash = ? WHERE enter_cd = ? AND login_id = ?",
                LoginService.hash(PW), entA, adminA);

        assertThat(saveConfig(emailConfig(true)).getResponse().getStatus()).isEqualTo(200);
        MvcResult denied = passwordLogin(tenantA, entA, userA);
        assertThat(denied.getResponse().getStatus()).isEqualTo(403);
        assertThat(denied.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("SSO_REQUIRED");
        assertThat(passwordLogin(tenantA, entA, adminA).getResponse().getStatus()).isEqualTo(200);
        // 다른 고객사는 영향 없음
        assertThat(passwordLogin(tenantB, entB, userB).getResponse().getStatus()).isEqualTo(200);
        // SSO 로는 들어온다
        assertThat(location(completeWith(start(tenantA, entA), Map.of("email", "kim@a.example"))))
                .doesNotContain("sso_error");
    }
}
