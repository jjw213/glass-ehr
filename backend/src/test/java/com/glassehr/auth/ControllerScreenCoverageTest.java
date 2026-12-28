package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.approval.ApprovalController;
import com.glassehr.menu.ScreenCatalog;
import com.glassehr.ops.OpsApi;
import com.glassehr.payroll.SocialInsuranceAdminController;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 화면 표시 누락 검사(#247, docs/menu-permission-design.md 5.1).
 * <ul>
 *   <li>모든 컨트롤러의 모든 API 는 {@link Screen} 이나 {@link ScreenExempt} 가 있어야 한다(없으면 서버가 기본 거부한다).
 *       화면 id 는 ScreenCatalog 에 있어야 한다. 단계 적용 목록은 #252 에서 없앴다(전체 필수).</li>
 *   <li>화면 목록의 화면은 모두 어떤 API 의 {@link Screen} 에 나와야 한다(서버 API 가 없는 화면은 이유와 함께 예외, #252).</li>
 *   <li>기존 역할의 사용자는 지금 기능 권한({@link RequiresPermission})으로 부를 수 있는 API 를 화면 검사 뒤에도 그대로
 *       부를 수 있다(첫 배포에서 지금과 같게).</li>
 * </ul>
 */
class ControllerScreenCoverageTest {

    @Test
    void 신청_유형은_양식_관리나_결재_화면에서_조회할_수_있다() throws Exception {
        Method method = ApprovalController.class.getMethod("requestTypes", AuthUser.class);
        for (String screen : List.of("forms", "approvals", "home")) {
            AuthUser user = new AuthUser("T", "E", "E", "tester", null, Set.of(), Set.of(), Set.of(),
                    "127.0.0.1", null, Map.of(screen, Set.of(ScreenAction.VIEW)));
            assertThat(AuthInterceptor.screenAllowed(ApprovalController.class, method, "GET", user))
                    .as(screen).isEqualTo(!screen.equals("home"));
        }
    }

    @Test
    void 휴직_제안은_사원_급여_정보나_사회보험_화면의_쓰기_권한으로_적용한다() throws Exception {
        var controller = SocialInsuranceAdminController.class;
        Method method = controller.getMethod("acceptLeave", long.class, AuthUser.class);
        for (String screen : List.of("payEmpInfo", "socialInsurance", "home")) {
            for (ScreenAction action : List.of(ScreenAction.WRITE, ScreenAction.VIEW)) {
                AuthUser user = new AuthUser("T", "E", "E", "tester", null, Set.of(), Set.of(), Set.of(),
                        "127.0.0.1", null, Map.of(screen, Set.of(action)));
                assertThat(AuthInterceptor.screenAllowed(controller, method, "POST", user))
                        .as("%s %s", screen, action)
                        .isEqualTo(action == ScreenAction.WRITE && !screen.equals("home"));
            }
        }
    }

    record Endpoint(Class<?> controller, Method method, String httpMethod) {
        String name() {
            return controller.getSimpleName() + "." + method.getName() + " " + httpMethod;
        }
    }

    /** 운영 코드(target/classes)의 @RestController. 테스트 전용 컨트롤러는 뺀다. */
    static List<Class<?>> controllers() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> out = new ArrayList<>();
        for (var bd : scan.findCandidateComponents("com.glassehr")) {
            Class<?> c = Class.forName(bd.getBeanClassName());
            String loc = c.getProtectionDomain().getCodeSource().getLocation().toString();
            if (!loc.contains("test-classes")) {
                out.add(c);
            }
        }
        assertThat(out).hasSizeGreaterThan(30);
        return out;
    }

    /** 고객사 사용자 API(운영자 API·공개 API 제외). 매핑에 HTTP 메서드가 없으면 GET·POST 둘 다로 본다. */
    static List<Endpoint> endpoints(Class<?> c) {
        List<Endpoint> out = new ArrayList<>();
        if (AnnotatedElementUtils.hasAnnotation(c, OpsApi.class)) {
            return out;
        }
        for (Method m : c.getDeclaredMethods()) {
            RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
            if (rm == null || m.isSynthetic() || m.isAnnotationPresent(PublicApi.class) || !underApi(c, rm)) {
                continue;
            }
            List<String> methods = rm.method().length == 0 ? List.of("GET", "POST")
                    : Arrays.stream(rm.method()).map(Enum::name).toList();
            for (String hm : methods) {
                out.add(new Endpoint(c, m, hm));
            }
        }
        return out;
    }

    /** AuthInterceptor 가 도는 경로(/api/**, AuthWebConfig)인가. Open API(/open-api, API 키 인증)는 아니다. */
    private static boolean underApi(Class<?> c, RequestMapping rm) {
        RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(c, RequestMapping.class);
        String prefix = base == null || base.path().length == 0 ? "" : base.path()[0];
        String path = prefix + (rm.path().length == 0 ? "" : rm.path()[0]);
        return path.startsWith("/api/") || path.equals("/api");
    }

    /** 메서드 표시가 클래스 표시보다 앞선다(AuthInterceptor.screenAllowed 와 같은 순서). 예외 표시면 null. */
    private static Screen screenOf(Endpoint e) {
        if (AnnotatedElementUtils.hasAnnotation(e.method(), ScreenExempt.class)) {
            return null;
        }
        Screen s = AnnotatedElementUtils.findMergedAnnotation(e.method(), Screen.class);
        if (s == null && !AnnotatedElementUtils.hasAnnotation(e.controller(), ScreenExempt.class)) {
            s = AnnotatedElementUtils.findMergedAnnotation(e.controller(), Screen.class);
        }
        return s;
    }

    /**
     * 서버 API 가 없는 화면(이유). 화면 목록의 나머지 화면은 모두 어떤 API 의 {@link Screen} 에 나와야 한다.
     * API 가 생기면 여기서 뺀다(테스트가 알려 준다).
     */
    static final Map<String, String> SCREENS_WITHOUT_API = Map.of(
            "payroll", "급여명세서 서버 API 가 아직 없다(#250)",
            "targetRules", "대상자 조건 API 는 양식 화면과 같이 쓰는 공통 조회라 @ScreenExempt(TargetRuleController, #247)");

    @Test
    void 모든_API_는_화면_표시나_예외_표시가_있다() throws Exception {
        List<String> missing = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (Class<?> c : controllers()) {
            for (Endpoint e : endpoints(c)) {
                ScreenExempt ex = AnnotatedElementUtils.findMergedAnnotation(e.method(), ScreenExempt.class);
                Screen s = AnnotatedElementUtils.findMergedAnnotation(e.method(), Screen.class);
                if (ex == null && s == null) {
                    ex = AnnotatedElementUtils.findMergedAnnotation(c, ScreenExempt.class);
                    s = AnnotatedElementUtils.findMergedAnnotation(c, Screen.class);
                }
                if (ex == null && s == null) {
                    missing.add(e.name());
                } else if (ex != null) {
                    if (ex.value().isBlank()) {
                        unknown.add(e.name() + " 예외 이유 없음");
                    }
                } else {
                    if (s.value().length == 0) {
                        unknown.add(e.name() + " 화면 없음");
                    }
                    for (String id : s.value()) {
                        if (!ScreenCatalog.contains(id)) {
                            unknown.add(e.name() + " → " + id);
                        }
                    }
                }
            }
        }
        assertThat(missing).as("@Screen 또는 @ScreenExempt 를 붙인다(표시 없는 API 는 서버가 기본 거부한다)").isEmpty();
        assertThat(unknown).as("ScreenCatalog 에 없는 화면 id").isEmpty();
    }

    @Test
    void 화면_목록의_화면은_모두_API_표시가_있고_API_표시의_화면은_모두_화면_목록에_있다() throws Exception {
        Set<String> marked = new TreeSet<>();
        Set<String> unknown = new TreeSet<>();
        for (Class<?> c : controllers()) {
            for (Endpoint e : endpoints(c)) {
                Screen s = screenOf(e);
                if (s == null) {
                    continue;
                }
                for (String id : s.value()) {
                    marked.add(id);
                    if (!ScreenCatalog.contains(id)) {
                        unknown.add(e.name() + " → " + id);
                    }
                }
            }
        }
        Set<String> catalog = new TreeSet<>();
        ScreenCatalog.ALL.forEach(d -> catalog.add(d.id()));
        Set<String> noApi = new TreeSet<>(catalog);
        noApi.removeAll(marked);
        noApi.removeAll(SCREENS_WITHOUT_API.keySet());
        Set<String> staleNoApi = new TreeSet<>(SCREENS_WITHOUT_API.keySet());
        staleNoApi.retainAll(marked);
        Set<String> notScreens = new TreeSet<>(SCREENS_WITHOUT_API.keySet());
        notScreens.removeAll(catalog);

        assertThat(unknown).as("API 표시의 화면 id 가 ScreenCatalog(nav.ts)에 없다").isEmpty();
        assertThat(noApi).as("화면은 있는데 그 화면을 표시한 API 가 없다(표시를 달거나 SCREENS_WITHOUT_API 에 이유와 함께)")
                .isEmpty();
        assertThat(staleNoApi).as("API 가 생긴 화면은 SCREENS_WITHOUT_API 에서 뺀다").isEmpty();
        assertThat(notScreens).as("SCREENS_WITHOUT_API 에 화면 목록에 없는 id").isEmpty();
    }

    @Test
    void 단계_적용_미적용_목록은_없다() {
        // 설계 5.1: 마지막 적용 이슈(#252)에서 목록을 없앴다. 다시 생기면 표시 없는 API 가 검사를 건너뛴다.
        assertThat(Arrays.stream(ScreenCatalog.class.getDeclaredFields()).map(java.lang.reflect.Field::getName))
                .doesNotContain("PENDING_CONTROLLERS");
    }

    /** 기존 역할의 사용자: 테스트 계정(기본 역할 조합)과 V013 이후 역할 하나씩(+EMPLOYEE). */
    static List<AuthUser> existingUsers() {
        List<AuthUser> users = new ArrayList<>();
        for (String id : List.of("hr1", "pay1", "admin1", "group1", "emp1", "head1", "record1")) {
            users.add(TestAuthUsers.find(id, "127.0.0.1").orElseThrow());
        }
        for (String role : TestAuthUsers.v011Matrix().keySet()) {
            users.add(TestAuthUsers.user("r-" + role, null, new java.util.HashSet<>(List.of(role, AuthUser.ROLE_EMPLOYEE)),
                    Set.of(), "127.0.0.1"));
        }
        return users;
    }

    // #248 전환 전 작업 권한을 기준으로 첫 배포 호환성을 검증한다. 조직도 조회는 원래 로그인만 필요했다.
    private static Permission[] previousPermissions(Endpoint e, RequiresPermission rp) {
        if (rp.value().length != 0) {
            return rp.value();
        }
        return switch (e.controller().getSimpleName()) {
            case "OrgController" -> e.method().getName().equals("tree")
                    ? rp.value() : new Permission[] {Permission.ORG_WRITE};
            case "AppointmentController", "EmployeeController", "EmployeeImportController",
                    "DataImportController", "RetirementController" -> new Permission[] {Permission.EMP_WRITE};
            // #250 양식·결재선 API 의 CODE_WRITE 를 forms 화면 권한으로 옮겼다.
            case "FormController" -> e.method().getName().matches("available|submit|mine|get")
                    ? rp.value() : new Permission[] {Permission.CODE_WRITE};
            case "ApprovalController" -> e.method().getName().matches("templates|createTemplate")
                    ? new Permission[] {Permission.CODE_WRITE} : rp.value();
            default -> rp.value();
        };
    }

    @Test
    void 기존_사용자는_지금_기능_권한으로_부르던_API_를_화면_검사_뒤에도_부른다() throws Exception {
        List<String> broken = new ArrayList<>();
        int checked = 0;
        for (Class<?> c : controllers()) {
            for (Endpoint e : endpoints(c)) {
                RequiresPermission rp = AnnotatedElementUtils.findMergedAnnotation(e.method(), RequiresPermission.class);
                if (rp == null) {
                    continue;
                }
                Permission[] previous = previousPermissions(e, rp);
                for (AuthUser u : existingUsers()) {
                    if (previous.length == 0 || u.hasAny(previous)) {
                        checked++;
                        if (!AuthInterceptor.screenAllowed(c, e.method(), e.httpMethod(), u)) {
                            broken.add(e.name() + " ← " + u.loginId() + " " + u.roles());
                        }
                    }
                }
            }
        }
        assertThat(checked).isPositive();
        assertThat(broken).as("첫 배포 초기값 규칙(ScreenCatalog.Rule)이나 @Screen 표시가 지금 권한보다 좁다").isEmpty();
    }
}
