package com.glassehr.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 사용자 지원 전환 중에는 서버에서 막는 API(#197, docs/support-login-design.md 3장). 메서드나 컨트롤러 클래스에 붙인다.
 * {@link AuthInterceptor}가 권한 검사 바로 앞에서 한 번만 보고 403 {@code SUPPORT_BLOCKED}로 거부한다.
 * 빠뜨림은 {@code SupportBlockCoverageTest}가 잡는다.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface BlockedDuringSupport {
}
