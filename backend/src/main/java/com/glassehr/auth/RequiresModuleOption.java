package com.glassehr.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 이 API 가 속한 모듈 하위 옵션({@link com.glassehr.tenant.TenantModuleOptions}, #283). {@link RequiresModule}과 함께
 * 쓴다. 세션 고객사가 이 옵션을 켜지 않았거나(꺼짐·기간 밖·행 없음) 부모 모듈이 꺼져 있으면 {@link AuthInterceptor}가
 * 403 {@code {"error":"구독하지 않은 기능이에요"}} 로 막는다. 메서드에 붙이면 클래스의 것보다 먼저 본다.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequiresModuleOption {

    /** 옵션 키(TenantModuleOptions 상수). */
    String value();
}
