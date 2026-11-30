package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.TestAuthUsers;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 회사 코드 확인 API(#153). 서브도메인 기본 도메인은 비워 두어(운영 Funnel 주소와 같음) 회사 코드로 식별한다.
 * 실패 3번이면 제한, 응답 최소 시간은 80ms 로 줄여 띄운다.
 */
@WebMvcTest(controllers = {TenantCodeController.class, EnterCompanyController.class}, properties = {
        "glassehr.saas.base-domain=", "glassehr.saas.code-check-max-failures=3",
        "glassehr.saas.code-check-min-duration=80ms"})
@Import({TestAuthUsers.class, TenantIdentifier.class, TenantCodeThrottle.class})
class TenantCodeControllerTest {

    private static final long MIN_MS = 80;

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private TenantRepository tenants;

    @MockitoBean
    private EnterCompanyRepository companies;

    @BeforeEach
    void setUp() {
        Tenant t = mock(Tenant.class);
        when(t.getTenantId()).thenReturn("T002");
        when(t.getTenantName()).thenReturn("예시고객사 B");
        when(tenants.findBySlug(any())).thenReturn(Optional.empty());
        when(tenants.findBySlug("demo-b")).thenReturn(Optional.of(t));
        when(tenants.findById("T002")).thenReturn(Optional.of(t));
    }

    private static MockHttpServletRequestBuilder code(String json, String ip) {
        return post("/api/auth/tenant").header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .contentType(MediaType.APPLICATION_JSON).content(json).with(r -> {
                    r.setRemoteAddr(ip);
                    return r;
                });
    }

    private static String text(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void 회사_코드를_확인하면_고객사_이름을_주고_세션에만_두어_그_고객사_법인_목록을_받는다() throws Exception {
        MockHttpSession s = new MockHttpSession();
        mvc.perform(code("{\"code\":\"  Demo-B \"}", "10.0.0.1").session(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantName").value("예시고객사 B"))
                .andExpect(jsonPath("$.source").value("CODE"))
                .andExpect(jsonPath("$.tenantId").doesNotExist());
        assertThat(s.getAttribute(TenantIdentifier.SESSION_PRE_LOGIN_TENANT)).isEqualTo("T002");
        mvc.perform(get("/api/auth/tenant").session(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantName").value("예시고객사 B"));
        mvc.perform(get("/api/enter-companies").session(s)).andExpect(status().isOk());

        // 지우면 다시 미식별(법인 목록 400).
        mvc.perform(delete("/api/auth/tenant").session(s)
                .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/tenant").session(s)).andExpect(status().isNoContent());
        mvc.perform(get("/api/enter-companies").session(s)).andExpect(status().isBadRequest());
    }

    @Test
    void 기본_도메인을_비우면_Host_를_보지_않고_회사_코드로만_식별한다() throws Exception {
        mvc.perform(get("/api/enter-companies").with(r -> {
            r.setServerName("demo-b.glass-hr.example");
            return r;
        })).andExpect(status().isBadRequest());
        mvc.perform(get("/api/auth/tenant").with(r -> {
            r.setServerName("demo-b.glass-hr.example");
            return r;
        })).andExpect(status().isNoContent());
    }

    @Test
    void 없는_코드와_형식_오류는_같은_응답이고_있는_코드와_응답_시간이_최소_시간_이상으로_같다() throws Exception {
        long t0 = System.nanoTime();
        MvcResult unknown = mvc.perform(code("{\"code\":\"no-such\"}", "10.0.0.2")).andExpect(status().isNotFound())
                .andReturn();
        long unknownMs = (System.nanoTime() - t0) / 1_000_000;
        MvcResult badFormat = mvc.perform(code("{\"code\":\"!!\"}", "10.0.0.2")).andExpect(status().isNotFound())
                .andReturn();
        assertThat(text(unknown)).isEqualTo(text(badFormat)).contains(TenantCodeController.NOT_FOUND_MESSAGE);
        assertThat(unknown.getRequest().getSession(false)).isNull();

        long t1 = System.nanoTime();
        mvc.perform(code("{\"code\":\"demo-b\"}", "10.0.0.3")).andExpect(status().isOk());
        long foundMs = (System.nanoTime() - t1) / 1_000_000;
        assertThat(unknownMs).isGreaterThanOrEqualTo(MIN_MS);
        assertThat(foundMs).isGreaterThanOrEqualTo(MIN_MS);
    }

    @Test
    void 같은_IP_가_연속으로_틀리면_맞는_코드도_429로_막고_다른_IP_는_영향이_없다() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(code("{\"code\":\"guess-" + i + "\"}", "10.0.0.9")).andExpect(status().isNotFound());
        }
        MvcResult blocked = mvc.perform(code("{\"code\":\"demo-b\"}", "10.0.0.9"))
                .andExpect(status().isTooManyRequests()).andReturn();
        assertThat(text(blocked)).doesNotContain("예시고객사 B");
        mvc.perform(code("{\"code\":\"demo-b\"}", "10.0.0.10")).andExpect(status().isOk());
    }

    @Test
    void CSRF_헤더가_없으면_403() throws Exception {
        mvc.perform(post("/api/auth/tenant").contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"demo-b\"}"))
                .andExpect(status().isForbidden());
    }
}
