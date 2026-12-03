package com.glassehr.support;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import org.hibernate.annotations.Immutable;

/**
 * 지원 전환 중 데이터 변경 요청 한 건(추가만). 테이블: V068 support_login_action. docs/support-login-design.md 4.1.
 * 관리자(actor)·대상자(subject)를 행마다 남기고, 변경 전후 요약은 마스킹된 값만 둔다. 모든 열 수정 불가, 수정·삭제 API 없음
 * (privacy_access_log 와 같은 규칙). 개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준(접속기록).
 */
@Entity
@Immutable
@Table(name = "support_login_action")
public class SupportLoginAction {

    /** V068 ck_support_action_result 와 같아야 함. */
    public enum Result {
        /** 2xx·3xx */
        SUCCESS,
        /** 4xx·5xx */
        FAILED,
        /** 전환 중 막는 동작(설계 3.2) */
        BLOCKED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "action_id", nullable = false, updatable = false)
    private Long actionId;

    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "support_id", nullable = false, updatable = false)
    private Long supportId;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private String tenantId;

    @Column(name = "actor_login_id", nullable = false, updatable = false)
    private String actorLoginId;

    @Column(name = "subject_login_id", nullable = false, updatable = false)
    private String subjectLoginId;

    @Column(name = "http_method", nullable = false, updatable = false)
    private String httpMethod;

    @Column(name = "api_pattern", nullable = false, updatable = false)
    private String apiPattern;

    @Column(name = "target_type", updatable = false)
    private String targetType;

    @Column(name = "target_id", updatable = false)
    private String targetId;

    @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
    @Column(name = "result", nullable = false, updatable = false)
    private Result result;

    @Column(name = "http_status", nullable = false, updatable = false)
    private Integer httpStatus;

    @Column(name = "change_summary", updatable = false)
    private String changeSummary;

    @Column(name = "acted_at", nullable = false, updatable = false)
    private LocalDateTime actedAt;

    protected SupportLoginAction() {
    }

    SupportLoginAction(String enterCd, long supportId, String tenantId, String actorLoginId, String subjectLoginId,
            String httpMethod, String apiPattern, String targetType, String targetId, Result result, int httpStatus,
            String changeSummary, LocalDateTime actedAt) {
        this.enterCd = enterCd;
        this.supportId = supportId;
        this.tenantId = tenantId;
        this.actorLoginId = cut(actorLoginId, 50);
        this.subjectLoginId = cut(subjectLoginId, 50);
        this.httpMethod = cut(httpMethod, 10);
        this.apiPattern = cut(apiPattern, 200);
        this.targetType = cut(targetType, 50);
        this.targetId = cut(targetId, 100);
        this.result = result;
        this.httpStatus = httpStatus;
        this.changeSummary = cut(changeSummary, SupportSummaryMasker.MAX_TOTAL);
        this.actedAt = actedAt;
    }

    private static String cut(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }

    public Long getActionId() {
        return actionId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public Long getSupportId() {
        return supportId;
    }

    public String getTenantId() {
        return tenantId;
    }

    public String getActorLoginId() {
        return actorLoginId;
    }

    public String getSubjectLoginId() {
        return subjectLoginId;
    }

    public String getHttpMethod() {
        return httpMethod;
    }

    public String getApiPattern() {
        return apiPattern;
    }

    public String getTargetType() {
        return targetType;
    }

    public String getTargetId() {
        return targetId;
    }

    public Result getResult() {
        return result;
    }

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public String getChangeSummary() {
        return changeSummary;
    }

    public LocalDateTime getActedAt() {
        return actedAt;
    }
}
