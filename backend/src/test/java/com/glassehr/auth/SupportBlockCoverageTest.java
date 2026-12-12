package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 지원 전환 중 막는 동작 누락 검사(#197, docs/support-login-design.md 3.3).
 * <ul>
 *   <li>{@link #MUST_BLOCK}: 막아야 할 API(HTTP 메서드 + 경로). 목록의 API 가 {@link BlockedDuringSupport} 없이 있으면 실패,
 *       목록의 API 가 사라져도 실패(목록이 낡지 않게).</li>
 *   <li>경로 규칙: 새 API 가 목록에 없어도 승인·반려·회수, 비밀번호·로그인 정보 변경, 급여 확정, 메신저 경로면 표시가 있어야 한다.</li>
 * </ul>
 * 비밀번호 변경·급여 확정 API 는 아직 없다. 생기면 경로 규칙에 걸려 표시를 달아야 통과한다.
 */
class SupportBlockCoverageTest {

    /** 막아야 할 API(설계 3.1). */
    static final Set<String> MUST_BLOCK = Set.of(
            // 결재 승인·반려·회수
            "POST /api/approvals/{id}/approve", "POST /api/approvals/{id}/reject", "POST /api/approvals/{id}/withdraw",
            "POST /api/family-leaves/{reqId}/approve", "POST /api/family-leaves/{reqId}/reject",
            // 메신저 전체
            "GET /api/threads", "GET /api/threads/{threadId}/messages", "POST /api/threads/{threadId}/messages",
            "POST /api/threads/{threadId}/read",
            // 법인 전환, 다시 전환 금지
            "POST /api/auth/switch-enter", "POST /api/support-login", "GET /api/support-login/candidates",
            "GET /api/support-login/eligibility");

    /** 승인·반려·회수(결재 의사). */
    private static final Pattern DECISION = Pattern.compile(".*/(approve|reject|withdraw)$");
    /** 비밀번호·로그인 정보 변경. */
    private static final Pattern CREDENTIAL = Pattern.compile(".*(password|credential|login-id|loginid).*",
            Pattern.CASE_INSENSITIVE);
    /** 급여 확정·마감. */
    private static final Pattern PAYROLL_CONFIRM = Pattern.compile("(?i).*payroll.*(confirm|close|finalize).*");

    record Api(String key, boolean blocked) {
    }

    static List<Api> apis() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Api> out = new ArrayList<>();
        for (BeanDefinition d : scan.findCandidateComponents("com.glassehr")) {
            Class<?> c = Class.forName(d.getBeanClassName());
            if (c.isAnnotationPresent(com.glassehr.ops.OpsApi.class)) {
                continue; // 운영자 API(/api/ops)는 고객사 세션·지원 전환과 무관하다(#176)
            }
            if (c == com.glassehr.openapi.OpenApiV1Controller.class) {
                continue; // Open API(#203)는 세션이 아닌 API 키로 부르고 읽기만 한다
            }
            RequestMapping base = AnnotatedElementUtils.findMergedAnnotation(c, RequestMapping.class);
            String[] prefixes = base == null || base.path().length == 0 ? new String[] {""} : base.path();
            boolean classBlocked = c.isAnnotationPresent(BlockedDuringSupport.class);
            for (Method m : c.getDeclaredMethods()) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (rm == null) {
                    continue;
                }
                boolean blocked = classBlocked || m.isAnnotationPresent(BlockedDuringSupport.class);
                String[] paths = rm.path().length == 0 ? new String[] {""} : rm.path();
                for (String prefix : prefixes) {
                    for (String p : paths) {
                        for (var method : rm.method()) {
                            out.add(new Api(method.name() + " " + prefix + p, blocked));
                        }
                    }
                }
            }
        }
        return out;
    }

    @Test
    void 막아야_할_API_목록에_표시가_있고_목록의_API가_모두_있다() throws Exception {
        List<Api> apis = apis();
        Set<String> existing = new TreeSet<>();
        Set<String> missing = new TreeSet<>();
        for (Api a : apis) {
            existing.add(a.key());
            if (MUST_BLOCK.contains(a.key()) && !a.blocked()) {
                missing.add(a.key());
            }
        }
        assertThat(existing).as("목록의 API 가 사라졌으면 목록을 고친다").containsAll(MUST_BLOCK);
        assertThat(missing).as("@BlockedDuringSupport 가 없는 막아야 할 API").isEmpty();
    }

    @Test
    void 경로_규칙에_걸리는_API는_모두_막는다() throws Exception {
        Set<String> missing = new TreeSet<>();
        for (Api a : apis()) {
            // 경로 변수 이름({loginId} 등)은 동작이 아니라 규칙에서 뺀다(역할 회수 API 가 로그인 정보 변경으로 걸리지 않게).
            String path = a.key().substring(a.key().indexOf(' ') + 1).replaceAll("\\{[^}]*}", "{}");
            boolean rule = DECISION.matcher(path).matches() || CREDENTIAL.matcher(path).matches()
                    || PAYROLL_CONFIRM.matcher(path).matches() || path.startsWith("/api/threads");
            if (rule && !a.blocked()) {
                missing.add(a.key());
            }
        }
        assertThat(missing).as("승인·반려·회수·비밀번호·로그인 정보·급여 확정·메신저 API 는 @BlockedDuringSupport 필요").isEmpty();
    }

    @Test
    void 종료와_상태_조회는_막지_않는다() throws Exception {
        // 전환 중에 끝낼 수 없으면 관리자가 갇힌다. 로그인 정보 화면 데이터도 막지 않는다.
        for (Api a : apis()) {
            if (Set.of("POST /api/support-login/end", "GET /api/support-login/current", "GET /api/auth/me",
                    "POST /api/auth/logout").contains(a.key())) {
                assertThat(a.blocked()).as(a.key()).isFalse();
            }
        }
    }
}
