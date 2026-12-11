package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.LoginService;
import com.glassehr.auth.TenantModuleOptionGuardTest;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 고객사별 모듈 하위 옵션(#283) DB 확인. 실행 조건: {@code ORACLE_IT=true}.
 * 시험용 옵션(attendance.demo_option)의 시험 API 로 옵션 꺼짐·기간 만료·부모 모듈 꺼짐이 각각 403 인지,
 * /api/auth/me 의 options 에서 빠지는지 본다. 테스트마다 새 고객사·법인·계정을 만들고 끝나면 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TenantModuleOptionGuardTest.DemoOptionController.class)
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class TenantModuleOptionOracleTest {

    private static final String PW = "it-only-pass-1";
    private static final String COOKIE = "GHR_SESSION";
    private static final String OPTION = TenantModuleOptions.ATTENDANCE_DEMO_OPTION;
    private static final String FORBIDDEN = "구독하지 않은 기능이에요";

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
        id = "ito-" + suffix.toLowerCase();
        tenant = "ZO" + suffix;
        ent = "ZP" + suffix;
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, 'IT 옵션 고객사(예시)', ?, 'ACTIVE')",
                tenant, "ito-" + suffix.toLowerCase());
        com.glassehr.auth.TenantRoleService.copyDefaults(jdbc, tenant);
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, 'IT 옵션 고객사 법인(예시)', ?, 'Y', 0, ?)", ent,
                "94" + String.format("%08d", (long) (Math.random() * 100_000_000L)), tenant);
        for (String m : TenantModules.ALL) {
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES (?, ?, 'Y', DATE '2026-01-01')",
                    tenant, m);
        }
        jdbc.update("INSERT INTO tenant_module_option (tenant_id, option_key, enabled, started_at) VALUES (?, ?, 'Y', DATE '2026-01-01')",
                tenant, OPTION);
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
        jdbc.update("DELETE FROM tenant_module_option WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant_role WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", tenant);
    }

    private Cookie login() throws Exception {
        String slug = jdbc.queryForObject("SELECT slug FROM tenant WHERE tenant_id = ?", String.class, tenant);
        Cookie pre = mvc.perform(post("/api/auth/tenant")
                .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + slug + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(pre).isNotNull();
        return mvc.perform(post("/api/auth/login").header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .cookie(pre).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + ent + "\",\"loginId\":\"" + id + "\",\"password\":\"" + PW + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
    }

    private void expectForbidden(Cookie c) throws Exception {
        mvc.perform(get("/api/test/demo-option").cookie(c))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value(FORBIDDEN));
        mvc.perform(get("/api/auth/me").cookie(c)).andExpect(status().isOk()).andExpect(jsonPath("$.options").isEmpty());
    }

    @Test
    void 옵션이_켜져_있으면_쓰고_끄면_403() throws Exception {
        Cookie c = login();
        mvc.perform(get("/api/test/demo-option").cookie(c)).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me").cookie(c)).andExpect(status().isOk())
                .andExpect(jsonPath("$.options").value(Matchers.contains(OPTION)));

        jdbc.update("UPDATE tenant_module_option SET enabled = 'N' WHERE tenant_id = ?", tenant);
        expectForbidden(c);
        // 부모 모듈의 다른 API 는 그대로
        mvc.perform(get("/api/test/demo-module").cookie(c)).andExpect(status().isOk());
    }

    @Test
    void 옵션_기간이_끝나면_403() throws Exception {
        Cookie c = login();
        jdbc.update("UPDATE tenant_module_option SET ends_at = DATE '2026-01-31' WHERE tenant_id = ?", tenant);
        expectForbidden(c);
        assertThat(resolver.enabledOptions(tenant, LocalDate.of(2026, 1, 31))).containsExactly(OPTION);
        assertThat(resolver.enabledOptions(tenant, LocalDate.of(2026, 2, 1))).isEmpty();
        // 시작일 전
        assertThat(resolver.enabledOptions(tenant, LocalDate.of(2025, 12, 31))).isEmpty();
    }

    @Test
    void 부모_모듈이_꺼지거나_기간이_끝나면_옵션도_403() throws Exception {
        Cookie c = login();
        jdbc.update("UPDATE tenant_module SET enabled = 'N' WHERE tenant_id = ? AND module_id = 'attendance'", tenant);
        expectForbidden(c);

        jdbc.update("UPDATE tenant_module SET enabled = 'Y', ends_at = DATE '2026-06-30'"
                + " WHERE tenant_id = ? AND module_id = 'attendance'", tenant);
        assertThat(resolver.enabledOptions(tenant, LocalDate.of(2026, 6, 30))).containsExactly(OPTION);
        assertThat(resolver.enabledOptions(tenant, LocalDate.of(2026, 7, 1))).isEmpty();
    }

    @Test
    void 모르는_옵션_키와_거꾸로_된_기간은_넣지_못한다() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO tenant_module_option (tenant_id, option_key, enabled, started_at)"
                + " VALUES (?, 'attendance.unknown', 'Y', DATE '2026-01-01')", tenant))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("UPDATE tenant_module_option SET ends_at = DATE '2025-12-31' WHERE tenant_id = ?",
                tenant)).isInstanceOf(DataIntegrityViolationException.class);
    }
}
