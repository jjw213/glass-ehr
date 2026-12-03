package com.glassehr.auth;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 지원 전환 중 데이터 변경 요청 기록(#198, docs/support-login-design.md 4.1). 구현은
 * {@code com.glassehr.support.SupportActionRecorder}. 인증 패키지가 지원 전환 패키지에 의존하지 않게 둔 경계다.
 * {@link AuthInterceptor}만 부른다 — 인터셉터를 통과한 요청은 afterCompletion(실패·예외 포함), preHandle 에서 거부한 요청은
 * 거부 직전에 부른다. 수정·삭제 메서드는 두지 않는다(추가만).
 */
public interface SupportActionSink {

    /**
     * 한 건을 남긴다(별도 트랜잭션, 본 작업이 롤백돼도 남는다).
     *
     * @param user       전환 중인 요청 주체(대상자, {@link AuthUser#support()} 가 null 이 아님)
     * @param httpStatus 응답 상태
     * @param blocked    전환 중 막는 동작이라 거부했는지(설계 3.2)
     */
    void record(AuthUser user, HttpServletRequest req, int httpStatus, boolean blocked);
}
