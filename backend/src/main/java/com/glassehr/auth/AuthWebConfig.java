package com.glassehr.auth;

import com.glassehr.tenant.TenantModuleResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** /api/** 에 권한 검사를 걸고, 컨트롤러가 {@link AuthUser} 인자를 받을 수 있게 한다. */
@Configuration
public class AuthWebConfig implements WebMvcConfigurer {

    /** 이 프로필에서만 X-Actor-Id 헤더 식별을 받는다(#76). 테스트는 pom.xml surefire 설정(spring.profiles.active=test)이 켠다. */
    static final String ACTOR_HEADER_PROFILE = "test";

    private static final Logger LOG = LoggerFactory.getLogger(AuthWebConfig.class);

    private final AuthUserResolver resolver;
    private final PrivacyAccessLogger privacyLog;
    private final TenantModuleResolver modules;
    private final boolean acceptActorHeader;
    private final ObjectProvider<SupportSessionGate> support;
    private final ObjectProvider<SupportActionSink> actions;

    public AuthWebConfig(AuthUserResolver resolver, PrivacyAccessLogger privacyLog, TenantModuleResolver modules,
            Environment env, ObjectProvider<SupportSessionGate> support, ObjectProvider<SupportActionSink> actions) {
        this.resolver = resolver;
        this.privacyLog = privacyLog;
        this.modules = modules;
        this.support = support;
        this.actions = actions;
        this.acceptActorHeader = env.acceptsProfiles(Profiles.of(ACTOR_HEADER_PROFILE));
        if (acceptActorHeader) {
            LOG.warn("test 프로필: X-Actor-Id 헤더로 사용자를 식별합니다. 운영에서 이 프로필을 켜지 마세요");
        }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 운영자 API(/api/ops/**)는 운영자 검사(OpsWebConfig)만 건다(#176). 고객사 세션으로 열리지 않는다.
        // 지원 전환 검사(#197)는 화면 테스트 슬라이스에 없을 수 있다(그때는 전환 세션을 열지 않는다).
        registry.addInterceptor(new AuthInterceptor(resolver, privacyLog, modules, acceptActorHeader,
                support.getIfAvailable(), actions.getIfAvailable())).addPathPatterns("/api/**")
                .excludePathPatterns(com.glassehr.ops.OpsWebConfig.OPS_PATH);
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter p) {
                return p.getParameterType() == AuthUser.class;
            }

            @Override
            public Object resolveArgument(MethodParameter p, ModelAndViewContainer mav, NativeWebRequest web,
                    WebDataBinderFactory binder) {
                Object u = web.getNativeRequest(HttpServletRequest.class).getAttribute(AuthInterceptor.ATTR);
                if (!(u instanceof AuthUser user)) {
                    // 권한 검사를 거치지 않은 경로에서 AuthUser 를 요구하면 설정 오류다. 열어 주지 않는다.
                    throw new IllegalStateException("권한 검사를 거치지 않은 요청입니다");
                }
                return user;
            }
        });
    }
}
