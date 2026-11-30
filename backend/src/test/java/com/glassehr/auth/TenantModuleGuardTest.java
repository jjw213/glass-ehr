package com.glassehr.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.attendance.WeeklyHoursController;
import com.glassehr.attendance.WeeklyHoursService;
import com.glassehr.tenant.TenantModules;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 모듈 구독 API 가드(#154, docs/saas-design.md 2.4). 고객사가 근태 모듈을 끄면 근태 API 는 403
 * {@code {"error":"구독하지 않은 기능이에요"}} 이고, 로그인 직후 데이터(/api/auth/me)의 modules 에서 빠진다.
 * DB 구독 행으로 확인하는 것은 TenantModuleOracleTest.
 */
@WebMvcTest(controllers = {WeeklyHoursController.class, AuthController.class})
@Import(TestAuth.class)
class TenantModuleGuardTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TestAuthUsers.TestTenantModules modules;

    @MockitoBean
    private WeeklyHoursService service;

    @MockitoBean
    private PrivacyLogService logs;

    @AfterEach
    void reset() {
        modules.reset();
    }

    @Test
    void 모든_모듈을_켠_고객사는_근태_API_를_쓰고_modules_에_전부_있다() throws Exception {
        mvc.perform(get("/api/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(Matchers.contains(TenantModules.ALL.toArray())));
        mvc.perform(get("/api/attendance/weekly-hours/me")).andExpect(status().isOk());
    }

    @Test
    void 근태_모듈을_끄면_근태_API_는_403이고_modules_에서_빠진다() throws Exception {
        modules.disable(TenantModules.ATTENDANCE);
        mvc.perform(get("/api/attendance/weekly-hours/me"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        // 권한이 있는 인사담당도 마찬가지(권한보다 구독을 먼저 본다)
        mvc.perform(get("/api/attendance/weekly-hours/team"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        verify(service, never()).mine(any());
        verify(service, never()).team(any());
        mvc.perform(get("/api/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(
                        Matchers.contains("home", "hr", "payroll", "approval", "messages", "system", "settings")));
    }

    @Test
    void 다른_모듈을_꺼도_시스템관리_API_는_막지_않는다() throws Exception {
        modules.disable(TenantModules.ATTENDANCE);
        modules.disable(TenantModules.PAYROLL);
        when(logs.search(any(), any(), any(), any(), any())).thenReturn(null);
        mvc.perform(get("/api/admin/privacy-logs").header(AuthInterceptor.ACTOR_ID_HEADER, "admin1"))
                .andExpect(status().isOk());
    }

    @Test
    void 로그인하지_않으면_구독과_상관없이_401() throws Exception {
        modules.disable(TenantModules.ATTENDANCE);
        mvc.perform(get("/api/attendance/weekly-hours/me").header(AuthInterceptor.ACTOR_ID_HEADER, "nobody"))
                .andExpect(status().isUnauthorized());
    }
}
