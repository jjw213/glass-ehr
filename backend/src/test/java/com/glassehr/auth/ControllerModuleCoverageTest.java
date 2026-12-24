package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.tenant.TenantModules;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 모든 API 가 모듈(대메뉴)을 갖는지(#154). 모듈이 없으면 구독을 꺼도 그 API 가 막히지 않으므로 빠뜨림을 테스트로 잡는다.
 * 모듈이 없어도 되는 것은 공개 API({@link PublicApi})와 아래 인증 API 뿐이다.
 */
class ControllerModuleCoverageTest {

    /**
     * 모듈 없는 인증 API(로그인한 사용자·법인 전환). 어느 모듈을 구독하든 써야 한다.
     * <ul>
     *   <li>AuthController.me — 로그인 직후 사용자·권한·켜진 모듈</li>
     *   <li>LoginController.switchEnter·switchTargets — 그룹 관리자 법인 전환(#120·#152)</li>
     *   <li>SupportLoginHistoryController.mine·myDetail — 내 계정 접속 기록(#199). 누가 내 계정으로 봤는지는 구독과 무관하게 본다</li>
     * </ul>
     */
    private static final List<String> AUTH_APIS = List.of("AuthController.me", "LoginController.switchEnter",
            "LoginController.switchTargets", "SupportLoginController.current", "SupportLoginController.end",
            "SupportLoginHistoryController.mine", "SupportLoginHistoryController.myDetail",
            "MyPasswordController.rule", "MyPasswordController.change");

    private static List<Class<?>> controllers() throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<Class<?>> out = new ArrayList<>();
        for (BeanDefinition d : scan.findCandidateComponents("com.glassehr")) {
            out.add(Class.forName(d.getBeanClassName()));
        }
        return out;
    }

    @Test
    void 공개_API와_인증_API를_빼고_모든_API에_모듈이_있다() throws Exception {
        List<String> missing = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        List<String> withoutModule = new ArrayList<>();
        int handlers = 0;
        for (Class<?> c : controllers()) {
            if (c.isAnnotationPresent(com.glassehr.ops.OpsApi.class)) {
                continue; // 운영자 API 는 고객사 구독과 무관하다(#176, OpsControllerCoverageTest)
            }
            RequiresModule onClass = c.getAnnotation(RequiresModule.class);
            for (Method m : c.getDeclaredMethods()) {
                if (!AnnotatedElementUtils.hasAnnotation(m, RequestMapping.class)) {
                    continue;
                }
                handlers++;
                String name = c.getSimpleName() + "." + m.getName();
                RequiresModule rm = m.isAnnotationPresent(RequiresModule.class) ? m.getAnnotation(RequiresModule.class)
                        : onClass;
                if (rm == null) {
                    withoutModule.add(name);
                    if (!m.isAnnotationPresent(PublicApi.class) && !AUTH_APIS.contains(name)) {
                        missing.add(name);
                    }
                } else if (!TenantModules.ALL.contains(rm.value())) {
                    unknown.add(name + "=" + rm.value());
                }
                if (rm != null && m.isAnnotationPresent(PublicApi.class)) {
                    unknown.add(name + "(공개 API 에 모듈)");
                }
            }
        }
        assertThat(handlers).isGreaterThan(15);
        assertThat(missing).as("모듈(@RequiresModule)이 없는 API").isEmpty();
        assertThat(unknown).as("모르는 모듈 ID 이거나 공개 API 에 붙은 모듈").isEmpty();
        // 제외 목록이 실제로 모듈이 없는 메서드와 같아야 한다(목록에 남은 이름이 없게).
        assertThat(withoutModule).containsExactlyInAnyOrder("HealthController.health", "LoginController.login",
                "LoginController.logout", "EnterCompanyController.list", "AuthController.me",
                "LoginController.switchEnter", "LoginController.switchTargets",
                // 로그인 전 회사 코드 입력·확인·지우기(#153) — 공개 API
                "TenantCodeController.current", "TenantCodeController.enterCode", "TenantCodeController.clear",
                // 로그인 전 무료체험 신청(#178) — 공개 API, 고객사가 아직 없다
                "TrialController.apply",
                // 로그인 전 SSO 시작·발급자 콜백(#205) — 공개 API, 아직 세션이 없다
                "SsoController.start", "SsoController.callback",
                // 지원 전환 상태·종료(#197) — 어느 모듈을 구독하든 전환을 끝낼 수 있어야 한다
                "SupportLoginController.current", "SupportLoginController.end",
                // 내 계정 접속 기록(#199) — 누가 내 계정으로 봤는지는 구독과 무관하게 본다
                "SupportLoginHistoryController.mine", "SupportLoginHistoryController.myDetail",
                // 내 비밀번호 변경(#255) — 구독과 무관하게 로그인한 사용자 모두
                "MyPasswordController.rule", "MyPasswordController.change",
                // 로그인 화면 비밀번호 찾기(#257) — 공개 API, 아직 세션이 없다
                "PasswordResetController.available", "PasswordResetController.request",
                "PasswordResetController.rule", "PasswordResetController.confirm",
                // 로그인 화면 배경(#391) — 공개 API, 고객사는 로그인 전 식별로만 정한다
                "BackgroundPhotoController.login", "BackgroundPhotoController.loginContent",
                // 서비스 기본 로그인 배경(#412) — 공개 API, 고객사·모듈과 무관한 서비스 단위 한 장
                "BackgroundPhotoController.defaultLogin", "BackgroundPhotoController.defaultLoginContent");
    }
}
