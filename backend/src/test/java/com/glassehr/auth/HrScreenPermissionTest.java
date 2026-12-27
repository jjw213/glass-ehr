package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentController;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.appointment.AppointmentException;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.dataimport.DataImportController;
import com.glassehr.employee.EmployeeController;
import com.glassehr.employee.EmployeeImportController;
import com.glassehr.org.OrgController;
import com.glassehr.retirement.RetirementController;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.method.HandlerMethod;

/**
 * 인사 화면(인사정보·조직도·인사발령·퇴직 처리) API 의 화면 권한 검사(#248, docs/menu-permission-design.md 3.4·5.1).
 * 조회(GET)·저장(POST·PUT)·삭제(DELETE, 취소·부서 폐지·가져오기 되돌리기)를 화면 권한에 따라 허용·거부한다.
 * 조회 시 데이터 범위 권한은 별도로 검사한다. 기존 역할 동작 보존은 ControllerScreenCoverageTest.
 */
class HrScreenPermissionTest {

    private static final Set<Permission> HR_PERMS = EnumSet.of(Permission.EMP_READ_ALL, Permission.EMP_WRITE,
            Permission.ORG_WRITE);
    private static final Set<ScreenAction> VIEW = EnumSet.of(ScreenAction.VIEW);
    private static final Set<ScreenAction> WRITE = EnumSet.of(ScreenAction.VIEW, ScreenAction.WRITE);
    private static final Set<ScreenAction> ALL = EnumSet.allOf(ScreenAction.class);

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

    @Test
    void 삭제만_가능하면_가져오기_목록과_되돌리기만_허용한다() throws Exception {
        AuthUser d = user(Set.of(), Map.of("people", Set.of(ScreenAction.VIEW, ScreenAction.DELETE)));
        for (Object controller : List.of(IMPORT, new DataImportController(null, List.of(), null))) {
            assertThat(call(d, controller, "batches", "GET")).isEqualTo(200);
            assertThat(call(d, controller, "undo", "POST")).isEqualTo(200);
            assertThat(call(d, controller, "template", "GET")).isEqualTo(403);
            assertThat(call(d, controller, "preview", "POST")).isEqualTo(403);
            assertThat(call(d, controller, "confirm", "POST")).isEqualTo(403);
        }
    }

    private static final EmployeeController EMP = new EmployeeController(null, null, null);
    private static final EmployeeImportController IMPORT = new EmployeeImportController(null, null);
    private static final OrgController ORG = new OrgController(null, null);
    private static final AppointmentController APPT = new AppointmentController(null, null);
    private static final RetirementController RET = new RetirementController(null);

    @Test
    void 기존_작업_권한_없이_화면별_저장과_삭제가_가능하다() throws Exception {
        AuthUser u = user(Set.of(), Map.of("org", ALL, "people", ALL, "appointments", ALL, "retirements", WRITE));
        assertThat(call(u, ORG, "create", "POST")).isEqualTo(200);
        assertThat(call(u, ORG, "change", "PUT")).isEqualTo(200);
        assertThat(call(u, ORG, "close", "POST")).isEqualTo(200);
        assertThat(call(u, EMP, "update", "PUT")).isEqualTo(200);
        assertThat(call(u, IMPORT, "confirm", "POST")).isEqualTo(200);
        assertThat(call(u, APPT, "confirm", "POST")).isEqualTo(200);
        assertThat(call(u, APPT, "cancel", "POST")).isEqualTo(200);
        assertThat(call(u, RET, "register", "POST")).isEqualTo(200);
        assertThat(call(u, APPT, "search", "GET")).isEqualTo(403);
    }

    @Test
    void 인사정보_조회만_있으면_조회는_되고_등록_수정_가져오기는_403() throws Exception {
        AuthUser u = user(HR_PERMS, Map.of("people", VIEW));
        assertThat(call(u, EMP, "get", "GET")).isEqualTo(200);
        assertThat(call(u, EMP, "create", "POST")).isEqualTo(403);
        assertThat(call(u, EMP, "update", "PUT")).isEqualTo(403);
        assertThat(call(u, EMP, "retire", "POST")).isEqualTo(403);
        assertThat(call(u, IMPORT, "preview", "POST")).isEqualTo(403);
        assertThat(call(u, IMPORT, "batches", "GET")).isEqualTo(403);
    }

