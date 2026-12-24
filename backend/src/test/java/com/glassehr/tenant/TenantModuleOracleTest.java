package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.LoginService;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 고객사별 모듈 구독(#154, docs/saas-design.md 2.4). 실행 조건: {@code ORACLE_IT=true}.
 * 두 번째 고객사(테스트용 가짜 고객사, 데모 시드의 T002 역할)가 근태 모듈을 끄면 로그인 직후 데이터의 modules 에서 빠지고
 * 근태 API 는 403 이다. 필수 모듈은 끌 수 없고, 기존 T001 은 모든 모듈이 켜져 있다.
 * 테스트마다 새 고객사·법인·계정을 만들고 끝나면 지운다(세션 저장은 별도 트랜잭션이라 롤백하지 않는다).
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class TenantModuleOracleTest {

    private static final String PW = "it-only-pass-1";
    private static final String COOKIE = "GHR_SESSION";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DbTenantModuleResolver resolver;

    private String id;
    private String tenant;
    private String ent;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        id = "itm-" + suffix.toLowerCase();
        tenant = "ZM" + suffix;
        ent = "ZN" + suffix;
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, 'IT 모듈 고객사(예시)', ?, 'ACTIVE')",
                tenant, "itm-" + suffix.toLowerCase());
        com.glassehr.auth.TenantRoleService.copyDefaults(jdbc, tenant);
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, 'IT 모듈 고객사 법인(예시)', ?, 'Y', 0, ?)", ent,
                "95" + String.format("%08d", (long) (Math.random() * 100_000_000L)), tenant);
        // 근태만 끄고 나머지는 켠다(근태는 구독을 끊은 상태: 행은 남고 enabled = 'N').
        for (String m : TenantModules.ALL) {
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES (?, ?, ?, DATE '2026-01-01')",
                    tenant, m, TenantModules.ATTENDANCE.equals(m) ? "N" : "Y");
        }
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at) "
                + "VALUES (?, ?, 'Y', ?, SYSTIMESTAMP)", ent, id, LoginService.hash(PW));
        jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, 'HR')", ent, id);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME = ?", ent + ":" + id);
        jdbc.update("DELETE FROM app_user_role WHERE enter_cd = ?", ent);
        jdbc.update("DELETE FROM app_user WHERE enter_cd = ?", ent);
        jdbc.update("DELETE FROM login_access_log WHERE enter_cd = ?", ent);
        jdbc.update("DELETE FROM privacy_access_log WHERE enter_cd = ? OR accessor_enter_cd = ?", ent, ent);
        jdbc.update("DELETE FROM enter_company WHERE enter_cd = ?", ent);
        jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_module_policy WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_role WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", tenant);
    }

    private void readOnlyDays(String module, int days) {
        jdbc.update("INSERT INTO tenant_module_policy (tenant_id, module_id, policy_key, policy_value, updated_by)"
                + " VALUES (?, ?, 'READONLY_DAYS', ?, 'it')", tenant, module, String.valueOf(days));
    }

    @Test
    void 종료일_다음_날부터_정책_기간_동안_읽기_전용이고_그_뒤_꺼진다() {
        // #428: 급여 종료일 2026-02-28, 읽기 전용 30일 → 3/1 ~ 3/30
        jdbc.update("UPDATE tenant_module SET ends_at = DATE '2026-02-28' WHERE tenant_id = ? AND module_id = 'payroll'",
                tenant);
        readOnlyDays(TenantModules.PAYROLL, 30);
        java.time.LocalDate last = java.time.LocalDate.of(2026, 3, 30);
        assertThat(resolver.enabledModules(tenant, java.time.LocalDate.of(2026, 2, 28))).contains(TenantModules.PAYROLL);
        assertThat(resolver.readOnlyModules(tenant, java.time.LocalDate.of(2026, 2, 28))).doesNotContainKey("payroll");
        assertThat(resolver.enabledModules(tenant, java.time.LocalDate.of(2026, 3, 1))).doesNotContain("payroll");
        assertThat(resolver.readOnlyModules(tenant, java.time.LocalDate.of(2026, 3, 1))).containsEntry("payroll", last);
        assertThat(resolver.readOnlyModules(tenant, last)).containsEntry("payroll", last);
        assertThat(resolver.readOnlyModules(tenant, last.plusDays(1))).doesNotContainKey("payroll");
        // 부모가 읽기 전용이면 하위 옵션도 꺼짐
        assertThat(resolver.enabledOptions(tenant, java.time.LocalDate.of(2026, 3, 1)))
                .noneMatch(o -> TenantModules.PAYROLL.equals(TenantModuleOptions.moduleOf(o)));
        // 재구독: 데이터·행 그대로 켜짐
        jdbc.update("UPDATE tenant_module SET started_at = DATE '2026-03-10', ends_at = NULL"
                + " WHERE tenant_id = ? AND module_id = 'payroll'", tenant);
        assertThat(resolver.enabledModules(tenant, java.time.LocalDate.of(2026, 3, 10))).contains("payroll");
        assertThat(resolver.readOnlyModules(tenant, java.time.LocalDate.of(2026, 3, 10))).isEmpty();
    }

    @Test
    void 바로_끈_모듈은_끈_날부터_읽기_전용이고_기간_0일이면_바로_꺼진다() {
        java.time.LocalDate off = java.time.LocalDate.of(2026, 5, 10);
        jdbc.update("UPDATE tenant_module SET disabled_on = ? WHERE tenant_id = ? AND module_id = 'attendance'",
                java.sql.Date.valueOf(off), tenant);
        // 기간 0일(초기값): 지금과 같다
        assertThat(resolver.readOnlyModules(tenant, off)).isEmpty();
        readOnlyDays(TenantModules.ATTENDANCE, 10);
        assertThat(resolver.readOnlyModules(tenant, off.minusDays(1))).isEmpty();
        assertThat(resolver.readOnlyModules(tenant, off)).containsEntry("attendance", off.plusDays(9));
        assertThat(resolver.readOnlyModules(tenant, off.plusDays(9))).containsKey("attendance");
        assertThat(resolver.readOnlyModules(tenant, off.plusDays(10))).isEmpty();
        assertThat(resolver.enabledModules(tenant, off)).doesNotContain("attendance");
    }

    private Cookie login() throws Exception {
        String slug = jdbc.queryForObject("SELECT slug FROM tenant WHERE tenant_id = ?", String.class, tenant);
        Cookie preLoginSession = mvc.perform(post("/api/auth/tenant")
                .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + slug + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(preLoginSession).isNotNull();
        return mvc.perform(post("/api/auth/login").header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .cookie(preLoginSession)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + ent + "\",\"loginId\":\"" + id + "\",\"password\":\"" + PW + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
    }

    @Test
    void 근태_모듈을_끈_고객사는_modules_에_근태가_없고_근태_API_가_403() throws Exception {
        Cookie c = login();
        mvc.perform(get("/api/auth/me").cookie(c))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value(tenant))
                .andExpect(jsonPath("$.modules").value(
                        Matchers.contains("home", "hr", "payroll", "approval", "messages", "system", "settings")));
        mvc.perform(get("/api/attendance/weekly-hours/team").cookie(c))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        mvc.perform(get("/api/attendance/work-patterns").cookie(c))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        // 인사(필수) API 는 그대로
        mvc.perform(get("/api/org/tree").param("date", "2026-11-30").cookie(c)).andExpect(status().isOk());

        // 다시 켜면 이어서 쓴다(데이터는 지우지 않으므로 행만 바꾼다)
        jdbc.update("UPDATE tenant_module SET enabled = 'Y' WHERE tenant_id = ? AND module_id = 'attendance'", tenant);
        // 가드 해제만 검증한다. 법령 기준값이나 법인별 공통코드 시드에 의존하지 않는 목록 API 를 사용한다.
        mvc.perform(get("/api/attendance/holidays").param("year", "2026").cookie(c)).andExpect(status().isOk());
    }

    @Test
    void 구독_기간이_끝났거나_행이_없으면_꺼진_것이다() {
        jdbc.update("UPDATE tenant_module SET enabled = 'Y', ends_at = DATE '2026-06-30'"
                + " WHERE tenant_id = ? AND module_id = 'attendance'", tenant);
        jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ? AND module_id = 'payroll'", tenant);
        assertThat(resolver.enabledModules(tenant, java.time.LocalDate.of(2026, 6, 30))).contains("attendance")
                .doesNotContain("payroll");
        assertThat(resolver.enabledModules(tenant, java.time.LocalDate.of(2026, 7, 1))).doesNotContain("attendance");
        // 시작일 전
        assertThat(resolver.enabledModules(tenant, java.time.LocalDate.of(2025, 12, 31)))
                .containsExactly("home", "hr", "system", "settings");
    }

    @Test
    void 필수_모듈은_끌_수_없다() {
        for (String m : TenantModules.REQUIRED) {
            assertThatThrownBy(() -> jdbc.update(
                    "UPDATE tenant_module SET enabled = 'N' WHERE tenant_id = ? AND module_id = ?", tenant, m))
                    .as(m).isInstanceOf(DataIntegrityViolationException.class);
            assertThatThrownBy(() -> jdbc.update(
                    "UPDATE tenant_module SET ends_at = DATE '2026-12-31' WHERE tenant_id = ? AND module_id = ?", tenant, m))
                    .as(m).isInstanceOf(DataIntegrityViolationException.class);
        }
        // 행을 지워도 필수 모듈은 켠 것으로 본다
        jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ? AND module_id = 'hr'", tenant);
        assertThat(resolver.enabledModules(tenant)).contains("hr");
        // 모르는 모듈 ID 는 넣지 못한다
        assertThatThrownBy(() -> jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at)"
                + " VALUES (?, 'unknown', 'Y', DATE '2026-01-01')", tenant)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 기존_T001_은_모든_모듈이_켜져_있다() {
        Integer rows = jdbc.queryForObject(
                "SELECT COUNT(*) FROM tenant_module WHERE tenant_id = 'T001' AND enabled = 'Y' AND ends_at IS NULL", Integer.class);
        assertThat(rows).isEqualTo(TenantModules.ALL.size());
        assertThat(resolver.enabledModules("T001")).containsExactlyElementsOf(TenantModules.ALL);
    }
}
