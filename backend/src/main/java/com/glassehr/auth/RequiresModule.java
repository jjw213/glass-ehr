package com.glassehr.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 이 API 가 속한 모듈(대메뉴, {@link com.glassehr.tenant.TenantModules}). 컨트롤러 클래스에 붙이고, 메서드에 붙이면
 * 그 메서드만 다른 모듈로 본다. 세션 고객사가 이 모듈을 구독하지 않으면 {@link AuthInterceptor}가 403
 * {@code {"error":"구독하지 않은 기능이에요"}} 로 막는다(#154, docs/saas-design.md 2.4 — 화면만 숨기지 않는다).
 * 공개 API·인증 API 를 빼고 모든 API 가 모듈을 가진다(ControllerModuleCoverageTest).
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresModule {

    /** 모듈 ID(TenantModules 상수). */
    String value();
}
