package com.glassehr.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * GET 이지만 업무 데이터를 바꾸는 API(#428). 모듈이 읽기 전용일 때 {@link AuthInterceptor}가 쓰기로 보고 막는다.
 * 열람 기록만 남기는 GET 은 조회라 붙이지 않는다. GET 이 아닌 API 에는 붙이지 않는다(ModuleReadOnlyCoverageTest).
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ChangesState {
}
