package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.glassehr.code.CommonCodeController;
import com.glassehr.openapi.ApiKeyController;
import com.glassehr.tenant.TenantSettingController;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

/**
 * 시스템관리 화면 API 의 화면 권한 검사(#247, docs/menu-permission-design.md 3.4·5.1). API 키 화면(apiKeys)의
 * 조회(GET)·저장(POST)·삭제(DELETE)를 역할별 화면 권한에 따라 허용·거부한다. 기능 권한(API_KEY_MANAGE)은 함께 검사한다.
 */
class ScreenPermissionInterceptorTest {

    private static final Set<Permission> API_KEY = EnumSet.of(Permission.API_KEY_MANAGE);

    private static AuthUser user(Set<Permission> perms, Map<String, Set<ScreenAction>> screens) {
        return new AuthUser("T001", "C001", "C001", "custom1", null, Set.of("CUSTOM"), perms, Set.of(), "127.0.0.1", null,
                screens);
    }

    private static Method method(Class<?> c, String name) {
        return Arrays.stream(c.getDeclaredMethods()).filter(m -> m.getName().equals(name)).findFirst().orElseThrow();
    }

    /** preHandle 결과 상태(통과하면 200). */
    private static int call(AuthUser u, Object controller, String methodName, String http) throws Exception {
        AuthInterceptor it = new AuthInterceptor((home, login, current, ip) -> Optional.of(u),
                mock(PrivacyAccessLogger.class), new TestAuthUsers.TestTenantModules(), true);
        MockHttpServletRequest req = new MockHttpServletRequest(http, "/api/test");
        req.addHeader(AuthInterceptor.ACTOR_ID_HEADER, u.loginId());
        MockHttpServletResponse res = new MockHttpServletResponse();
        boolean ok = it.preHandle(req, res, new HandlerMethod(controller, method(controller.getClass(), methodName)));
        if (!ok) {
            assertThat(res.getStatus()).isEqualTo(403);
            return 403;
        }
        return 200;
    }

    private static int apiKeys(AuthUser u, String methodName, String http) throws Exception {
        return call(u, new ApiKeyController(null), methodName, http);
    }

    @Test
    void 조회만_있으면_목록은_되고_발급_폐기는_403() throws Exception {
        AuthUser u = user(API_KEY, Map.of("apiKeys", EnumSet.of(ScreenAction.VIEW)));
        assertThat(apiKeys(u, "list", "GET")).isEqualTo(200);
        assertThat(apiKeys(u, "calls", "GET")).isEqualTo(200);
        assertThat(apiKeys(u, "issue", "POST")).isEqualTo(403);
        assertThat(apiKeys(u, "revoke", "DELETE")).isEqualTo(403);
    }

    @Test
    void 저장까지_있으면_발급은_되고_폐기는_403() throws Exception {
        AuthUser u = user(API_KEY, Map.of("apiKeys", EnumSet.of(ScreenAction.VIEW, ScreenAction.WRITE)));
        assertThat(apiKeys(u, "issue", "POST")).isEqualTo(200);
        assertThat(apiKeys(u, "revoke", "DELETE")).isEqualTo(403);
    }

    @Test
    void 삭제까지_있으면_모두_된다() throws Exception {
        AuthUser u = user(API_KEY, Map.of("apiKeys", EnumSet.allOf(ScreenAction.class)));
        assertThat(apiKeys(u, "list", "GET")).isEqualTo(200);
        assertThat(apiKeys(u, "issue", "POST")).isEqualTo(200);
        assertThat(apiKeys(u, "revoke", "DELETE")).isEqualTo(200);
    }

    @Test
    void 화면_권한이_없으면_기능_권한이_있어도_조회부터_403() throws Exception {
        AuthUser u = user(API_KEY, Map.of("codes", EnumSet.allOf(ScreenAction.class)));
        assertThat(apiKeys(u, "list", "GET")).isEqualTo(403);
        MockHttpServletResponse res = new MockHttpServletResponse();
        AuthInterceptor it = new AuthInterceptor((h, l, c, ip) -> Optional.of(u), mock(PrivacyAccessLogger.class),
                new TestAuthUsers.TestTenantModules(), true);
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/admin/api-keys");
        req.addHeader(AuthInterceptor.ACTOR_ID_HEADER, "custom1");
        it.preHandle(req, res, new HandlerMethod(new ApiKeyController(null), method(ApiKeyController.class, "list")));
        assertThat(res.getContentAsString()).contains(AuthInterceptor.SCREEN_REJECT);
    }

    @Test
    void 화면_권한이_있어도_기능_권한이_없으면_403() throws Exception {
        AuthUser u = user(Set.of(), Map.of("apiKeys", EnumSet.allOf(ScreenAction.class)));
        assertThat(apiKeys(u, "list", "GET")).isEqualTo(403);
        assertThat(apiKeys(u, "issue", "POST")).isEqualTo(403);
    }

    @Test
    void 여러_화면이_쓰는_고객사_설정은_한_화면의_저장_권한이면_된다() throws Exception {
        TenantSettingController settings = new TenantSettingController(null);
        for (String screen : Set.of("enterSettings", "enterCompanies")) {
            AuthUser u = user(Set.of(Permission.ENTER_COMPANY_MANAGE), Map.of(screen, EnumSet.allOf(ScreenAction.class)));
            assertThat(call(u, settings, "update", "PUT")).isEqualTo(200);
        }
    }

    @Test
    void 일반_공통코드_변경은_근태코드_화면_권한만으로는_할_수_없다() throws Exception {
        CommonCodeController codes = new CommonCodeController(null, null);
        Set<Permission> codeWrite = EnumSet.of(Permission.CODE_WRITE);
        AuthUser attendanceOnly = user(codeWrite, Map.of("attendanceCodes", EnumSet.allOf(ScreenAction.class)));
        AuthUser codesOnly = user(codeWrite, Map.of("codes", EnumSet.allOf(ScreenAction.class)));
        assertThat(call(codesOnly, codes, "create", "POST")).isEqualTo(200);
        assertThat(call(codesOnly, codes, "update", "PUT")).isEqualTo(200);
        assertThat(call(codesOnly, codes, "delete", "DELETE")).isEqualTo(200);
        assertThat(call(attendanceOnly, codes, "create", "POST")).isEqualTo(403);
        assertThat(call(attendanceOnly, codes, "update", "PUT")).isEqualTo(403);
        assertThat(call(attendanceOnly, codes, "delete", "DELETE")).isEqualTo(403);
        assertThat(call(attendanceOnly, codes, "createGroup", "POST")).isEqualTo(403);
        AuthUser viewOnly = user(codeWrite, Map.of("codes", EnumSet.of(ScreenAction.VIEW)));
        assertThat(call(viewOnly, codes, "create", "POST")).isEqualTo(403);
    }

    @Test
    void 예외_표시한_공통_조회는_화면_권한이_없어도_된다() throws Exception {
        AuthUser u = user(Set.of(), Map.of());
        assertThat(call(u, new CommonCodeController(null, null), "activeCodes", "GET")).isEqualTo(200);
        assertThat(call(u, new CommonCodeController(null, null), "codes", "GET")).isEqualTo(200);
    }
}
