package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.tenant.ModulePolicies;
import com.glassehr.tenant.ModulePolicies.Change;
import com.glassehr.tenant.ModulePolicies.Item;
import com.glassehr.tenant.ModulePolicies.Source;
import com.glassehr.tenant.TenantModules;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;

/**
 * 모듈 구독 정책(#414) 운영자 API: 운영자 세션만(고객사 관리자 세션·세션 없음 401), 변경은 감사 기록에 전·후 값,
 * 잘못된 값 400·없는 고객사 404 는 감사 기록 없음. 저장·적용 순서는 ModulePoliciesOracleTest. 가짜 아이디만 쓴다.
 */
class OpsModulePolicyControllerTest {

    private final OpsAccountService accounts = mock(OpsAccountService.class);
    private final ModulePolicies policies = mock(ModulePolicies.class);
    private final OpsAudit audit = mock(OpsAudit.class);
    private MockMvc mvc;

    private static final List<Item> ITEMS = List.of(new Item(TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, "30",
            Source.DEFAULT, "90", "90", Source.TENANT));

    @BeforeEach
    void setUp() {
        when(accounts.isActive("fake-ops")).thenReturn(true);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        new OpsWebConfig(accounts).addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders.standaloneSetup(new OpsModulePolicyController(policies, audit))
                .addInterceptors(new OpsAuthInterceptor(accounts))
                .setCustomArgumentResolvers(resolvers.toArray(new HandlerMethodArgumentResolver[0])).build();
        when(policies.items(isNull())).thenReturn(Optional.of(ITEMS));
        when(policies.items("T-FAKE")).thenReturn(Optional.of(ITEMS));
        when(policies.items("T-NONE")).thenReturn(Optional.empty());
    }

