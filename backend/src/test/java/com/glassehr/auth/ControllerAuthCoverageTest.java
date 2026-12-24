package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;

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
 * 모든 API 메서드에 권한 표시가 있는지(빠뜨리면 AuthInterceptor 가 403으로 막지만, 실수를 테스트에서 먼저 잡는다).
 * 개인정보를 돌려주는 사원 API에는 PublicApi 를 붙이지 않는다.
 */
class ControllerAuthCoverageTest {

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
    void 모든_API_메서드에_RequiresPermission이나_PublicApi가_있다() throws Exception {
        List<String> missing = new ArrayList<>();
        List<String> publics = new ArrayList<>();
        int handlers = 0;
        for (Class<?> c : controllers()) {
            if (c.isAnnotationPresent(com.glassehr.ops.OpsApi.class)) {
                continue; // 운영자 API 는 고객사 권한 대신 운영자 검사를 쓴다(#176, OpsControllerCoverageTest)
            }
            for (Method m : c.getDeclaredMethods()) {
                if (!AnnotatedElementUtils.hasAnnotation(m, RequestMapping.class)) {
                    continue;
                }
                handlers++;
                if (c == com.glassehr.openapi.OpenApiV1Controller.class) {
                    // Open API(#203)는 세션 권한 대신 API 키 범위(@RequiresScope, OpenApiKeyInterceptor)로 막는다
                    if (!m.isAnnotationPresent(com.glassehr.openapi.RequiresScope.class)
                            || !m.isAnnotationPresent(RequiresModule.class)) {
                        missing.add(c.getSimpleName() + "." + m.getName());
                    }
                    continue;
                }
                boolean rp = m.isAnnotationPresent(RequiresPermission.class);
                boolean pub = m.isAnnotationPresent(PublicApi.class);
                if (rp == pub) {
                    missing.add(c.getSimpleName() + "." + m.getName());
                }
                if (pub) {
                    publics.add(c.getSimpleName() + "." + m.getName());
                }
            }
        }
        assertThat(handlers).isGreaterThan(15);
        assertThat(missing).as("권한 표시가 없거나 둘 다 있는 메서드").isEmpty();
        // 로그인 없이 부를 수 있는 API 는 헬스 체크, 로그인·로그아웃(#76), 로그인 화면 회사 목록(#118),
        // 로그인 전 고객사 식별(회사 코드 확인·조회·지우기, #153), 무료체험 신청(#178)뿐이다.
        assertThat(publics).containsExactlyInAnyOrder("HealthController.health", "LoginController.login",
                "LoginController.logout", "EnterCompanyController.list", "TenantCodeController.current",
                "TenantCodeController.enterCode", "TenantCodeController.clear", "TrialController.apply",
                // 로그인 전 SSO 시작·발급자 콜백(#205) — 고객사는 로그인 전 식별·세션의 state 로만 정한다
                "SsoController.start", "SsoController.callback",
                // 로그인 화면 비밀번호 찾기(#257) — 고객사는 로그인 전 식별로만, 계정은 메일 토큰으로만 정한다
                "PasswordResetController.available", "PasswordResetController.request",
                "PasswordResetController.rule", "PasswordResetController.confirm",
                // 로그인 화면 배경(#391) — 고객사는 로그인 전 식별(회사 코드)로만 정하고 그 법인 배경만 준다
                "BackgroundPhotoController.login", "BackgroundPhotoController.loginContent",
                // 서비스 기본 로그인 배경(#412) — 서비스 단위 한 장, 고객사 정보 없음
                "BackgroundPhotoController.defaultLogin", "BackgroundPhotoController.defaultLoginContent");
    }
}
