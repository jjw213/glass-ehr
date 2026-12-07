package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.auth.PublicApi;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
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

/** 운영자 API 와 고객사 API 가 경로·표시로 섞이지 않는지(#176). */
class OpsControllerCoverageTest {

    @Test
    void 운영자_API는_api_ops_아래에만_있고_고객사_API는_api_ops를_쓰지_않는다() throws Exception {
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false);
        scan.addIncludeFilter(new AnnotationTypeFilter(RestController.class));
        List<String> wrong = new ArrayList<>();
        List<String> publics = new ArrayList<>();
        int opsHandlers = 0;
        for (BeanDefinition d : scan.findCandidateComponents("com.glassehr")) {
            Class<?> c = Class.forName(d.getBeanClassName());
            boolean ops = c.isAnnotationPresent(OpsApi.class);
            for (Method m : c.getDeclaredMethods()) {
                RequestMapping rm = AnnotatedElementUtils.findMergedAnnotation(m, RequestMapping.class);
                if (rm == null) {
                    continue;
                }
                String name = c.getSimpleName() + "." + m.getName();
                for (String p : rm.path()) {
                    if (ops != p.startsWith("/api/ops/")) {
                        wrong.add(name + " " + p);
                    }
                }
                if (ops) {
                    opsHandlers++;
                    if (m.isAnnotationPresent(RequiresPermission.class) || m.isAnnotationPresent(RequiresModule.class)
                            || c.isAnnotationPresent(RequiresModule.class)) {
                        wrong.add(name + "(운영자 API 에 고객사 권한·모듈 표시)");
                    }
                    if (m.isAnnotationPresent(PublicApi.class)) {
                        publics.add(name);
                    }
                }
            }
        }
        assertThat(opsHandlers).isGreaterThanOrEqualTo(5);
        assertThat(wrong).isEmpty();
        // 운영자 세션 없이 부를 수 있는 운영자 API 는 로그인·로그아웃과, 해지 고객사가 받는 1회·24시간 내보내기
        // 링크(#181, 추측 불가 토큰·해시 저장·암호 zip)뿐이다.
        assertThat(publics).containsExactlyInAnyOrder("OpsAuthController.login", "OpsAuthController.logout",
                "OpsTerminationController.download", "OpsTerminationController.rejectDownloadHead");
    }
}