    @Test
    void 인사정보_저장이면_등록_가져오기는_되고_되돌리기는_삭제가_있어야_한다() throws Exception {
        AuthUser w = user(HR_PERMS, Map.of("people", WRITE));
        assertThat(call(w, EMP, "create", "POST")).isEqualTo(200);
        assertThat(call(w, EMP, "update", "PUT")).isEqualTo(200);
        assertThat(call(w, IMPORT, "confirm", "POST")).isEqualTo(200);
        assertThat(call(w, IMPORT, "undo", "POST")).isEqualTo(403);
        AuthUser d = user(HR_PERMS, Map.of("people", ALL));
        assertThat(call(d, IMPORT, "undo", "POST")).isEqualTo(200);
    }

    @Test
    void 기존_작업_권한_없이_인사정보_조회만_있으면_등록과_되돌리기는_403() throws Exception {
        AuthUser u = user(Set.of(Permission.EMP_READ_ALL), Map.of("people", VIEW));
        assertThat(call(u, EMP, "create", "POST")).isEqualTo(403);
        assertThat(call(u, IMPORT, "undo", "POST")).isEqualTo(403);
        AuthUser w = user(u.permissions(), Map.of("people", WRITE));
        assertThat(call(w, EMP, "create", "POST")).isEqualTo(200);
        assertThat(call(w, IMPORT, "undo", "POST")).isEqualTo(403);
        AuthUser d = user(u.permissions(), Map.of("people", ALL));
        assertThat(call(d, IMPORT, "undo", "POST")).isEqualTo(200);
    }

    @Test
    void 기록_가져오기는_저장_되돌리기는_삭제_기록_조회는_전체조회도_필요하다() throws Exception {
        DataImportController records = new DataImportController(null, List.of(), null);
        AuthUser v = user(HR_PERMS, Map.of("people", VIEW));
        AuthUser w = user(Set.of(), Map.of("people", WRITE));
        AuthUser d = user(Set.of(), Map.of("people", ALL));
        for (var endpoint : Map.of("template", "GET", "preview", "POST", "confirm", "POST", "batches", "GET").entrySet()) {
            assertThat(call(v, records, endpoint.getKey(), endpoint.getValue())).isEqualTo(403);
            assertThat(call(w, records, endpoint.getKey(), endpoint.getValue())).isEqualTo(200);
        }
        assertThat(call(w, records, "undo", "POST")).isEqualTo(403);
        assertThat(call(d, records, "undo", "POST")).isEqualTo(200);
        assertThat(call(v, records, "importedRecords", "GET")).isEqualTo(200);
        assertThat(call(d, records, "importedRecords", "GET")).isEqualTo(403);
    }

    @Test
    void 조직도_조회_저장_폐지는_조회_저장_삭제_권한을_따른다() throws Exception {
        AuthUser v = user(HR_PERMS, Map.of("org", VIEW));
        assertThat(call(v, ORG, "create", "POST")).isEqualTo(403);
        assertThat(call(v, ORG, "change", "PUT")).isEqualTo(403);
        AuthUser w = user(HR_PERMS, Map.of("org", WRITE));
        assertThat(call(w, ORG, "create", "POST")).isEqualTo(200);
        assertThat(call(w, ORG, "change", "PUT")).isEqualTo(200);
        assertThat(call(w, ORG, "close", "POST")).isEqualTo(403);
        AuthUser d = user(HR_PERMS, Map.of("org", ALL));
        assertThat(call(d, ORG, "close", "POST")).isEqualTo(200);
        AuthUser other = user(HR_PERMS, Map.of("people", ALL));
        assertThat(call(other, ORG, "create", "POST")).isEqualTo(403);
    }

