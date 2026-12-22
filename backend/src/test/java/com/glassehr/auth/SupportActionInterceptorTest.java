package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalController;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import java.lang.reflect.Method;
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
 * 지원 전환 중 변경 요청 기록(#198, docs/support-login-design.md 4.1). 인터셉터 한 곳에서 GET·HEAD·OPTIONS 를 뺀
 * 요청을 결과와 함께 남기고, 전환이 아닐 때는 기록 경로를 아예 부르지 않는지 본다.
 */
class SupportActionInterceptorTest {

    private static final String IP = "127.0.0.1";

    private final AuthUser actor = new AuthUser("T001", "C001", "C001", "boss", 1L, Set.of("HR"),
            EnumSet.of(Permission.USER_SUPPORT_LOGIN, Permission.EMP_READ_ALL, Permission.EMP_WRITE), Set.of(), IP);
    private final AuthUser subject = new AuthUser("T001", "C001", "C001", "emp1", 5L, Set.of("EMPLOYEE"),
            EnumSet.of(Permission.EMP_READ_SELF), Set.of(), IP).withSupport(new SupportContext(77L, "boss", 1L, "관리자예시",
                    "사원예시", LocalDateTime.of(2026, 12, 3, 10, 30)));

    private SupportSessionGate gate;
    private SupportActionSink sink;
    private AuthInterceptor interceptor;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        AuthUserResolver resolver = mock(AuthUserResolver.class);
        gate = mock(SupportSessionGate.class);
        sink = mock(SupportActionSink.class);
        TenantModuleResolver modules = mock(TenantModuleResolver.class);
        when(modules.enabledModules(any())).thenReturn(Set.copyOf(TenantModules.ALL));
        when(resolver.resolve("C001", "boss", "C001", IP)).thenReturn(Optional.of(actor));
        when(gate.subjectFor(actor, 77L, IP)).thenReturn(Optional.of(subject));
        interceptor = new AuthInterceptor(resolver, mock(PrivacyAccessLogger.class), modules, false, gate, sink);
        session = new MockHttpSession();
        session.setAttribute(AuthInterceptor.SESSION_LOGIN_ID, "boss");
        session.setAttribute(AuthInterceptor.SESSION_ENTER_CD, "C001");
        session.setAttribute(AuthInterceptor.SESSION_CURRENT_ENTER_CD, "C001");
        session.setAttribute(AuthInterceptor.SESSION_TENANT_ID, "T001");
    }

    private void startSupport() {
        session.setAttribute(AuthInterceptor.SESSION_SUPPORT_ID, 77L);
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

    /** preHandle 을 통과시키고 응답 상태·예외로 afterCompletion 까지 부른다. */
    private MockHttpServletRequest run(String method, int status, Exception ex) throws Exception {
        MockHttpServletRequest req = request(method);
        MockHttpServletResponse res = new MockHttpServletResponse();
        HandlerMethod h = handler(AuthController.class, "me");
        assertThat(interceptor.preHandle(req, res, h)).isTrue();
        res.setStatus(status);
        interceptor.afterCompletion(req, res, h, ex);
        return req;
    }

    @Test
    void 공개_비밀번호_재설정은_익명으로_허용하고_지원_전환_중에는_차단하고_기록한다() throws Exception {
        HandlerMethod confirm = handler(PasswordResetController.class, "confirm");
        MockHttpServletRequest anonymous = request("POST");
        anonymous.setSession(null);
        assertThat(interceptor.preHandle(anonymous, new MockHttpServletResponse(), confirm)).isTrue();

        startSupport();
        MockHttpServletRequest req = request("POST");
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(req, res, confirm)).isFalse();
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains(AuthInterceptor.SUPPORT_BLOCKED);
        verify(sink).record(eq(subject), same(req), eq(403), eq(true));
    }

    @Test
    void 전환_중_변경_요청은_결과와_함께_기록된다() throws Exception {
        startSupport();
        for (String m : new String[] {"POST", "PUT", "PATCH", "DELETE"}) {
            MockHttpServletRequest req = run(m, 200, null);
            verify(sink).record(eq(subject), same(req), eq(200), eq(false));
        }
    }

    @Test
    void 전환_중_실패와_처리되지_않은_예외도_기록된다() throws Exception {
        startSupport();
        MockHttpServletRequest bad = run("PUT", 400, null);
        verify(sink).record(eq(subject), same(bad), eq(400), eq(false));
        MockHttpServletRequest boom = run("POST", 200, new IllegalStateException("x"));
        verify(sink).record(eq(subject), same(boom), eq(500), eq(false));
    }

    @Test
    void 전환_중_막는_동작으로_거부한_요청도_BLOCKED_로_기록된다() throws Exception {
        startSupport();
        MockHttpServletRequest req = request("POST");
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(interceptor.preHandle(req, res, handler(ApprovalController.class, "approve"))).isFalse();
        verify(sink).record(eq(subject), same(req), eq(403), eq(true));
    }

    @Test
    void 전환_중_조회_요청은_기록하지_않는다() throws Exception {
        startSupport();
        for (String m : new String[] {"GET", "HEAD", "OPTIONS"}) {
            run(m, 200, null);
        }
        verify(sink, never()).record(any(), any(), anyInt(), anyBoolean());
    }

    @Test
    void 전환이_아니면_변경_요청도_이_기록이_생기지_않는다() throws Exception {
        run("POST", 200, null);
        run("DELETE", 500, new IllegalStateException("x"));
        MockHttpServletRequest req = request("POST");
        MockHttpServletResponse res = new MockHttpServletResponse();
        interceptor.preHandle(req, res, handler(ApprovalController.class, "approve"));
        assertThat(res.getContentAsString()).doesNotContain(AuthInterceptor.SUPPORT_BLOCKED); // 전환이 아니면 막지 않는다
        verify(sink, never()).record(any(), any(), anyInt(), anyBoolean());
    }
}
