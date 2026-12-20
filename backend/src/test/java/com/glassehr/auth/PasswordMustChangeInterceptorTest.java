package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.glassehr.openapi.ApiKeyController;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.method.HandlerMethod;

/** 관리자가 정해 준 비밀번호로 들어온 세션(#256)은 내 정보·내 비밀번호 변경 말고는 403 PASSWORD_CHANGE_REQUIRED. */
class PasswordMustChangeInterceptorTest {

    private static final AuthUser U = new AuthUser("T001", "C001", "C001", "u1", null, Set.of("ADMIN"),
            EnumSet.of(Permission.API_KEY_MANAGE), Set.of(), "127.0.0.1", null,
            Map.of("apiKeys", EnumSet.allOf(ScreenAction.class)));

    private static Method method(Class<?> c, String name) {
        return Arrays.stream(c.getDeclaredMethods()).filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
    }

    private static MockHttpServletResponse call(boolean mustChange, Object controller, String methodName, String http)
            throws Exception {
        AuthInterceptor it = new AuthInterceptor((home, login, current, ip) -> Optional.of(U),
                mock(PrivacyAccessLogger.class), new TestAuthUsers.TestTenantModules(), false);
        MockHttpServletRequest req = new MockHttpServletRequest(http, "/api/test");
        req.addHeader(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(AuthInterceptor.SESSION_LOGIN_ID, "u1");
        session.setAttribute(AuthInterceptor.SESSION_ENTER_CD, "C001");
        session.setAttribute(AuthInterceptor.SESSION_CURRENT_ENTER_CD, "C001");
        session.setAttribute(AuthInterceptor.SESSION_TENANT_ID, "T001");
        if (mustChange) {
            session.setAttribute(AuthInterceptor.SESSION_PASSWORD_MUST_CHANGE, Boolean.TRUE);
        }
        req.setSession(session);
        MockHttpServletResponse res = new MockHttpServletResponse();
        if (it.preHandle(req, res, new HandlerMethod(controller, method(controller.getClass(), methodName)))) {
            res.setStatus(200);
        }
        return res;
    }

    @Test
    void 변경_강제_세션은_다른_API가_403이고_코드로_구분한다() throws Exception {
        MockHttpServletResponse res = call(true, new ApiKeyController(null), "list", "GET");
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains(AuthInterceptor.PASSWORD_CHANGE_REQUIRED);
        assertThat(call(true, new ApiKeyController(null), "issue", "POST").getStatus()).isEqualTo(403);
    }

    @Test
    void 변경_강제_세션도_내_정보와_비밀번호_변경은_된다() throws Exception {
        assertThat(call(true, new AuthController(null, null, null), "me", "GET").getStatus()).isEqualTo(200);
        assertThat(call(true, new MyPasswordController(null, null), "rule", "GET").getStatus()).isEqualTo(200);
        assertThat(call(true, new MyPasswordController(null, null), "change", "POST").getStatus()).isEqualTo(200);
    }

    @Test
    void 평소_세션은_그대로_통과한다() throws Exception {
        assertThat(call(false, new ApiKeyController(null), "list", "GET").getStatus()).isEqualTo(200);
    }
}
