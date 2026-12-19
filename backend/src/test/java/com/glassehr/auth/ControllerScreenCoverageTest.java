package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.menu.ScreenCatalog;
import com.glassehr.ops.OpsApi;
import com.glassehr.tenant.TenantModules;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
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
 *   <li>아직 미적용 목록(ScreenCatalog.PENDING_CONTROLLERS)에 없는 컨트롤러의 모든 API 는 {@link Screen} 이나
 *       {@link ScreenExempt} 가 있어야 한다(없으면 서버가 기본 거부한다). 화면 id 는 ScreenCatalog 에 있어야 한다.</li>
 *   <li>시스템관리·설정 컨트롤러는 미적용 목록에 둘 수 없다(이 이슈의 필수 범위).</li>
 *   <li>기존 역할의 사용자는 지금 기능 권한({@link RequiresPermission})으로 부를 수 있는 API 를 화면 검사 뒤에도 그대로
 *       부를 수 있다(첫 배포에서 지금과 같게).</li>
 * </ul>
 */
class ControllerScreenCoverageTest {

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

    @Test
    void 미적용_목록_밖의_모든_API_는_화면_표시나_예외_표시가_있다() throws Exception {
        List<String> missing = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (Class<?> c : controllers()) {
            if (ScreenCatalog.PENDING_CONTROLLERS.contains(c.getSimpleName())) {
                continue;
            }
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
        assertThat(missing).as("@Screen 또는 @ScreenExempt 를 붙이거나(권장) 아직 미적용 목록에 넣는다").isEmpty();
        assertThat(unknown).as("ScreenCatalog 에 없는 화면 id").isEmpty();
    }

    @Test
    void 미적용_목록은_실제_컨트롤러이고_시스템관리_설정_컨트롤러는_없다() throws Exception {
        Map<String, Class<?>> byName = new LinkedHashMap<>();
        for (Class<?> c : controllers()) {
            byName.put(c.getSimpleName(), c);
        }
        assertThat(byName.keySet()).as("지운 컨트롤러는 미적용 목록에서도 뺀다").containsAll(ScreenCatalog.PENDING_CONTROLLERS);
        Set<String> systemPending = new TreeSet<>();
        for (String name : ScreenCatalog.PENDING_CONTROLLERS) {
            RequiresModule m = AnnotatedElementUtils.findMergedAnnotation(byName.get(name), RequiresModule.class);
            if (m != null && (TenantModules.SYSTEM.equals(m.value()) || TenantModules.SETTINGS.equals(m.value()))) {
                systemPending.add(name);
            }
        }
        assertThat(systemPending).as("시스템관리·설정 컨트롤러는 #247 에서 화면 표시를 단다").isEmpty();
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
