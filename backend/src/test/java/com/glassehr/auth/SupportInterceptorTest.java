package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalController;
import com.glassehr.message.MessageController;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.method.HandlerMethod;

/**
 * 지원 전환 중 요청 처리(#197, docs/support-login-design.md 2.2·2.4·3.2). 인터셉터 한 곳에서
 * 막는 동작은 403, 끝난 전환은 요청을 실행하지 않고 전환 표시를 지워 다음 요청부터 관리자 본인으로 돌아가는지 본다.
 */
class SupportInterceptorTest {

    private static final String IP = "127.0.0.1";

    private final AuthUser actor = new AuthUser("T001", "C001", "C001", "boss", 1L, Set.of("HR"),
            EnumSet.of(Permission.USER_SUPPORT_LOGIN, Permission.EMP_READ_ALL, Permission.EMP_WRITE), Set.of(), IP);
    private final AuthUser subject = new AuthUser("T001", "C001", "C001", "emp1", 5L, Set.of("EMPLOYEE"),
            EnumSet.of(Permission.EMP_READ_SELF), Set.of(), IP).withSupport(new SupportContext(77L, "boss", 1L, "관리자예시",
                    "사원예시", LocalDateTime.of(2026, 12, 3, 10, 30)));

    private AuthUserResolver resolver;
    private SupportSessionGate gate;
    private AuthInterceptor interceptor;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        resolver = mock(AuthUserResolver.class);
        gate = mock(SupportSessionGate.class);
        TenantModuleResolver modules = mock(TenantModuleResolver.class);
        when(modules.enabledModules(any())).thenReturn(Set.copyOf(TenantModules.ALL));
        when(resolver.resolve("C001", "boss", "C001", IP)).thenReturn(Optional.of(actor));
        interceptor = new AuthInterceptor(resolver, mock(PrivacyAccessLogger.class), modules, false, gate);
        session = new MockHttpSession();
        session.setAttribute(AuthInterceptor.SESSION_LOGIN_ID, "boss");
        session.setAttribute(AuthInterceptor.SESSION_ENTER_CD, "C001");
        session.setAttribute(AuthInterceptor.SESSION_CURRENT_ENTER_CD, "C001");
        session.setAttribute(AuthInterceptor.SESSION_TENANT_ID, "T001");
    }

    private static HandlerMethod handler(Class<?> type, String name) {
        Method m = Arrays.stream(type.getDeclaredMethods()).filter(x -> x.getName().equals(name)).findFirst().orElseThrow();
        return new HandlerMethod(mock(type), m);
    }

    private MockHttpServletRequest request(String method) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, "/api/x");
        req.setSession(session);
        req.setRemoteAddr(IP);
        req.addHeader(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
        return req;
    }

    private static String body(MockHttpServletResponse res) throws Exception {
        return res.getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void 전환_중이면_요청_주체는_대상자다() throws Exception {
        session.setAttribute(AuthInterceptor.SESSION_SUPPORT_ID, 77L);
        when(gate.subjectFor(actor, 77L, IP)).thenReturn(Optional.of(subject));
        MockHttpServletRequest req = request("GET");

        assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), handler(AuthController.class, "me"))).isTrue();
        assertThat(((AuthUser) req.getAttribute(AuthInterceptor.ATTR)).loginId()).isEqualTo("emp1");
    }

    @Test
    void 전환_중_막는_동작은_권한이_있어도_403과_안내_문구() throws Exception {
        session.setAttribute(AuthInterceptor.SESSION_SUPPORT_ID, 77L);
        when(gate.subjectFor(actor, 77L, IP)).thenReturn(Optional.of(subject));
        for (HandlerMethod h : new HandlerMethod[] {handler(ApprovalController.class, "approve"),
            handler(ApprovalController.class, "reject"), handler(MessageController.class, "threads"),
            // #200: 관리자는 전환 중 대상자의 대화방·지원 전환 알림 메시지를 볼 수 없다(목록·메시지·읽음 모두 403)
            handler(MessageController.class, "messages"), handler(MessageController.class, "read"),
            handler(MessageController.class, "send"), handler(LoginController.class, "switchEnter")}) {
            MockHttpServletResponse res = new MockHttpServletResponse();
            assertThat(interceptor.preHandle(request("POST"), res, h)).as(h.getMethod().getName()).isFalse();
            assertThat(res.getStatus()).isEqualTo(403);
            assertThat(body(res)).contains(AuthInterceptor.SUPPORT_BLOCKED).contains(AuthInterceptor.SUPPORT_BLOCKED_MESSAGE);
        }
    }

    @Test
    void 전환이_아니면_막는_동작도_평소대로_권한_검사만_한다() throws Exception {
        MockHttpServletRequest req = request("GET");
        assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), handler(MessageController.class, "threads")))
                .isTrue();
        assertThat(((AuthUser) req.getAttribute(AuthInterceptor.ATTR)).loginId()).isEqualTo("boss");
        verify(gate, never()).subjectFor(any(), anyLong(), anyString());
    }

    @Test
    void 만료된_전환은_요청을_실행하지_않고_다음_요청부터_관리자_본인이다() throws Exception {
        session.setAttribute(AuthInterceptor.SESSION_SUPPORT_ID, 77L);
        when(gate.subjectFor(actor, 77L, IP)).thenReturn(Optional.empty()); // 만료로 EXPIRED 처리됨
        MockHttpServletResponse first = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(request("GET"), first, handler(AuthController.class, "me"))).isFalse();
        assertThat(first.getStatus()).isEqualTo(409);
        assertThat(body(first)).contains(AuthInterceptor.SUPPORT_ENDED);
        assertThat(session.getAttribute(AuthInterceptor.SESSION_SUPPORT_ID)).isNull();
        assertThat(session.getAttribute(AuthInterceptor.SESSION_LOGIN_ID)).isEqualTo("boss");

        MockHttpServletRequest next = request("GET");
        assertThat(interceptor.preHandle(next, new MockHttpServletResponse(), handler(AuthController.class, "me"))).isTrue();
        assertThat(((AuthUser) next.getAttribute(AuthInterceptor.ATTR)).loginId()).isEqualTo("boss");
        assertThat(((AuthUser) next.getAttribute(AuthInterceptor.ATTR)).support()).isNull();
    }

    @Test
    void 전환_검사가_없는_환경에서_전환_표시가_있으면_세션을_끊는다() throws Exception {
        session.setAttribute(AuthInterceptor.SESSION_SUPPORT_ID, 77L);
        TenantModuleResolver modules = mock(TenantModuleResolver.class);
        when(modules.enabledModules(any())).thenReturn(Set.copyOf(TenantModules.ALL));
        AuthInterceptor noGate = new AuthInterceptor(resolver, mock(PrivacyAccessLogger.class), modules, false);
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThat(noGate.preHandle(request("GET"), res, handler(AuthController.class, "me"))).isFalse();
        assertThat(res.getStatus()).isEqualTo(401);
        assertThat(session.isInvalid()).isTrue();
    }
}