    private static MockHttpSession opsSession() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(OpsAuthInterceptor.SESSION_OPS_LOGIN_ID, "fake-ops");
        return s;
    }

    private static MockHttpSession customerAdminSession() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(AuthInterceptor.SESSION_LOGIN_ID, "fake-admin");
        s.setAttribute(AuthInterceptor.SESSION_ENTER_CD, "ZA");
        s.setAttribute(AuthInterceptor.SESSION_CURRENT_ENTER_CD, "ZA");
        s.setAttribute(AuthInterceptor.SESSION_TENANT_ID, "T-FAKE");
        return s;
    }

    private static MockHttpServletRequestBuilder putValue(String url, String json, MockHttpSession s) {
        return put(url).session(s).contentType(MediaType.APPLICATION_JSON).content(json)
                .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    @Test
    void 고객사_계정이나_세션_없이는_조회_변경_모두_401() throws Exception {
        for (MockHttpSession s : new MockHttpSession[] {customerAdminSession(), new MockHttpSession()}) {
            mvc.perform(get("/api/ops/module-policies").session(s)).andExpect(status().isUnauthorized());
            mvc.perform(get("/api/ops/tenants/T-FAKE/module-policies").session(s)).andExpect(status().isUnauthorized());
            mvc.perform(putValue("/api/ops/module-policies/payroll/READONLY_DAYS", "{\"value\":\"30\"}", s))
                    .andExpect(status().isUnauthorized());
            mvc.perform(putValue("/api/ops/tenants/T-FAKE/module-policies/payroll/READONLY_DAYS", "{\"value\":\"30\"}", s))
                    .andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(policies, audit);
    }

    @Test
    void 조회는_지금_값과_출처를_돌려주고_없는_고객사는_404() throws Exception {
        mvc.perform(get("/api/ops/tenants/T-FAKE/module-policies").session(opsSession())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$[0].value").value("90")).andExpect(jsonPath("$[0].source").value("TENANT"))
                .andExpect(jsonPath("$[0].defaultValue").value("30"));
        mvc.perform(get("/api/ops/tenants/T-NONE/module-policies").session(opsSession())).andExpect(status().isNotFound());
        mvc.perform(get("/api/ops/module-policies").session(opsSession())).andExpect(status().isOk());
        verifyNoInteractions(audit);
    }

    @Test
    void 기본값_변경_덮어쓰기_비우기는_감사_기록에_전후_값을_남긴다() throws Exception {
        when(policies.setDefault("payroll", "READONLY_DAYS", "30", "fake-ops"))
                .thenReturn(new Change("payroll", "READONLY_DAYS", "0", "30"));
        mvc.perform(putValue("/api/ops/module-policies/payroll/READONLY_DAYS", "{\"value\":\"30\"}", opsSession())
                .with(r -> {
                    r.setRemoteAddr("198.51.100.7");
                    return r;
                })).andExpect(status().isOk());
        verify(audit).record(eq("fake-ops"), isNull(), eq(OpsAudit.Action.MODULE_POLICY_CHANGE),
                eq("기본값 payroll.READONLY_DAYS 0→30"), eq("198.51.100.7"));

        when(policies.setTenant("T-FAKE", "payroll", "SENSITIVE_AFTER_READONLY", "DELETE", "fake-ops"))
                .thenReturn(new Change("payroll", "SENSITIVE_AFTER_READONLY", null, "DELETE"));
        mvc.perform(putValue("/api/ops/tenants/T-FAKE/module-policies/payroll/SENSITIVE_AFTER_READONLY",
                "{\"value\":\"DELETE\"}", opsSession())).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].source").value("TENANT"));
        verify(audit).record(eq("fake-ops"), eq("T-FAKE"), eq(OpsAudit.Action.MODULE_POLICY_CHANGE),
                eq("고객사 payroll.SENSITIVE_AFTER_READONLY (기본값)→DELETE"), any());

        when(policies.setTenant("T-FAKE", "payroll", "READONLY_DAYS", null, "fake-ops"))
                .thenReturn(new Change("payroll", "READONLY_DAYS", "90", null));
        mvc.perform(putValue("/api/ops/tenants/T-FAKE/module-policies/payroll/READONLY_DAYS", "{\"value\":null}",
                opsSession())).andExpect(status().isOk());
        verify(audit).record(eq("fake-ops"), eq("T-FAKE"), eq(OpsAudit.Action.MODULE_POLICY_CHANGE),
                eq("고객사 payroll.READONLY_DAYS 90→(기본값)"), any());
    }

    @Test
    void 잘못된_값은_400_없는_고객사는_404_이고_감사_기록이_없다() throws Exception {
        when(policies.setDefault("payroll", "READONLY_DAYS", "abc", "fake-ops"))
                .thenThrow(new ModulePolicies.InvalidException("읽기 전용 기간은 0~3650일로 입력해 주세요"));
        mvc.perform(putValue("/api/ops/module-policies/payroll/READONLY_DAYS", "{\"value\":\"abc\"}", opsSession()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
        when(policies.setTenant("T-NONE", "payroll", "READONLY_DAYS", "1", "fake-ops"))
                .thenThrow(new ModulePolicies.NotFoundException("고객사를 찾을 수 없어요"));
        mvc.perform(putValue("/api/ops/tenants/T-NONE/module-policies/payroll/READONLY_DAYS", "{\"value\":\"1\"}",
                opsSession())).andExpect(status().isNotFound());
        verifyNoInteractions(audit);
    }

    @Test
    void 정책_키와_값_검사() {
        assertThat(ModulePolicies.modules()).doesNotContain(TenantModules.HR, TenantModules.HOME)
                .contains(TenantModules.PAYROLL, TenantModules.ATTENDANCE);
        assertThat(ModulePolicies.keys(TenantModules.PAYROLL)).contains(ModulePolicies.EXPORT_WITHOUT_PAYROLL);
        assertThat(ModulePolicies.keys(TenantModules.ATTENDANCE)).doesNotContain(ModulePolicies.EXPORT_WITHOUT_PAYROLL);
    }

    @Test
    void 저장_형식_검사는_서비스가_한다() {
        ModulePolicies real = new ModulePolicies(null);
        assertThatThrownBy(() -> real.setTenant("T", TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, "3651", "x"))
                .isInstanceOf(ModulePolicies.InvalidException.class);
        assertThatThrownBy(() -> real.setTenant("T", TenantModules.PAYROLL, ModulePolicies.EXPORT_WITHOUT_PAYROLL, "yes", "x"))
                .isInstanceOf(ModulePolicies.InvalidException.class);
        assertThatThrownBy(() -> real.setTenant("T", TenantModules.PAYROLL, ModulePolicies.SENSITIVE_AFTER_READONLY, "WIPE", "x"))
                .isInstanceOf(ModulePolicies.InvalidException.class);
        assertThatThrownBy(() -> real.setTenant("T", TenantModules.SYSTEM, ModulePolicies.READONLY_DAYS, "1", "x"))
                .isInstanceOf(ModulePolicies.NotFoundException.class);
    }
}
