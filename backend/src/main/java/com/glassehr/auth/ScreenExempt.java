package com.glassehr.auth;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 화면과 무관한 로그인 공통 API(#247, docs/menu-permission-design.md 5.1) — 내 정보·내 메뉴·법인 전환·로그아웃 등.
 * 화면 권한은 검사하지 않고 {@link RequiresPermission}·모듈 검사는 그대로 한다.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface ScreenExempt {

    /** 화면 검사를 하지 않는 이유(필수). */
    String value();
}
