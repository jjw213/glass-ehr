package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 로그인 계정 관리(#444)를 Oracle 실DB·실제 로그인 세션으로 본다. 실행 조건: {@code ORACLE_IT=true}.
 * 고객사 T001 법인 C001 에 관리자 계정과 계정 없는 사원 둘(가짜, 하나는 회사 이메일 있음)을 넣고 끝나면 지운다.
 * 메일 발송기는 켜진 것으로 바꿔 끼운다(실제로 보내지 않음). 다른 고객사 사원·계정 404 는 TenantIsolationTest,
 * 마지막 그룹 관리자 보호는 AppUserAdminServiceTest.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
@ExtendWith(OutputCaptureExtension.class)
class AppUserAdminOracleTest {

    private static final String COOKIE = "GHR_SESSION";
    private static final String ENT = "C001";
    private static final String PW = "it-only-pass-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private PasswordResetMailer mailer;

    private String adminId;
    private String tempNo;
    private String mailNo;
    private long tempEmp;
    private long mailEmp;
    private String mailLoginId;

    @BeforeEach
    void setUp() {
        when(mailer.enabled()).thenReturn(true);
        when(mailer.link(anyString(), anyString())).thenReturn("http://localhost/reset-password");
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toLowerCase();
        adminId = "itu-a-" + suffix;
        mailLoginId = "itu-m-" + suffix;
        int seq = 100 + Math.floorMod(suffix.hashCode(), 400) * 2;
        tempNo = "S01-1904-" + seq;
        mailNo = "S01-1904-" + (seq + 1);
        tempEmp = insertEmployee(tempNo, null);
        mailEmp = insertEmployee(mailNo, "itu-" + suffix + "@example.invalid");
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at) "
                + "VALUES (?, ?, 'Y', ?, SYSTIMESTAMP)", ENT, adminId, LoginService.hash(PW));
        for (String r : new String[] {"ADMIN", "GROUP_ADMIN"}) {
            jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, ?)", ENT, adminId, r);
        }
    }

    private long insertEmployee(String empNo, String workEmail) {
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code, work_email) VALUES (?, ?, 'S01', '예시계정사원', 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1904-01-01', 'REGULAR', ?)",
                ENT, empNo, workEmail);
        return jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_no = ?", Long.class, ENT,
                empNo);
    }

    @AfterEach
    void tearDown() {
        Object[] ids = {adminId, tempNo, mailLoginId};
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME IN (?, ?, ?)", ENT + ":" + adminId,
                ENT + ":" + tempNo, ENT + ":" + mailLoginId);
        jdbc.update("DELETE FROM menu_perm_change_log WHERE actor_login_id = ?", adminId);
        jdbc.update("DELETE FROM privacy_access_log WHERE accessor_id IN (?, ?, ?)", ids);
        jdbc.update("DELETE FROM login_access_log WHERE login_id IN (?, ?, ?)", ids);
        jdbc.update("DELETE FROM password_reset_token WHERE login_id IN (?, ?, ?)", ids);
        jdbc.update("DELETE FROM app_user_role WHERE login_id IN (?, ?, ?)", ids);
        jdbc.update("DELETE FROM app_user WHERE enter_cd = ? AND (login_id IN (?, ?, ?) OR emp_id IN (?, ?))", ENT,
                adminId, tempNo, mailLoginId, tempEmp, mailEmp);
        jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id IN (?, ?)", ENT, tempEmp, mailEmp);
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

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder b) {
        return b.header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    private ResultActions create(Cookie who, String json) throws Exception {
        return mvc.perform(csrf(post("/api/admin/app-users")).cookie(who).contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    @Test
    void 계정_없는_사원을_찾아_메일과_임시_비밀번호로_만들고_사용_중지하면_로그인을_거부한다(CapturedOutput output)
            throws Exception {
        Cookie admin = login(adminId, PW).andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);

        // 계정 없음 필터: 두 사원이 보이고 관리자 계정(사원 없음)은 안 보인다.
        mvc.perform(get("/api/admin/app-users").param("filter", "NONE").param("q", "S01-1904-").cookie(admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.empId == " + tempEmp + ")].loginId").value(org.hamcrest.Matchers.contains(
                        org.hamcrest.Matchers.nullValue())))
                .andExpect(jsonPath("$[?(@.empId == " + mailEmp + ")]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.loginId == '" + adminId + "')]").isEmpty());

        // 만들기: 아이디 기본값 = 사번(이메일 없음 → 임시 비밀번호), 이메일 있는 사원은 아이디를 바꿔 메일로.
        String body = create(admin, "{\"items\":[{\"empId\":" + tempEmp + "},{\"empId\":" + mailEmp
                + ",\"loginId\":\"" + mailLoginId + "\"}]}")
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$[0].loginId").value(tempNo))
                .andExpect(jsonPath("$[0].method").value("TEMP"))
                .andExpect(jsonPath("$[1].loginId").value(mailLoginId))
                .andExpect(jsonPath("$[1].method").value("MAIL"))
                .andExpect(jsonPath("$[1].temporaryPassword").doesNotExist())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        String temp = JsonPath.read(body, "$[0].temporaryPassword");
        assertThat(temp).hasSizeGreaterThanOrEqualTo(AdminPasswordResetService.TEMP_MIN_LENGTH);
        org.mockito.Mockito.verify(mailer).sendAsync(any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_token WHERE enter_cd = ? AND login_id = ?",
                Integer.class, ENT, mailLoginId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE enter_cd = ? AND login_id = ?"
                + " AND password_hash IS NULL", Integer.class, ENT, mailLoginId)).isEqualTo(1);

        // 계정 없음 필터에서 빠진다.
        mvc.perform(get("/api/admin/app-users").param("filter", "NONE").param("q", "S01-1904-").cookie(admin))
                .andExpect(jsonPath("$[?(@.empId == " + tempEmp + ")]").isEmpty());

        // 임시 비밀번호로 들어오면 첫 로그인 변경 강제.
        login(tempNo, temp).andExpect(status().isOk()).andExpect(jsonPath("$.passwordMustChange").value(true));

        // 같은 사원 다시 만들기 409, 다른 사원에게 이미 쓰는 아이디 409(대소문자 그대로 법인 안 검사).
        create(admin, "{\"items\":[{\"empId\":" + tempEmp + ",\"loginId\":\"itu-new\"}]}")
                .andExpect(status().isConflict());
        jdbc.update("DELETE FROM password_reset_token WHERE login_id = ?", mailLoginId);
        jdbc.update("DELETE FROM app_user WHERE enter_cd = ? AND login_id = ?", ENT, mailLoginId);
        create(admin, "{\"items\":[{\"empId\":" + mailEmp + ",\"loginId\":\"" + adminId + "\"}]}")
                .andExpect(status().isConflict());

        // 자기 계정 사용 중지 400.
        mvc.perform(csrf(post("/api/admin/app-users/" + adminId + "/deactivate")).cookie(admin))
                .andExpect(status().isBadRequest());
        // 사용 중지하면 로그인 거부, 다시 사용하면 된다.
        mvc.perform(csrf(post("/api/admin/app-users/" + tempNo + "/deactivate")).cookie(admin))
                .andExpect(status().isNoContent());
        login(tempNo, temp).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/app-users").param("filter", "INACTIVE").param("q", tempNo).cookie(admin))
                .andExpect(jsonPath("$[0].loginId").value(tempNo));
        mvc.perform(csrf(post("/api/admin/app-users/" + tempNo + "/activate")).cookie(admin))
                .andExpect(status().isNoContent());
        login(tempNo, temp).andExpect(status().isOk());

        // 잠금 풀기: 실패 횟수 0, 잠금 해제.
        // locked_until 은 앱이 Asia/Seoul 시각으로 쓰는 값이다. DB 서버 시간대(CI 는 UTC)의 SYSTIMESTAMP 를 쓰면 9시간 어긋난다.
        jdbc.update("UPDATE app_user SET failed_login_count = 5, locked_until = ? WHERE enter_cd = ? AND login_id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Seoul")).plusHours(1)),
                ENT, tempNo);
        mvc.perform(get("/api/admin/app-users").param("filter", "LOCKED").param("q", tempNo).cookie(admin))
                .andExpect(jsonPath("$[0].loginId").value(tempNo));
        mvc.perform(csrf(post("/api/admin/app-users/" + tempNo + "/unlock")).cookie(admin))
                .andExpect(status().isNoContent());
        assertThat(jdbc.queryForObject("SELECT failed_login_count FROM app_user WHERE enter_cd = ? AND login_id = ?",
                Integer.class, ENT, tempNo)).isZero();

        // 감사 기록: 만들기 2·사용 중지·다시 사용·잠금 풀기. 임시 비밀번호·메일 주소는 기록·로그 어디에도 없다.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM menu_perm_change_log WHERE enter_cd = ?"
                + " AND actor_login_id = ? AND target_kind = 'APP_USER'", Integer.class, ENT, adminId)).isEqualTo(5);
        assertThat(jdbc.queryForList("SELECT DBMS_LOB.SUBSTR(after_json, 4000, 1) FROM menu_perm_change_log"
                + " WHERE actor_login_id = ?", String.class, adminId))
                .allSatisfy(j -> assertThat(j).doesNotContain(temp).doesNotContain("@example.invalid"));
        assertThat(output.getAll()).doesNotContain(temp);
    }
}
