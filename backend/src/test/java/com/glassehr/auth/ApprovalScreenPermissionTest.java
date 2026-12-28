package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.glassehr.approval.ApprovalController;
import com.glassehr.dashboard.DashboardController;
import com.glassehr.form.FormController;
import com.glassehr.message.MessageController;
import com.glassehr.payroll.PayrollInputController;
import com.glassehr.target.TargetRuleController;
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
 * 전자결재·신청서·양식·급여 입력 원장·메시지·홈 API 의 화면 권한 검사(#250, docs/menu-permission-design.md 3.4·5.1).
 * 기능 권한(PAYROLL_CLOSE·EMP_READ_ALL 등)은 함께 검사하므로 여기 사용자는 기능 권한을 모두 갖고 화면 권한만 바꾼다.
 * 기존 역할 동작이 그대로인지는 {@link ControllerScreenCoverageTest}.
 */
class ApprovalScreenPermissionTest {

    private static final Set<Permission> PERMS =
            EnumSet.of(Permission.EMP_READ_ALL, Permission.CODE_WRITE, Permission.PAYROLL_CLOSE);
    private static final Set<ScreenAction> VIEW = EnumSet.of(ScreenAction.VIEW);
    private static final Set<ScreenAction> WRITE = EnumSet.of(ScreenAction.VIEW, ScreenAction.WRITE);
    private static final Set<ScreenAction> ALL = EnumSet.allOf(ScreenAction.class);

    private static AuthUser user(Map<String, Set<ScreenAction>> screens) {
        return user(PERMS, screens);
    }

    private static AuthUser user(Set<Permission> perms, Map<String, Set<ScreenAction>> screens) {
        return new AuthUser("T001", "C001", "C001", "custom1", 1L, Set.of("CUSTOM"), perms, Set.of(), "127.0.0.1",
                null, screens);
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

    @Test
    void 양식_조회만으로_사업장과_대상자_미리보기를_조회한다() throws Exception {
        TargetRuleController c = new TargetRuleController(null, null, null);
        AuthUser editor = user(Set.of(), Map.of("forms", WRITE));
        AuthUser viewer = user(Set.of(), Map.of("forms", VIEW));
        AuthUser other = user(Set.of(), Map.of("formRequests", ALL));
        for (AuthUser u : Set.of(editor, viewer)) {
            assertThat(call(u, c, "sites", "GET")).isEqualTo(200);
            assertThat(call(u, c, "preview", "POST")).isEqualTo(200);
        }
        assertThat(call(other, c, "sites", "GET")).isEqualTo(403);
        assertThat(call(other, c, "preview", "POST")).isEqualTo(403);
    }

    @Test
    void 결재_문서는_전자결재_조회로_보고_승인_반려_회수는_저장_권한() throws Exception {
        ApprovalController c = new ApprovalController(null, null);
        AuthUser view = user(Map.of("approvals", VIEW));
        for (String m : new String[] {"requestTypes", "inbox", "processed", "mine", "get"}) {
            assertThat(call(view, c, m, "GET")).as(m).isEqualTo(200);
        }
        for (String m : new String[] {"approve", "reject", "withdraw"}) {
            assertThat(call(view, c, m, "POST")).as(m).isEqualTo(403);
            assertThat(call(user(Map.of("approvals", WRITE)), c, m, "POST")).as(m).isEqualTo(200);
        }
        AuthUser none = user(Map.of());
        assertThat(call(none, c, "mine", "GET")).isEqualTo(403);
        assertThat(call(none, c, "get", "GET")).isEqualTo(403);
    }

    @Test
    void 결재함_내_차례는_홈_카드도_쓰지만_상세와_처리는_전자결재_화면만() throws Exception {
        ApprovalController c = new ApprovalController(null, null);
        AuthUser home = user(Map.of("home", ALL));
        assertThat(call(home, c, "inbox", "GET")).isEqualTo(200);
        assertThat(call(home, c, "get", "GET")).isEqualTo(403);
        assertThat(call(home, c, "approve", "POST")).isEqualTo(403);
    }

    @Test
    void 결재선_설정은_양식_관리_화면_권한이고_전자결재_권한으로는_안_된다() throws Exception {
        ApprovalController c = new ApprovalController(null, null);
        assertThat(call(user(Map.of("approvals", ALL)), c, "templates", "GET")).isEqualTo(403);
        assertThat(call(user(Map.of("forms", VIEW)), c, "templates", "GET")).isEqualTo(200);
        assertThat(call(user(Map.of("forms", VIEW)), c, "createTemplate", "POST")).isEqualTo(403);
        assertThat(call(user(Map.of("forms", WRITE)), c, "createTemplate", "POST")).isEqualTo(200);
        assertThat(call(user(Set.of(), Map.of("forms", WRITE)), c, "createTemplate", "POST"))
                .as("작업 권한 CODE_WRITE 는 화면 저장으로 옮겼다(설계 4장)").isEqualTo(200);
    }

    @Test
    void 양식은_조회_저장_삭제를_나눠_검사하고_작업_권한_없이도_화면_권한이면_된다() throws Exception {
        FormController c = new FormController(null, null);
        AuthUser view = user(Set.of(), Map.of("forms", VIEW));
        assertThat(call(view, c, "forms", "GET")).isEqualTo(200);
        assertThat(call(view, c, "versions", "GET")).isEqualTo(200);
        assertThat(call(view, c, "usages", "GET")).isEqualTo(200);
        assertThat(call(view, c, "payItems", "GET")).isEqualTo(200);
        assertThat(call(view, c, "requests", "GET")).isEqualTo(200);
        assertThat(call(view, c, "create", "POST")).isEqualTo(403);
        assertThat(call(view, c, "update", "PUT")).isEqualTo(403);
        assertThat(call(view, c, "createVersion", "POST")).isEqualTo(403);
        assertThat(call(view, c, "cancel", "POST")).as("승인 후 취소(#298)는 양식 저장 권한").isEqualTo(403);

        AuthUser write = user(Set.of(), Map.of("forms", WRITE));
        assertThat(call(write, c, "cancel", "POST")).isEqualTo(200);
        assertThat(call(write, c, "create", "POST")).isEqualTo(200);
        assertThat(call(write, c, "update", "PUT")).isEqualTo(200);
        assertThat(call(write, c, "createVersion", "POST")).isEqualTo(200);
        assertThat(call(write, c, "delete", "DELETE")).isEqualTo(403);
        assertThat(call(user(Set.of(), Map.of("forms", ALL)), c, "delete", "DELETE")).isEqualTo(200);

        assertThat(call(user(Map.of("formRequests", ALL)), c, "forms", "GET"))
                .as("신청서 화면은 양식 관리 API 를 못 쓴다").isEqualTo(403);
    }

    @Test
    void 신청서는_신청서_화면_조회로_보고_제출은_저장_권한() throws Exception {
        FormController c = new FormController(null, null);
        AuthUser view = user(Set.of(), Map.of("formRequests", VIEW));
        assertThat(call(view, c, "available", "GET")).isEqualTo(200);
        assertThat(call(view, c, "mine", "GET")).isEqualTo(200);
        assertThat(call(view, c, "get", "GET")).isEqualTo(200);
        assertThat(call(view, c, "submit", "POST")).isEqualTo(403);
        assertThat(call(user(Set.of(), Map.of("formRequests", WRITE)), c, "submit", "POST")).isEqualTo(200);
        assertThat(call(user(Map.of("forms", ALL)), c, "submit", "POST")).isEqualTo(403);
    }

    @Test
    void 급여_입력_원장은_조회_입력_취소를_나누고_PAYROLL_CLOSE_도_함께_본다() throws Exception {
        PayrollInputController c = new PayrollInputController(null, null, null, null);
        AuthUser view = user(Map.of("payrollInputs", VIEW));
        assertThat(call(view, c, "list", "GET")).isEqualTo(200);
        assertThat(call(view, c, "period", "GET")).as("급여 월 단계(#287)").isEqualTo(200);
        assertThat(call(view, c, "manual", "POST")).isEqualTo(403);
        assertThat(call(view, c, "collectCompLeave", "POST")).isEqualTo(403);

        AuthUser write = user(Map.of("payrollInputs", WRITE));
        assertThat(call(write, c, "manual", "POST")).isEqualTo(200);
        assertThat(call(write, c, "collectCompLeave", "POST")).isEqualTo(200);
        assertThat(call(write, c, "cancel", "POST")).as("취소는 삭제(설계 3.4)").isEqualTo(403);
        assertThat(call(user(Map.of("payrollInputs", ALL)), c, "cancel", "POST")).isEqualTo(200);

        assertThat(call(user(Set.of(), Map.of("payrollInputs", ALL)), c, "list", "GET"))
                .as("기능 권한 PAYROLL_CLOSE 가 없으면 화면 권한이 있어도 거부").isEqualTo(403);
    }

    @Test
    void 급여대장_조회와_내려받기는_PAYROLL_CLOSE_와_급여_차수_화면_권한이_있어야_한다() throws Exception {
        // #420: 권한 없는 사용자는 급여대장·엑셀 내려받기를 못 한다.
        com.glassehr.payroll.PayRunController c = new com.glassehr.payroll.PayRunController(null, null, null, null);
        AuthUser ok = user(Map.of("payRuns", VIEW));
        assertThat(call(ok, c, "ledger", "GET")).isEqualTo(200);
        assertThat(call(ok, c, "exportLedger", "GET")).isEqualTo(200);
        for (AuthUser denied : Set.of(user(Set.of(Permission.EMP_READ_ALL), Map.of("payRuns", ALL)),
                user(Map.of("payrollInputs", ALL)), user(Set.of(), Map.of()))) {
            assertThat(call(denied, c, "ledger", "GET")).isEqualTo(403);
            assertThat(call(denied, c, "exportLedger", "GET")).isEqualTo(403);
        }
    }

    @Test
    void 메시지는_조회로_대화를_보고_보내기_읽음은_저장_권한() throws Exception {
        MessageController c = new MessageController(null);
        AuthUser view = user(Set.of(), Map.of("messages", VIEW));
        assertThat(call(view, c, "threads", "GET")).isEqualTo(200);
        assertThat(call(view, c, "messages", "GET")).isEqualTo(200);
        assertThat(call(view, c, "send", "POST")).isEqualTo(403);
        assertThat(call(view, c, "read", "POST")).isEqualTo(403);
        AuthUser write = user(Set.of(), Map.of("messages", WRITE));
        assertThat(call(write, c, "send", "POST")).isEqualTo(200);
        assertThat(call(write, c, "read", "POST")).isEqualTo(200);
        assertThat(call(user(Map.of("home", ALL)), c, "threads", "GET")).isEqualTo(403);
    }

    @Test
    void 홈_요약은_홈_화면_조회와_사원_조회_범위가_둘_다_있어야_한다() throws Exception {
        DashboardController c = new DashboardController(null);
        assertThat(call(user(Map.of("home", VIEW)), c, "summary", "GET")).isEqualTo(200);
        assertThat(call(user(Map.of("approvals", ALL)), c, "summary", "GET")).isEqualTo(403);
        assertThat(call(user(Set.of(Permission.EMP_READ_SELF), Map.of("home", VIEW)), c, "summary", "GET"))
                .as("일반 사원은 지금처럼 403").isEqualTo(403);
    }
}
