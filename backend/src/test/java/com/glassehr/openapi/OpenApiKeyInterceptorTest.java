package com.glassehr.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.openapi.ApiKeyService.Authentication;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

/** Open API 키 검사(#203): 401(없는·폐기 키)·403(범위 밖·꺼진 모듈)·429(한도)·감사 기록. */
class OpenApiKeyInterceptorTest {

    private static final String KEY = "gk_abcdefghijkl_" + "x".repeat(43);

    private ApiKeyService keys;
    private TenantModuleResolver modules;
    private OpenApiKeyInterceptor interceptor;

    @BeforeEach
    void setUp() {
        keys = mock(ApiKeyService.class);
        modules = mock(TenantModuleResolver.class);
        when(modules.enabledModules("T001")).thenReturn(Set.of(TenantModules.HR, TenantModules.ATTENDANCE));
        when(modules.enabledModules("T002")).thenReturn(Set.of(TenantModules.HR));
        interceptor = new OpenApiKeyInterceptor(keys, modules,
                new ApiKeyRateLimiter(Clock.fixed(Instant.parse("2026-12-03T00:00:10Z"), ZoneOffset.UTC)));
    }

    private static HandlerMethod handler(String name) throws Exception {
        Method m = Arrays.stream(OpenApiV1Controller.class.getMethods()).filter(x -> x.getName().equals(name)).findFirst()
                .orElseThrow();
        return new HandlerMethod(new OpenApiV1Controller(mock(OpenApiQueryService.class)), m);
    }

    private void keyIs(String tenantId, int limit, ApiKeyScope... scopes) {
        ApiKeyPrincipal p = new ApiKeyPrincipal(7L, tenantId, "C001", EnumSet.copyOf(Arrays.asList(scopes)), limit);
        when(keys.authenticate(KEY)).thenReturn(new Authentication(p, 7L, tenantId, "C001", "OK"));
    }

    private MockHttpServletResponse call(String handlerName, String auth) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/open-api/v1/x");
        if (auth != null) {
            req.addHeader("Authorization", auth);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        HandlerMethod handler = handler(handlerName);
        if (interceptor.preHandle(req, res, handler)) {
            interceptor.afterCompletion(req, res, handler, null);
        }
        return res;
    }

    @Test
    void 키가_없거나_모르는_키면_401이고_기록하지_않는다() throws Exception {
        when(keys.authenticate(any())).thenReturn(Authentication.unknown());
        assertThat(call("employees", null).getStatus()).isEqualTo(401);
        assertThat(call("employees", "Bearer nope").getStatus()).isEqualTo(401);
        verify(keys, never()).logCall(anyLong(), any(), any(), any(), any(), anyInt(), any(), any(), any());
    }

    @Test
    void 폐기된_키는_401이고_REVOKED로_기록한다() throws Exception {
        when(keys.authenticate(KEY)).thenReturn(new Authentication(null, 7L, "T001", "C001", "REVOKED"));
        MockHttpServletResponse res = call("employees", "Bearer " + KEY);
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(res.getHeader("WWW-Authenticate")).isEqualTo("Bearer");
        verify(keys).logCall(eq(7L), eq("T001"), eq("C001"), eq("GET"), anyString(), eq(401), eq("REVOKED"), isNull(),
                any());
    }

    @Test
    void 범위_밖_API는_403이다() throws Exception {
        keyIs("T001", 60, ApiKeyScope.ORG_READ);
        assertThat(call("employees", "Bearer " + KEY).getStatus()).isEqualTo(403);
        verify(keys).logCall(eq(7L), any(), any(), any(), any(), eq(403), eq("SCOPE_DENIED"), any(), any());
        assertThat(call("departments", "Bearer " + KEY).getStatus()).isEqualTo(200);
    }

    @Test
    void 고객사가_끈_모듈의_API는_범위가_있어도_403이다() throws Exception {
        keyIs("T002", 60, ApiKeyScope.ATTENDANCE_READ, ApiKeyScope.EMPLOYEE_READ);
        MockHttpServletResponse res = call("attendanceMonthly", "Bearer " + KEY);
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains(OpenApiKeyInterceptor.MODULE_REJECT);
        assertThat(call("employees", "Bearer " + KEY).getStatus()).isEqualTo(200);
    }

    @Test
    void 키별_분당_한도를_넘으면_429다() throws Exception {
        keyIs("T001", 2, ApiKeyScope.ORG_READ);
        assertThat(call("departments", "Bearer " + KEY).getStatus()).isEqualTo(200);
        assertThat(call("departments", "Bearer " + KEY).getStatus()).isEqualTo(200);
        MockHttpServletResponse res = call("departments", "Bearer " + KEY);
        assertThat(res.getStatus()).isEqualTo(429);
        verify(keys).logCall(eq(7L), any(), any(), any(), any(), eq(429), eq("RATE_LIMITED"), any(), any());
    }

    @Test
    void Open_API_메서드는_모두_범위와_모듈을_가진다() {
        for (Method m : OpenApiV1Controller.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(org.springframework.web.bind.annotation.GetMapping.class)) {
                RequiresScope s = m.getAnnotation(RequiresScope.class);
                assertThat(s).as(m.getName()).isNotNull();
                assertThat(m.getAnnotation(com.glassehr.auth.RequiresModule.class).value()).as(m.getName())
                        .isEqualTo(s.value().module());
            }
        }
    }

    private static long anyLong() {
        return org.mockito.ArgumentMatchers.anyLong();
    }
}
