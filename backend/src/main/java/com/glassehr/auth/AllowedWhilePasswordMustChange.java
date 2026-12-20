package com.glassehr.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 관리자가 정해 준 비밀번호로 로그인해 비밀번호를 바꿔야 하는 세션(#256)에서도 부를 수 있는 API.
 * 내 정보 조회·내 비밀번호 변경만 붙인다(로그아웃은 {@link PublicApi}). 표시가 없으면 {@link AuthInterceptor}가
 * 403 {@code PASSWORD_CHANGE_REQUIRED} 로 막는다.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AllowedWhilePasswordMustChange {
}
