package com.glassehr.ops;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 운영자 콘솔 API 컨트롤러 표시(#176). 경로는 {@code /api/ops/**} 이고 {@link OpsAuthInterceptor} 가 운영자 세션을 검사한다.
 * 고객사 업무 API 검사(AuthInterceptor)는 이 표시가 있는 컨트롤러를 늘 401 로 막고, 운영자 검사는 이 표시가 없는
 * 컨트롤러를 늘 401 로 막는다(경로를 잘못 붙여도 서로의 세션으로 열리지 않게).
 * 로그인·로그아웃처럼 운영자 세션 없이 부르는 메서드에는 {@link com.glassehr.auth.PublicApi}를 붙인다.
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface OpsApi {
}
