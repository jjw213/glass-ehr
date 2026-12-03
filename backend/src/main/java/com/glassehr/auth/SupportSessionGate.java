package com.glassehr.auth;

import java.util.Optional;

/**
 * 세션에 지원 전환 표시({@link AuthInterceptor#SESSION_SUPPORT_ID})가 있을 때 요청 주체를 대상자로 바꾸는 검사(#197).
 * 구현은 {@code com.glassehr.support.SupportLoginService}. 인증 패키지가 지원 전환 패키지에 의존하지 않게 둔 경계다.
 */
public interface SupportSessionGate {

    /**
     * 진행 중 전환이면 재검사(만료·관리자 권한·대상자 권한·금지 대상, 설계 2.2)를 통과한 대상자 사용자.
     * 끝났거나 조건이 깨지면 그 자리에서 행을 끝내고(EXPIRED·ROLE_CHANGED) 빈 값 — 요청은 실행하지 않는다.
     *
     * @param actor 세션의 관리자 본인(이미 resolver 로 확인한 값)
     */
    Optional<AuthUser> subjectFor(AuthUser actor, long supportId, String clientIp);

    /** 로그아웃 등으로 전환을 끝낸다. enterCd = 세션의 현재 법인(전환 행의 법인). 이미 끝났으면 아무것도 안 한다. */
    void end(String enterCd, long supportId, String endReason);
}
