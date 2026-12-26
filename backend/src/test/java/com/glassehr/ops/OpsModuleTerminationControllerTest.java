package com.glassehr.ops;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.tenant.ModulePendingWork.Item;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;

/**
 * 모듈 해지 예약(#429) 운영자 API 응답: 운영자 세션만, 진행 중 작업 미확인 409 + 건수, 필수 모듈 400, 없는 고객사 404,
 * 취소 사유 전달. 저장·검사 규칙은 OpsModuleTerminationOracleTest. 가짜 아이디만 쓴다.
 */
class OpsModuleTerminationControllerTest {

    private final OpsAccountService accounts = mock(OpsAccountService.class);
    private final OpsTenantService tenants = mock(OpsTenantService.class);
    private final OpsAudit audit = mock(OpsAudit.class);
    private MockMvc mvc;

    private static final List<Item> PENDING = List.of(new Item("PAYROLL_OPEN_RUNS", "확정·지급 안 된 급여 차수", 2));
    private static final LocalDate ENDS = LocalDate.of(2027, 1, 31);
    private static final OpsTenantService.Termination T = new OpsTenantService.Termination("payroll", true,
            LocalDate.of(2026, 1, 1), ENDS, 30, ENDS.plusDays(30), PENDING, 2, List.of());

    @BeforeEach
    void setUp() {
        when(accounts.isActive("fake-ops")).thenReturn(true);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        new OpsWebConfig(accounts).addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders.standaloneSetup(new OpsConsoleController(mock(JdbcTemplate.class), audit, tenants))
                // 앱(Spring Boot)과 같이 날짜를 ISO 문자열로 내보낸다.
                .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(
                        org.springframework.http.converter.json.Jackson2ObjectMapperBuilder.json()
                                .featuresToDisable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                                .build()))
                .addInterceptors(new OpsAuthInterceptor(accounts))
                .setCustomArgumentResolvers(resolvers.toArray(new HandlerMethodArgumentResolver[0])).build();
    }

    private static MockHttpSession opsSession() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(OpsAuthInterceptor.SESSION_OPS_LOGIN_ID, "fake-ops");
        return s;
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder b, String body, MockHttpSession s) {
        return b.session(s).contentType(MediaType.APPLICATION_JSON).content(body)
                .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    @Test
    void 운영자_세션_없이는_401() throws Exception {
        MockHttpSession none = new MockHttpSession();
        mvc.perform(get("/api/ops/tenants/T-FAKE/modules/payroll/termination").session(none))
                .andExpect(status().isUnauthorized());
        mvc.perform(json(put("/api/ops/tenants/T-FAKE/modules/payroll/termination"),
                "{\"endsAt\":\"2027-01-31\",\"reason\":\"x\"}", none)).andExpect(status().isUnauthorized());
        mvc.perform(json(post("/api/ops/tenants/T-FAKE/modules/payroll/termination/cancel"), "{\"reason\":\"x\"}", none))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(tenants);
    }

    @Test
    void 확인은_종료일_읽기_전용_마지막_날_건수를_주고_감사_기록을_남긴다() throws Exception {
        when(tenants.termination("T-FAKE", "payroll")).thenReturn(T);
        mvc.perform(get("/api/ops/tenants/T-FAKE/modules/payroll/termination").session(opsSession()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.endsAt").value("2027-01-31"))
                .andExpect(jsonPath("$.readOnlyUntil").value("2027-03-02"))
                .andExpect(jsonPath("$.pending[0].count").value(2)).andExpect(jsonPath("$.pendingTotal").value(2));
        verify(audit).record(eq("fake-ops"), eq("T-FAKE"), eq(OpsAudit.Action.TENANT_DETAIL_VIEW),
                eq("해지 예약 확인 payroll"), any());
    }

    @Test
    void 진행_중_작업을_확인하지_않으면_409와_건수() throws Exception {
        when(tenants.scheduleEnd(eq("T-FAKE"), eq("payroll"), eq(ENDS), eq("해지"), eq(false), any(), any()))
                .thenThrow(new OpsTenantService.PendingWorkException(PENDING));
        mvc.perform(json(put("/api/ops/tenants/T-FAKE/modules/payroll/termination"),
                "{\"endsAt\":\"2027-01-31\",\"reason\":\"해지\"}", opsSession()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.pending[0].key").value("PAYROLL_OPEN_RUNS"))
                .andExpect(jsonPath("$.pending[0].count").value(2)).andExpect(jsonPath("$.error").exists());

        when(tenants.scheduleEnd(eq("T-FAKE"), eq("payroll"), eq(ENDS), eq("해지"), eq(true), any(), any())).thenReturn(T);
        mvc.perform(json(put("/api/ops/tenants/T-FAKE/modules/payroll/termination"),
                "{\"endsAt\":\"2027-01-31\",\"reason\":\"해지\",\"acknowledged\":true}", opsSession()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.endsAt").value("2027-01-31"));
    }

    @Test
    void 필수_모듈은_400_없는_고객사는_404() throws Exception {
        when(tenants.scheduleEnd(eq("T-FAKE"), eq("hr"), any(), anyString(), anyBoolean(), any(), any()))
                .thenThrow(new OpsTenantService.InvalidException("필수 모듈은 해지할 수 없어요"));
        when(tenants.scheduleEnd(eq("T-NONE"), anyString(), any(), anyString(), anyBoolean(), any(), any()))
                .thenThrow(new OpsTenantService.NotFoundException("고객사를 찾을 수 없어요"));
        mvc.perform(json(put("/api/ops/tenants/T-FAKE/modules/hr/termination"),
                "{\"endsAt\":\"2027-01-31\",\"reason\":\"해지\",\"acknowledged\":true}", opsSession()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("필수 모듈은 해지할 수 없어요"));
        mvc.perform(json(put("/api/ops/tenants/T-NONE/modules/payroll/termination"),
                "{\"endsAt\":\"2027-01-31\",\"reason\":\"해지\"}", opsSession())).andExpect(status().isNotFound());
        mvc.perform(json(put("/api/ops/tenants/T-FAKE/modules/payroll/termination"), "", opsSession()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 취소는_사유를_넘긴다() throws Exception {
        when(tenants.cancelEnd(eq("T-FAKE"), eq("attendance"), eq("계속 사용"), any(), any())).thenReturn(
                new OpsTenantService.Termination("attendance", true, LocalDate.of(2026, 1, 1), null, 0, null, List.of(), 0,
                        List.of(OpsTenantService.NO_FINAL_CLOSE_WARNING)));
        mvc.perform(json(post("/api/ops/tenants/T-FAKE/modules/attendance/termination/cancel"),
                "{\"reason\":\"계속 사용\"}", opsSession())).andExpect(status().isOk())
                .andExpect(jsonPath("$.endsAt").doesNotExist())
                .andExpect(jsonPath("$.warnings[0]").value(OpsTenantService.NO_FINAL_CLOSE_WARNING));
    }
}
