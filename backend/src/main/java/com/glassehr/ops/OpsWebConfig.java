package com.glassehr.ops;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** {@code /api/ops/**} 에 운영자 검사를 걸고, 컨트롤러가 {@link OpsUser} 인자를 받게 한다(#176). */
@Configuration
public class OpsWebConfig implements WebMvcConfigurer {

    /** 운영자 API 경로. 고객사 검사(AuthWebConfig)는 이 경로를 빼고 건다. */
    public static final String OPS_PATH = "/api/ops/**";

    private final OpsAccountService accounts;

    public OpsWebConfig(@Lazy OpsAccountService accounts) {
        this.accounts = accounts;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new OpsAuthInterceptor(accounts)).addPathPatterns(OPS_PATH);
    }

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new HandlerMethodArgumentResolver() {
            @Override
            public boolean supportsParameter(MethodParameter p) {
                return p.getParameterType() == OpsUser.class;
            }

            @Override
            public Object resolveArgument(MethodParameter p, ModelAndViewContainer mav, NativeWebRequest web,
                    WebDataBinderFactory binder) {
                Object u = web.getNativeRequest(HttpServletRequest.class).getAttribute(OpsAuthInterceptor.ATTR);
                if (!(u instanceof OpsUser user)) {
                    throw new IllegalStateException("운영자 검사를 거치지 않은 요청입니다");
                }
                return user;
            }
        });
    }
}
