package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.AuthUserResolver;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.tenant.TenantModuleResolver;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.method.HandlerMethod;

/** 운영자 세션과 고객사 세션이 서로의 API 를 열지 못하는지(#176). */
class OpsAuthInterceptorTest {

    private final OpsAccountService accounts = mock(OpsAccountService.class);
    private final OpsAuthInterceptor ops = new OpsAuthInterceptor(accounts);

    /** 고객사 API 예(로그인 컨트롤러의 me 같은 아무 메서드). */
    static class CustomerController {
        public void list() {
        }
    }

    private static HandlerMethod handler(Object bean, String name) throws Exception {
        for (var m : bean.getClass().getDeclaredMethods()) {
            if (m.getName().equals(name)) {
                return new HandlerMethod(bean, m);
            }
        }
        throw new IllegalArgumentException(name);
    }

    private static MockHttpSession customerSession() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(AuthInterceptor.SESSION_LOGIN_ID, "admin");
        s.setAttribute(AuthInterceptor.SESSION_ENTER_CD, "C001");
        s.setAttribute(AuthInterceptor.SESSION_CURRENT_ENTER_CD, "C001");
        s.setAttribute(AuthInterceptor.SESSION_TENANT_ID, "T001");
        return s;
    }

    private static MockHttpSession opsSession(String id) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(OpsAuthInterceptor.SESSION_OPS_LOGIN_ID, id);
        return s;
    }

    private OpsConsoleController console() {
        return new OpsConsoleController(null, null, null);
    }

    @Test
    void 고객사_세션으로_운영자_API를_부르면_401() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/ops/tenants");
        req.setSession(customerSession());
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(ops.preHandle(req, res, handler(console(), "tenants"))).isFalse();
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(req.getAttribute(OpsAuthInterceptor.ATTR)).isNull();
    }

    @Test
    void 세션_없이_운영자_API를_부르면_401() throws Exception {
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(ops.preHandle(new MockHttpServletRequest("GET", "/api/ops/tenants"), res,
                handler(console(), "tenants"))).isFalse();
        assertThat(res.getStatus()).isEqualTo(401);
    }

    @Test
    void 운영자_세션이면_통과하고_사용_중지된_운영자는_401() throws Exception {
        when(accounts.isActive("ops1")).thenReturn(true);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/ops/tenants");
        req.setSession(opsSession("ops1"));
        assertThat(ops.preHandle(req, new MockHttpServletResponse(), handler(console(), "tenants"))).isTrue();
        assertThat(req.getAttribute(OpsAuthInterceptor.ATTR)).isEqualTo(new OpsUser("ops1"));

        when(accounts.isActive("ops2")).thenReturn(false);
        MockHttpServletRequest gone = new MockHttpServletRequest("GET", "/api/ops/tenants");
        MockHttpSession s = opsSession("ops2");
        gone.setSession(s);
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(ops.preHandle(gone, res, handler(console(), "tenants"))).isFalse();
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(s.isInvalid()).isTrue();
    }

    @Test
    void 운영자_경로에_붙은_고객사_컨트롤러는_운영자_세션으로도_401() throws Exception {
        when(accounts.isActive("ops1")).thenReturn(true);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/ops/x");
        req.setSession(opsSession("ops1"));
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(ops.preHandle(req, res, handler(new CustomerController(), "list"))).isFalse();
        assertThat(res.getStatus()).isEqualTo(401);
    }

    @Test
    void 운영자_로그인은_세션_없이_되지만_CSRF_헤더는_필요하다() throws Exception {
        OpsAuthController auth = new OpsAuthController(accounts, null);
        MockHttpServletRequest noHeader = new MockHttpServletRequest("POST", "/api/ops/auth/login");
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(ops.preHandle(noHeader, res, handler(auth, "login"))).isFalse();
        assertThat(res.getStatus()).isEqualTo(403);

        MockHttpServletRequest ok = new MockHttpServletRequest("POST", "/api/ops/auth/login");
        ok.addHeader(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
        assertThat(ops.preHandle(ok, new MockHttpServletResponse(), handler(auth, "login"))).isTrue();
        // 로그인 외 운영자 API 는 세션이 필요하다
        MockHttpServletRequest me = new MockHttpServletRequest("GET", "/api/ops/auth/me");
        assertThat(ops.preHandle(me, new MockHttpServletResponse(), handler(auth, "me"))).isFalse();
    }

    @Test
    void 운영자_세션으로_고객사_업무_API를_부르면_401이고_운영자_컨트롤러는_고객사_검사가_늘_막는다() throws Exception {
        AuthUserResolver resolver = (enterCd, loginId, currentEnterCd, ip) -> Optional.empty();
        AuthInterceptor customer = new AuthInterceptor(resolver, mock(PrivacyAccessLogger.class),
                mock(TenantModuleResolver.class), false);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/employees");
        req.setSession(opsSession("ops1"));
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(customer.preHandle(req, res, handler(new CustomerController(), "list"))).isFalse();
        assertThat(res.getStatus()).isEqualTo(401);

        // 운영자 컨트롤러가 고객사 검사 경로로 들어와도(경로 실수) 고객사 세션으로 열리지 않는다.
        MockHttpServletRequest asCustomer = new MockHttpServletRequest("GET", "/api/tenants");
        asCustomer.setSession(customerSession());
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        assertThat(customer.preHandle(asCustomer, res2, handler(console(), "tenants"))).isFalse();
        assertThat(res2.getStatus()).isEqualTo(401);
    }
}
