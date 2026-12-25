package com.glassehr.auth;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 모듈이 읽기 전용(해지 뒤 정책 기간)이어도 {@link AuthInterceptor}가 허용하는 마지막 달 마감 쓰기(#430: 근태만 중간 해지).
 * 근태 월 단계 진행과 그 마감에 필요한 담당자 수정만 붙인다. 붙인 API 의 서비스는 종료일이 속한 달까지만 받는다
 * ({@code ModuleWindow.finalCloseAllowed}). 모듈이 아주 꺼졌으면(읽기 전용 기간 끝) 그대로 막힌다.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface FinalCloseWrite {
}