    @Test
    void 일반_발령은_저장으로_취소_발령은_삭제로만_확정한다() throws Exception {
        AuthUser writer = user(HR_PERMS, Map.of("appointments", WRITE));
        AuthUser deleter = user(Set.of(Permission.EMP_READ_ALL),
                Map.of("appointments", Set.of(ScreenAction.VIEW, ScreenAction.DELETE)));
        AppointmentService service = mock(AppointmentService.class);
        AppointmentController controller = new AppointmentController(service, null);
        assertThat(call(deleter, controller, "confirm", "POST")).isEqualTo(200);
        AppointmentView normal = mock(AppointmentView.class);
        AppointmentView cancellation = mock(AppointmentView.class);
        when(normal.cancelOfApptId()).thenReturn(null);
        when(cancellation.cancelOfApptId()).thenReturn(1L);
        when(service.get(writer.enterCd(), 1L)).thenReturn(normal);
        when(service.get(deleter.enterCd(), 2L)).thenReturn(cancellation);

        assertThatThrownBy(() -> controller.confirm(1L, deleter))
                .isInstanceOfSatisfying(AppointmentException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        assertThatThrownBy(() -> controller.confirm(2L, writer))
                .isInstanceOfSatisfying(AppointmentException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        controller.confirm(1L, writer);
        controller.confirm(2L, deleter);
        verify(service).confirm(writer.enterCd(), 1L);
        verify(service).confirm(deleter.enterCd(), 2L);
    }

    @Test
    void 인사발령_저장은_등록_확정_삭제권한은_취소_삭제() throws Exception {
        AuthUser v = user(HR_PERMS, Map.of("appointments", VIEW));
        assertThat(call(v, APPT, "search", "GET")).isEqualTo(200);
        assertThat(call(v, APPT, "create", "POST")).isEqualTo(403);
        assertThat(call(v, APPT, "bulk", "POST")).isEqualTo(403);
        AuthUser w = user(HR_PERMS, Map.of("appointments", WRITE));
        assertThat(call(w, APPT, "create", "POST")).isEqualTo(200);
        assertThat(call(w, APPT, "update", "PUT")).isEqualTo(200);
        assertThat(call(w, APPT, "confirm", "POST")).isEqualTo(200);
        assertThat(call(w, APPT, "cancel", "POST")).isEqualTo(403);
        assertThat(call(w, APPT, "delete", "DELETE")).isEqualTo(403);
        AuthUser d = user(HR_PERMS, Map.of("appointments", ALL));
        assertThat(call(d, APPT, "cancel", "POST")).isEqualTo(200);
        assertThat(call(d, APPT, "delete", "DELETE")).isEqualTo(200);
    }

    @Test
    void 퇴직_처리_저장은_퇴직_화면_권한이_있어야_한다() throws Exception {
        AuthUser v = user(HR_PERMS, Map.of("retirements", VIEW));
        assertThat(call(v, RET, "get", "GET")).isEqualTo(200);
        assertThat(call(v, RET, "template", "GET")).isEqualTo(200);
        assertThat(call(v, RET, "register", "POST")).isEqualTo(403);
        assertThat(call(v, RET, "updateChecklist", "PUT")).isEqualTo(403);
        assertThat(call(v, RET, "issue", "POST")).isEqualTo(403);
        AuthUser w = user(HR_PERMS, Map.of("retirements", WRITE));
        assertThat(call(w, RET, "register", "POST")).isEqualTo(200);
        assertThat(call(w, RET, "updateChecklist", "PUT")).isEqualTo(200);
        assertThat(call(w, RET, "issue", "POST")).isEqualTo(200);
        AuthUser peopleOnly = user(HR_PERMS, Map.of("people", ALL));
        assertThat(call(peopleOnly, RET, "register", "POST")).isEqualTo(403);
    }

    @Test
    void 여러_화면이_쓰는_발령_퇴직_조회는_인사정보_조회로도_된다() throws Exception {
        AuthUser u = user(EnumSet.of(Permission.EMP_READ_ALL), Map.of("people", VIEW));
        assertThat(call(u, APPT, "listByEmployee", "GET")).isEqualTo(200);
        assertThat(call(u, APPT, "allLeavePeriods", "GET")).isEqualTo(200);
        assertThat(call(u, RET, "get", "GET")).isEqualTo(200);
        assertThat(call(u, RET, "certificates", "GET")).isEqualTo(200);
        AuthUser none = user(EnumSet.of(Permission.EMP_READ_ALL), Map.of("codes", ALL));
        assertThat(call(none, APPT, "search", "GET")).isEqualTo(403);
        assertThat(call(none, RET, "get", "GET")).isEqualTo(403);
        assertThat(call(none, EMP, "get", "GET")).isEqualTo(403);
    }

    @Test
    void 부트스트랩_사원_목록_조직도는_홈_조회만으로_된다() throws Exception {
        AuthUser u = user(EnumSet.of(Permission.EMP_READ_SELF), Map.of("home", VIEW));
        assertThat(call(u, EMP, "list", "GET")).isEqualTo(200);
        assertThat(call(u, ORG, "tree", "GET")).isEqualTo(200);
    }
}
