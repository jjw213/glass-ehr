package com.glassehr.tenant;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.LoginService;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 그룹 관리자 법인 전환을 같은 고객사로 제한(#152, docs/saas-design.md 1장 T2·2.3). 실행 조건: {@code ORACLE_IT=true}.
 * T001(C001) 그룹 관리자가 다른 고객사(테스트용 가짜 고객사, 데모 시드의 T002 역할) 법인으로 전환하면 404이고,
 * 남은 세션으로도 그 법인 데이터를 보지 못한다. 같은 고객사(T001) 안 전환은 기존대로 된다.
 * 테스트마다 새 고객사·법인·계정을 만들고 끝나면 지운다(세션 저장은 별도 트랜잭션이라 롤백하지 않는다).
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class GroupSwitchTenantOracleTest {

    private static final String PW = "it-only-pass-1";
    private static final String COOKIE = "GHR_SESSION";
    private static final String A = "C001";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PrivacyAccessLogger privacyLogger;

    private String id;
    /** 다른 고객사와 그 법인(가짜) */
    private String otherTenant;
    private String other;
    /** 같은 고객사(T001)의 두 번째 법인(가짜) */
    private String sibling;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        id = "itg-" + suffix.toLowerCase();
        otherTenant = "ZT" + suffix;
        other = "ZX" + suffix;
        sibling = "ZS" + suffix;
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, 'IT 다른 고객사(예시)', ?, 'ACTIVE')",
                otherTenant, "itg-" + suffix.toLowerCase());
        insertCompany(other, "IT 다른 고객사 법인(예시)", otherTenant);
        insertCompany(sibling, "IT 같은 고객사 법인(예시)", "T001");
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at) "
                + "VALUES (?, ?, 'Y', ?, SYSTIMESTAMP)", A, id, LoginService.hash(PW));
        jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, 'ADMIN')", A, id);
        jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, 'GROUP_ADMIN')", A, id);
    }

    private void insertCompany(String ent, String name, String tenant) {
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, ?, ?, 'Y', 0, ?)", ent, name,
                "96" + String.format("%08d", (long) (Math.random() * 100_000_000L)), tenant);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME = ?", A + ":" + id);
        jdbc.update("DELETE FROM app_user_role WHERE login_id = ?", id);
        jdbc.update("DELETE FROM app_user WHERE login_id = ?", id);
        jdbc.update("DELETE FROM login_access_log WHERE enter_cd = ? AND login_id = ?", A, id);
        jdbc.update("DELETE FROM privacy_access_log WHERE enter_cd IN (?, ?) OR accessor_enter_cd IN (?, ?)",
                other, sibling, other, sibling);
        jdbc.update("DELETE FROM enter_company WHERE enter_cd IN (?, ?)", other, sibling);
        jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", otherTenant);
    }

    private Cookie login() throws Exception {
        String slug = jdbc.queryForObject("SELECT slug FROM tenant WHERE tenant_id = 'T001'", String.class);
        Cookie preLoginSession = mvc.perform(post("/api/auth/tenant")
                .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + slug + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        org.assertj.core.api.Assertions.assertThat(preLoginSession).isNotNull();
        return mvc.perform(post("/api/auth/login").header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .cookie(preLoginSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + A + "\",\"loginId\":\"" + id + "\",\"password\":\"" + PW + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
    }

    private static MockHttpServletRequestBuilder switchTo(String ent) {
        return post("/api/auth/switch-enter").header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enterCd\":\"" + ent + "\"}");
    }

    private MockHttpServletRequestBuilder privacyLogs() {
        String today = LocalDate.now(ZoneId.of("Asia/Seoul")).toString();
        return get("/api/admin/privacy-logs").param("from", today).param("to", today).param("accessorId", id);
    }

    @Test
    void 다른_고객사_법인으로는_전환되지_않고_남은_세션으로도_그_법인_데이터를_못_본다() throws Exception {
        // 다른 고객사 법인에 이 아이디의 개인정보 조회 기록을 둔다(그 법인 데이터).
        privacyLogger.log(new AuthUser(otherTenant, other, other, id, null, Set.of("ADMIN"), Set.of(), Set.of(), "127.0.0.1"),
                1L, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.VIEW, PrivacyAccessLog.Result.SUCCESS,
                "/api/employees/1");
        Cookie s = login();

        // 전환 목록에는 같은 고객사 법인만 보인다.
        mvc.perform(get("/api/auth/switch-enters").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].enterCd").value(Matchers.hasItems(A, sibling)))
                .andExpect(jsonPath("$[*].enterCd").value(Matchers.not(Matchers.hasItem(other))));

        // 다른 고객사 법인 → 없는 법인과 같은 404, 접속기록에 전환이 남지 않는다.
        mvc.perform(switchTo(other).cookie(s)).andExpect(status().isNotFound());
        org.assertj.core.api.Assertions.assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM login_access_log "
                + "WHERE enter_cd = ? AND login_id = ? AND event_code = 'ENTER_SWITCH'", Integer.class, A, id)).isZero();

        // 남은 세션은 그대로 C001 이고 다른 고객사 법인 데이터는 보이지 않는다.
        mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.enterCd").value(A)).andExpect(jsonPath("$.tenantId").value("T001"));
        mvc.perform(privacyLogs().cookie(s)).andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(0));
    }

    @Test
    void 같은_고객사_안_전환은_되고_전환한_법인이_다른_고객사로_옮겨지면_세션이_끊긴다() throws Exception {
        privacyLogger.log(new AuthUser("T001", sibling, sibling, id, null, Set.of("ADMIN"), Set.of(), Set.of(), "127.0.0.1"),
                1L, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.VIEW, PrivacyAccessLog.Result.SUCCESS,
                "/api/employees/1");
        Cookie s = login();

        mvc.perform(switchTo(sibling).cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.enterCd").value(sibling)).andExpect(jsonPath("$.homeEnterCd").value(A));
        mvc.perform(privacyLogs().cookie(s)).andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(1));

        // 전환해 둔 법인이 다른 고객사 소속이 되면 남은 세션으로 그 법인 데이터를 보지 못한다(401, 다시 로그인).
        jdbc.update("UPDATE enter_company SET tenant_id = ? WHERE enter_cd = ?", otherTenant, sibling);
        mvc.perform(privacyLogs().cookie(s)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isUnauthorized());
    }
}
