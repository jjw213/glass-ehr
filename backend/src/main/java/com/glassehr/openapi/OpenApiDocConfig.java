package com.glassehr.openapi;

import com.glassehr.tenant.TenantModuleResolver;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Open API(#203) 설정: /open-api/v1/** 에 API 키 검사를 걸고, springdoc 문서(/open-api/v1/openapi.json)의 제목·인증 방식을 정한다.
 * 문서에는 /open-api/** 만 들어간다(application.yml springdoc.paths-to-match). 문서 자체는 키 없이 볼 수 있다(데이터 없음).
 */
@Configuration
public class OpenApiDocConfig implements WebMvcConfigurer {

    static final String SCHEME = "apiKey";
    public static final String DOC_PATH = "/open-api/v1/openapi.json";

    private final ApiKeyService keys;
    private final TenantModuleResolver modules;
    private final ApiKeyRateLimiter limiter;

    /** @Lazy: 웹 슬라이스 테스트(@WebMvcTest)에는 서비스 빈이 없으므로 실제 요청 때 찾는다(OpsWebConfig 와 같은 방식). */
    public OpenApiDocConfig(@Lazy ApiKeyService keys, @Lazy TenantModuleResolver modules, @Lazy ApiKeyRateLimiter limiter) {
        this.keys = keys;
        this.modules = modules;
        this.limiter = limiter;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new OpenApiKeyInterceptor(keys, modules, limiter)).addPathPatterns("/open-api/v1/**")
                .excludePathPatterns(DOC_PATH, DOC_PATH + "/**");
    }

    @Bean
    OpenAPI glassEhrOpenApi() {
        return new OpenAPI()
                .info(new Info().title("Glass HR Open API").version("v1")
                        .description("고객사 API 키로 부르는 읽기 API. 그룹 관리자가 시스템관리 > API 키에서 발급한다."))
                .components(new Components().addSecuritySchemes(SCHEME, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP).scheme("bearer").description("발급한 API 키(gk_로 시작)")));
    }
}
