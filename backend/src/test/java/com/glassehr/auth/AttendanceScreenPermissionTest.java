package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.glassehr.attendance.HolidayController;
import com.glassehr.attendance.LaborAgreementController;
import com.glassehr.attendance.PunchController;
import com.glassehr.attendance.WorkPatternController;
import com.glassehr.code.AttendanceCodeController;
import com.glassehr.familyleave.FamilyLeaveController;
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
 * 근태 화면 API 의 화면 권한 검사(#249, docs/menu-permission-design.md 3.4·5.1). 휴일·육아휴직·근태코드·서면합의·
 * 근무유형·출퇴근의 조회·저장·삭제를 역할별 화면 권한에 따라 허용·거부한다. 기능 권한(EMP_WRITE 등)은 함께 검사하므로
 * 여기 사용자는 기능 권한을 모두 갖고 화면 권한만 바꾼다. 기존 역할 동작이 그대로인지는 {@link ControllerScreenCoverageTest}.
 */
class AttendanceScreenPermissionTest {

    private static final Set<Permission> WORK_PERMS =
            EnumSet.of(Permission.EMP_WRITE, Permission.EMP_READ_ALL, Permission.CODE_WRITE);
    private static final Set<ScreenAction> VIEW = EnumSet.of(ScreenAction.VIEW);
    private static final Set<ScreenAction> WRITE = EnumSet.of(ScreenAction.VIEW, ScreenAction.WRITE);
    private static final Set<ScreenAction> ALL = EnumSet.allOf(ScreenAction.class);

    private static AuthUser user(Map<String, Set<ScreenAction>> screens) {
        return new AuthUser("T001", "C001", "C001", "custom1", 1L, Set.of("CUSTOM"), WORK_PERMS, Set.of(), "127.0.0.1",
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
    void 휴일_달력_조회만_있으면_등록_삭제는_403_저장이면_등록만_삭제까지면_모두() throws Exception {
        HolidayController c = new HolidayController(null);
        AuthUser view = user(Map.of("holidays", VIEW));
        assertThat(call(view, c, "year", "GET")).isEqualTo(200);
        assertThat(call(view, c, "company", "POST")).isEqualTo(403);
        assertThat(call(view, c, "importCsv", "POST")).isEqualTo(403);
        assertThat(call(view, c, "delete", "DELETE")).isEqualTo(403);

        AuthUser write = user(Map.of("holidays", WRITE));
        assertThat(call(write, c, "company", "POST")).isEqualTo(200);
        assertThat(call(write, c, "substitute", "POST")).isEqualTo(200);
        assertThat(call(write, c, "delete", "DELETE")).isEqualTo(403);

        AuthUser all = user(Map.of("holidays", ALL));
        assertThat(call(all, c, "delete", "DELETE")).isEqualTo(200);
    }

    @Test
    void 육아휴직_승인은_저장_취소는_삭제_권한() throws Exception {
        FamilyLeaveController c = new FamilyLeaveController(null);
        AuthUser view = user(Map.of("familyLeaves", VIEW));
        assertThat(call(view, c, "search", "GET")).isEqualTo(200);
        assertThat(call(view, c, "create", "POST")).isEqualTo(403);
        assertThat(call(view, c, "approve", "POST")).isEqualTo(403);

        AuthUser write = user(Map.of("familyLeaves", WRITE));
        assertThat(call(write, c, "approve", "POST")).isEqualTo(200);
        assertThat(call(write, c, "reject", "POST")).isEqualTo(200);
        assertThat(call(write, c, "cancel", "POST")).as("취소는 삭제(설계 3.4)").isEqualTo(403);

        assertThat(call(user(Map.of("familyLeaves", ALL)), c, "cancel", "POST")).isEqualTo(200);
        assertThat(call(user(Map.of("attendanceClosing", ALL)), c, "approve", "POST"))
                .as("근태 마감 화면은 휴직 조회만 함께 쓴다").isEqualTo(403);
        assertThat(call(user(Map.of("attendanceClosing", VIEW)), c, "search", "GET")).isEqualTo(200);
    }

    @Test
    void 근태코드_변경은_근태코드_화면_권한_목록은_휴가_신청_화면도_된다() throws Exception {
        AttendanceCodeController c = new AttendanceCodeController(null);
        AuthUser leaves = user(Map.of("leaves", ALL));
        assertThat(call(leaves, c, "list", "GET")).isEqualTo(200);
        assertThat(call(leaves, c, "create", "POST")).isEqualTo(403);
        assertThat(call(leaves, c, "delete", "DELETE")).isEqualTo(403);

        AuthUser write = user(Map.of("attendanceCodes", WRITE));
        assertThat(call(write, c, "create", "POST")).isEqualTo(200);
        assertThat(call(write, c, "update", "PUT")).isEqualTo(200);
        assertThat(call(write, c, "delete", "DELETE")).isEqualTo(403);
        assertThat(call(user(Map.of("attendanceCodes", ALL)), c, "delete", "DELETE")).isEqualTo(200);
        assertThat(call(user(Map.of()), c, "list", "GET")).isEqualTo(403);
    }

    @Test
    void 서면합의는_휴일_달력_저장_권한으로_등록만_되고_수정_첨부삭제는_합의서_화면() throws Exception {
        LaborAgreementController c = new LaborAgreementController(null, null);
        AuthUser holidays = user(Map.of("holidays", WRITE));
        assertThat(call(holidays, c, "list", "GET")).isEqualTo(200);
        assertThat(call(holidays, c, "create", "POST")).isEqualTo(200);
        assertThat(call(holidays, c, "update", "PUT")).isEqualTo(403);
        assertThat(call(holidays, c, "types", "GET")).isEqualTo(403);

        AuthUser write = user(Map.of("agreements", WRITE));
        assertThat(call(write, c, "update", "PUT")).isEqualTo(200);
        assertThat(call(write, c, "upload", "POST")).isEqualTo(200);
        assertThat(call(write, c, "deleteFile", "DELETE")).isEqualTo(403);
        assertThat(call(user(Map.of("agreements", ALL)), c, "deleteFile", "DELETE")).isEqualTo(200);
    }

    @Test
    void 근무유형_등록은_저장_권한_검사와_목록은_화면과_무관하게_된다() throws Exception {
        WorkPatternController c = new WorkPatternController(null, null);
        AuthUser none = user(Map.of());
        assertThat(call(none, c, "list", "GET")).as("여러 화면 공통 목록(예외 표시)").isEqualTo(200);
        assertThat(call(none, c, "check", "POST")).as("저장 없는 검사(예외 표시)").isEqualTo(200);
        assertThat(call(none, c, "create", "POST")).isEqualTo(403);

        assertThat(call(user(Map.of("workPatterns", VIEW)), c, "create", "POST")).isEqualTo(403);
        assertThat(call(user(Map.of("workPatterns", WRITE)), c, "create", "POST")).isEqualTo(200);
        assertThat(call(user(Map.of("workPatterns", WRITE)), c, "delete", "DELETE")).isEqualTo(403);
        assertThat(call(user(Map.of("workPatterns", ALL)), c, "delete", "DELETE")).isEqualTo(200);
    }

    @Test
    void 출퇴근은_오늘_근무나_홈_화면_중_하나면_된다() throws Exception {
        PunchController c = new PunchController(null);
        assertThat(call(user(Map.of("home", ALL)), c, "punch", "POST")).isEqualTo(200);
        assertThat(call(user(Map.of("attendance", WRITE)), c, "punch", "POST")).isEqualTo(200);
        assertThat(call(user(Map.of("attendance", VIEW)), c, "today", "GET")).isEqualTo(200);
        assertThat(call(user(Map.of("attendance", VIEW)), c, "punch", "POST")).isEqualTo(403);
        assertThat(call(user(Map.of("leaves", ALL)), c, "today", "GET")).isEqualTo(403);
    }
}
