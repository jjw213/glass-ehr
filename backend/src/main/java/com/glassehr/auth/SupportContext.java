package com.glassehr.auth;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 사용자 지원 전환 중인 요청의 관리자(actor) 정보(#197, docs/support-login-design.md 2.2). 평소 요청에는 없다(null).
 *
 * @param supportId    support_login_session.support_id
 * @param actorLoginId 전환을 시작한 관리자 아이디(관리자 법인 = 대상자 법인)
 * @param actorEmpId   관리자 사원
 * @param actorName    관리자 이름(시작 시점)
 * @param subjectName  대상자 이름(시작 시점)
 * @param expiresAt    자동 종료 시각(서울)
 */
public record SupportContext(long supportId, String actorLoginId, Long actorEmpId, String actorName, String subjectName,
        LocalDateTime expiresAt) {

    /** 띠·/api/auth/me 에 내보내는 전환 상태. remainingSeconds 는 자동 종료까지 남은 초(0 이상). */
    public record Status(String actorLoginId, String actorName, String subjectLoginId, String subjectName,
            LocalDateTime expiresAt, long remainingSeconds) {
    }

    /** 대상자 아이디와 지금 시각(서울)으로 화면용 상태를 만든다. */
    public Status status(String subjectLoginId, LocalDateTime now) {
        return new Status(actorLoginId, actorName, subjectLoginId, subjectName, expiresAt,
                Math.max(0, Duration.between(now, expiresAt).toSeconds()));
    }
}
