package com.glassehr.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * GET 이 아니지만 데이터를 바꾸지 않는 조회 API(#428). 모듈이 읽기 전용(해지 뒤 정책 기간)일 때도 {@link AuthInterceptor}가
 * 허용한다. 열람 기록(개인정보 조회 로그)만 남기는 것은 조회로 본다. GET 에는 붙이지 않는다(ModuleReadOnlyCoverageTest).
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ReadOnlyQuery {
}
