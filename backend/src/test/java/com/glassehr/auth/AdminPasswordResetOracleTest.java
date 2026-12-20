package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 관리자 비밀번호 초기화와 첫 로그인 변경 강제(#256)를 Oracle 실DB·실제 로그인 세션으로 본다. 실행 조건: {@code ORACLE_IT=true}.
 * 고객사 T001 법인 C001 에 관리자·대상·권한 없는 계정(가짜)을 넣고 끝나면 지운다. 다른 고객사 계정 404 는 TenantIsolationTest.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
@ExtendWith(OutputCaptureExtension.class)
class AdminPasswordResetOracleTest {

    private static final String COOKIE = "GHR_SESSION";
    private static final String ENT = "C001";
    private static final String PW = "it-only-pass-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    private String adminId;
    private String targetId;
    private String plainId;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toLowerCase();
        adminId = "itr-a-" + suffix;
        targetId = "itr-t-" + suffix;
        plainId = "itr-p-" + suffix;
        insertUser(adminId, "ADMIN", "GROUP_ADMIN");
        insertUser(targetId);
        insertUser(plainId);
    }

    private void insertUser(String loginId, String... roles) {
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at) "
                + "VALUES (?, ?, 'Y', ?, SYSTIMESTAMP)", ENT, loginId, LoginService.hash(PW));
        for (String r : roles) {
            jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, ?)", ENT, loginId, r);
        }
    }

    @AfterEach
    void tearDown() {
        Object[] ids = {adminId, targetId, plainId};
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME IN (?, ?, ?)", ENT + ":" + adminId,
                ENT + ":" + targetId, ENT + ":" + plainId);
        jdbc.update("DELETE FROM menu_perm_change_log WHERE actor_login_id IN (?, ?, ?)", ids);
        jdbc.update("DELETE FROM privacy_access_log WHERE accessor_id IN (?, ?, ?)", ids);
        jdbc.update("DELETE FROM login_access_log WHERE login_id IN (?, ?, ?)", ids);
        jdbc.update("DELETE FROM app_user_role WHERE login_id IN (?, ?, ?)", ids);
        jdbc.update("DELETE FROM app_user WHERE login_id IN (?, ?, ?)", ids);
    }

    private Cookie preLogin() throws Exception {
        String slug = jdbc.queryForObject("SELECT slug FROM tenant WHERE tenant_id = 'T001'", String.class);
        Cookie c = mvc.perform(csrf(post("/api/auth/tenant")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + slug + "\"}")).andExpect(status().isOk()).andReturn().getResponse()
                .getCookie(COOKIE);
        assertThat(c).isNotNull();
        return c;
    }

    private ResultActions login(String loginId, String password) throws Exception {
        return mvc.perform(csrf(post("/api/auth/login")).cookie(preLogin()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + ENT + "\",\"loginId\":\"" + loginId + "\",\"password\":\"" + password + "\"}"));
    }

    private Cookie session(String loginId, String password) throws Exception {
        return login(loginId, password).andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
    }

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder b) {
        return b.header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    private ResultActions reset(Cookie who, String loginId) throws Exception {
        return mvc.perform(csrf(post("/api/admin/users/" + loginId + "/password-reset")).cookie(who));
    }

    @Test
    void 초기화하면_옛_비밀번호는_거부되고_임시_비밀번호로_들어와_바꾸기_전까지_다른_API는_403(CapturedOutput output)
            throws Exception {
        Cookie targetOld = session(targetId, PW);
        Cookie admin = session(adminId, PW);

        String body = reset(admin, targetId).andExpect(status().isOk())
                .andExpect(jsonPath("$.loginId").value(targetId))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String temp = JsonPath.read(body, "$.temporaryPassword");
        assertThat(temp).hasSizeGreaterThanOrEqualTo(AdminPasswordResetService.TEMP_MIN_LENGTH);

        // 그 계정의 기존 세션은 끝났다.
        mvc.perform(get("/api/auth/me").cookie(targetOld)).andExpect(status().isUnauthorized());
        // 옛 비밀번호 거부, 임시 비밀번호 로그인은 되지만 변경 강제.
        login(targetId, PW).andExpect(status().isUnauthorized());
        Cookie forced = login(targetId, temp).andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordMustChange").value(true)).andReturn().getResponse().getCookie(COOKIE);
        mvc.perform(get("/api/auth/me").cookie(forced)).andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordMustChange").value(true));
        mvc.perform(get("/api/me/password").cookie(forced)).andExpect(status().isOk());
        mvc.perform(get("/api/menu").cookie(forced)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(AuthInterceptor.PASSWORD_CHANGE_REQUIRED));
        mvc.perform(get("/api/admin/roles/users").cookie(forced)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(AuthInterceptor.PASSWORD_CHANGE_REQUIRED));

        // 바꾸면 같은 세션으로 다른 API 를 쓰고, DB 표시도 'N'.
        mvc.perform(csrf(post("/api/me/password")).cookie(forced).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + temp + "\",\"newPassword\":\"it-only-pass-9\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/menu").cookie(forced)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(forced)).andExpect(jsonPath("$.passwordMustChange").value(false));
        assertThat(jdbc.queryForObject("SELECT password_must_change_yn FROM app_user WHERE enter_cd = ? AND login_id = ?",
                String.class, ENT, targetId)).isEqualTo("N");
        login(targetId, "it-only-pass-9").andExpect(status().isOk())
                .andExpect(jsonPath("$.passwordMustChange").value(false));

        // 감사 기록: 누가 누구를. 임시 비밀번호·해시는 응답 말고 어디에도 없다(DB 기록·로그).
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM menu_perm_change_log WHERE enter_cd = ? AND actor_login_id = ?"
                + " AND target_kind = 'PASSWORD_RESET' AND target_key = ?", Integer.class, ENT, adminId, targetId))
                .isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT DBMS_LOB.SUBSTR(after_json, 4000, 1) FROM menu_perm_change_log"
                + " WHERE actor_login_id = ?", String.class, adminId)).allSatisfy(j -> assertThat(j).doesNotContain(temp));
        assertThat(output.getAll()).doesNotContain(temp);
    }

    @Test
    void 잠긴_계정도_초기화하면_풀리고_실패_횟수는_0() throws Exception {
        jdbc.update("UPDATE app_user SET failed_login_count = 5, locked_until = SYSTIMESTAMP + 1 WHERE enter_cd = ?"
                + " AND login_id = ?", ENT, targetId);
        String body = reset(session(adminId, PW), targetId).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        String temp = JsonPath.read(body, "$.temporaryPassword");
        assertThat(jdbc.queryForObject("SELECT failed_login_count FROM app_user WHERE enter_cd = ? AND login_id = ?",
                Integer.class, ENT, targetId)).isZero();
        login(targetId, temp).andExpect(status().isOk());
    }

    @Test
    void 권한이_없으면_403_자기_자신은_400_없는_계정은_404() throws Exception {
        reset(session(plainId, PW), targetId).andExpect(status().isForbidden());
        Cookie admin = session(adminId, PW);
        reset(admin, adminId).andExpect(status().isBadRequest());
        reset(admin, "itr-none-" + UUID.randomUUID().toString().substring(0, 6)).andExpect(status().isNotFound());
        // 거부되면 대상 비밀번호는 그대로다.
        login(targetId, PW).andExpect(status().isOk()).andExpect(jsonPath("$.passwordMustChange").value(false));
    }
}
