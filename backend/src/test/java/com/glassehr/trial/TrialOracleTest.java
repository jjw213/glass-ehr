package com.glassehr.trial;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.ops.OpsAccountService;
import com.glassehr.ops.Totp;
import jakarta.servlet.http.Cookie;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 무료체험(#178) Oracle 통합 테스트. 실행 조건: {@code ORACLE_IT=true}.
 * 신청 → 운영자 승인 → 체험 고객사 로그인 → 데모 데이터 보임, 만료(7일 전 안내·SUSPENDED·로그인 거부), 중복 이메일·IP 횟수 제한,
 * 정식 전환 뒤 데모 데이터 지우기를 본다. 만든 체험 고객사는 끝나고 법인·고객사 데이터를 전부 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {"glassehr.tenant.multi-company-enabled=true", "glassehr.trial.approval-mode=MANUAL",
        "glassehr.trial.max-per-ip=2", "glassehr.trial.days=14"})
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class TrialOracleTest {

    private static final String COOKIE = "GHR_SESSION";
    private static final String OPS_PW = "it-only-ops-pass-1";
    private static final String PW = "it-only-trial-pass-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private OpsAccountService accounts;

    @Autowired
    private TrialLifecycleJob job;

    private String suffix;
    private String opsId;
    private String secret;
    private String ip;
    private final List<Long> applications = new ArrayList<>();

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        opsId = "it-trial-" + suffix;
        secret = accounts.create(opsId, OPS_PW).totpSecret();
        ip = "10.178." + (Integer.parseInt(suffix.substring(0, 2), 16)) + "." + (Integer.parseInt(suffix.substring(2, 4), 16));
    }

    @AfterEach
    void tearDown() {
        for (long id : applications) {
            String tenantId = TrialService.tenantIdOf(id);
            String enterCd = TrialService.enterCdOf(id);
            jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME LIKE ?", enterCd + ":%");
            jdbc.update("DELETE FROM trial_application WHERE application_id = ?", id);
            purge("ENTER_CD", enterCd);
            purge("TENANT_ID", tenantId);
            jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", tenantId);
        }
        jdbc.update("DELETE FROM trial_application WHERE client_ip = ? OR email LIKE ?", ip, "%" + suffix + "%");
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME = ?", "ops:" + opsId);
        jdbc.update("DELETE FROM ops_audit_log WHERE ops_login_id = ?", opsId);
        jdbc.update("DELETE FROM ops_account WHERE login_id = ?", opsId);
    }

    /**
     * 체험 법인·고객사에 복사·생성된 행을 지운다. 어느 표가 복사되는지 테스트가 따라가지 않아도 되게, 그 열을 가진 모든 표에서
     * 지우고 외래키에 걸리면 다음 바퀴에 다시 지운다.
     */
    private void purge(String column, String value) {
        List<String> tables = new ArrayList<>(jdbc.queryForList("SELECT c.table_name FROM user_tab_columns c"
                + " JOIN user_tables t ON t.table_name = c.table_name WHERE c.column_name = ? AND c.table_name <> 'TENANT'",
                String.class, column));
        for (int round = 0; round < 10 && !tables.isEmpty(); round++) {
            List<String> left = new ArrayList<>();
            for (String table : tables) {
                try {
                    jdbc.update("DELETE FROM " + table + " WHERE " + column + " = ?", value);
                } catch (DataAccessException e) {
                    left.add(table);
                }
            }
            tables = left;
        }
        assertThat(tables).as("지우지 못한 표").isEmpty();
    }

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder b) {
        return b.header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    private String form(String email) {
        return "{\"companyName\":\"IT 체험 회사(예시)\",\"contactName\":\"예시담당\",\"email\":\"" + email + "\","
                + "\"phone\":\"010-0000-0000\",\"headcountBand\":\"30_99\",\"password\":\"" + PW + "\","
                + "\"privacyConsent\":true,\"consentVersion\":\"" + TrialForm.CONSENT_VERSION + "\"}";
    }

    private ResultActions apply(String email, String fromIp) throws Exception {
        return mvc.perform(csrf(post("/api/trial-applications")).with(r -> {
            r.setRemoteAddr(fromIp);
            return r;
        }).contentType(MediaType.APPLICATION_JSON).content(form(email)));
    }

    private long applyOk(String email) throws Exception {
        String body = apply(email, ip).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        long id = Long.parseLong(body.replaceAll(".*\"applicationId\":(\\d+).*", "$1"));
        applications.add(id);
        return id;
    }

    private Cookie opsSession() throws Exception {
        String code = Totp.code(secret, Totp.stepOf(System.currentTimeMillis()));
        Cookie c = mvc.perform(csrf(post("/api/ops/auth/login")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + opsId + "\",\"password\":\"" + OPS_PW + "\",\"totpCode\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(c).isNotNull();
        return c;
    }

    private ResultActions trialLogin(long id) throws Exception {
        Cookie pre = mvc.perform(csrf(post("/api/auth/tenant")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + TrialService.slugOf(id) + "\"}")).andExpect(status().isOk()).andReturn()
                .getResponse().getCookie(COOKIE);
        return mvc.perform(csrf(post("/api/auth/login")).cookie(pre).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + TrialService.enterCdOf(id) + "\",\"loginId\":\"" + TrialService.ADMIN_LOGIN_ID
                        + "\",\"password\":\"" + PW + "\"}"));
    }

    private String tenantStatus(long id) {
        return jdbc.queryForObject("SELECT status FROM tenant WHERE tenant_id = ?", String.class, TrialService.tenantIdOf(id));
    }

    @Test
    void 신청하고_승인하면_체험_고객사에_로그인해_데모_데이터를_본다() throws Exception {
        long id = applyOk("it-trial-" + suffix + "@example.com");
        // 승인 전에는 고객사가 없다.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ?", Integer.class,
                TrialService.tenantIdOf(id))).isZero();

        Cookie ops = opsSession();
        mvc.perform(get("/api/ops/trial-applications").cookie(ops)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.applicationId == " + id + ")].status").value("PENDING"));
        mvc.perform(csrf(post("/api/ops/trial-applications/" + id + "/approve")).cookie(ops)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(TrialService.tenantIdOf(id)));
        // 두 번 승인하지 않는다.
        mvc.perform(csrf(post("/api/ops/trial-applications/" + id + "/approve")).cookie(ops))
                .andExpect(status().isConflict());
        assertThat(tenantStatus(id)).isEqualTo("TRIAL");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trial_application WHERE application_id = ? AND status = 'CREATED'"
                + " AND password_hash IS NULL", Integer.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT role_code FROM app_user_role WHERE enter_cd = ? AND login_id = ?"
                + " ORDER BY role_code", String.class, TrialService.enterCdOf(id), TrialService.ADMIN_LOGIN_ID))
                .containsExactly("ADMIN", "GROUP_ADMIN");

        Cookie customer = trialLogin(id).andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        mvc.perform(get("/api/auth/me").cookie(customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(TrialService.tenantIdOf(id)))
                .andExpect(jsonPath("$.passwordMustChange").value(true))
                .andExpect(jsonPath("$.trialEndsAt").isNotEmpty())
                // 체험 고객사는 모든 모듈과 모듈 하위 옵션이 켜져 있다(#154, #283).
                .andExpect(jsonPath("$.modules").value(org.hamcrest.Matchers.contains(
                        com.glassehr.tenant.TenantModules.ALL.toArray())))
                .andExpect(jsonPath("$.options").value(org.hamcrest.Matchers.contains(
                        com.glassehr.tenant.TenantModuleOptions.ALL.toArray())));
        assertThat(jdbc.queryForList("SELECT option_key FROM tenant_module_option WHERE tenant_id = ? AND enabled = 'Y'"
                + " AND ends_at IS NULL ORDER BY option_key", String.class, TrialService.tenantIdOf(id)))
                .containsExactlyInAnyOrderElementsOf(com.glassehr.tenant.TenantModuleOptions.ALL);
        // 체험 첫 관리자도 첫 로그인 때 비밀번호를 바꾼 뒤 같은 세션으로 업무 API를 쓴다(#256).
        mvc.perform(get("/api/employees").cookie(customer)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("PASSWORD_CHANGE_REQUIRED"));
        mvc.perform(csrf(post("/api/me/password")).cookie(customer).contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + PW + "\",\"newPassword\":\"It-only-trial-9!\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/employees").cookie(customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(7))
                .andExpect(jsonPath("$[0].name").value(org.hamcrest.Matchers.startsWith("예시사원")));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM attendance_punch WHERE enter_cd = ?", Integer.class,
                TrialService.enterCdOf(id))).isEqualTo(7 * TrialDemoData.PUNCH_DAYS * 2);
        // #346 매일 연차 배치가 데모 사원 반영 결과(보류 등)를 남겨도 데모 데이터 지우기는 막히지 않는다.
        jdbc.update("INSERT INTO annual_leave_sync_result (enter_cd, emp_id, run_date, status, updated_by)"
                + " SELECT enter_cd, emp_id, TRUNC(SYSDATE), 'UNRESOLVED', 'annual-leave-batch' FROM employee"
                + " WHERE enter_cd = ?", TrialService.enterCdOf(id));

        // 정식 전환 후 데모 데이터 지우기.
        mvc.perform(get("/api/ops/tenants/" + TrialService.tenantIdOf(id) + "/demo-data").cookie(ops))
                .andExpect(jsonPath("$.present").value(true));
        mvc.perform(csrf(delete("/api/ops/tenants/" + TrialService.tenantIdOf(id) + "/demo-data")).cookie(ops))
                .andExpect(status().isOk()).andExpect(jsonPath("$.removedEmployees").value(7));
        mvc.perform(get("/api/employees").cookie(customer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM annual_leave_sync_result WHERE enter_cd = ?",
                Integer.class, TrialService.enterCdOf(id))).isZero();
        mvc.perform(csrf(delete("/api/ops/tenants/" + TrialService.tenantIdOf(id) + "/demo-data")).cookie(ops))
                .andExpect(status().isConflict());
    }

    @Test
    void 체험_기간이_끝나면_7일_전_안내_뒤_정지되고_로그인이_거부된다() throws Exception {
        long id = applyOk("it-trial-exp-" + suffix + "@example.com");
        mvc.perform(csrf(post("/api/ops/trial-applications/" + id + "/approve")).cookie(opsSession()))
                .andExpect(status().isOk());
        LocalDateTime ends = jdbc.queryForObject("SELECT trial_ends_at FROM tenant WHERE tenant_id = ?",
                java.sql.Timestamp.class, TrialService.tenantIdOf(id)).toLocalDateTime();

        // 만료 6일 전: 7일 전 안내만 한 번.
        job.run(ends.minusDays(6));
        job.run(ends.minusDays(6).plusHours(1));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM trial_application WHERE application_id = ?"
                + " AND notice_d7_at IS NOT NULL AND notice_d1_at IS NULL", Integer.class, id)).isEqualTo(1);
        assertThat(tenantStatus(id)).isEqualTo("TRIAL");

        // 종료 시각이 지나면 SUSPENDED, 로그인 거부, 감사 기록.
        jdbc.update("UPDATE tenant SET trial_ends_at = ? WHERE tenant_id = ?",
                java.sql.Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)), TrialService.tenantIdOf(id));
        job.run(LocalDateTime.now());
        assertThat(tenantStatus(id)).isEqualTo("SUSPENDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ops_audit_log WHERE tenant_id = ? AND action_code = 'TRIAL_EXPIRE'",
                Integer.class, TrialService.tenantIdOf(id))).isEqualTo(1);
        trialLogin(id).andExpect(status().isUnauthorized());
    }

    @Test
    void 같은_이메일_중복_체험과_IP_횟수_초과는_거부하고_거절된_신청은_고객사를_만들지_않는다() throws Exception {
        String email = "it-trial-dup-" + suffix + "@example.com";
        long id = applyOk(email);
        apply(email.toUpperCase(), "10.255." + suffix.length() + ".1").andExpect(status().isConflict());
        // max-per-ip=2: 같은 IP 세 번째는 429.
        applyOk("it-trial-2-" + suffix + "@example.com");
        apply("it-trial-3-" + suffix + "@example.com", ip).andExpect(status().isTooManyRequests());
        // 동의 없으면 400.
        mvc.perform(csrf(post("/api/trial-applications")).contentType(MediaType.APPLICATION_JSON)
                .content(form("it-trial-4-" + suffix + "@example.com").replace("\"privacyConsent\":true",
                        "\"privacyConsent\":false"))).andExpect(status().isBadRequest());

        Cookie ops = opsSession();
        mvc.perform(csrf(post("/api/ops/trial-applications/" + id + "/reject")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(csrf(post("/api/ops/trial-applications/" + id + "/reject")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"자동 신청으로 보임\"}"))
                .andExpect(status().isOk());
        mvc.perform(csrf(post("/api/ops/trial-applications/" + id + "/approve")).cookie(ops))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ?", Integer.class,
                TrialService.tenantIdOf(id))).isZero();
        mvc.perform(csrf(post("/api/ops/trial-applications/99999999/approve")).cookie(ops))
                .andExpect(status().isNotFound());
    }
}
