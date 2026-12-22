package com.glassehr.employee;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import org.hibernate.annotations.Immutable;

/**
 * 주민등록번호 원문 조회 로그(추가만). 테이블: V009__employee.sql(rrn_access_log). docs/rrn-design.md 4장.
 * 원문·마스킹 값은 남기지 않는다(emp_id 만). 권한 없는 시도도 기록한다.
 */
@Entity
@Immutable
@Table(name = "rrn_access_log")
public class RrnAccessLog {

    /** 조회 목적(V009·V106 ck_rrn_access_log_purpose 와 같아야 함). */
    public enum Purpose {
        /** 화면 원문 보기 */
        VIEW,
        /** 4대보험 신고 */
        SOCIAL_INSURANCE,
        /** 원천징수 */
        WITHHOLDING,
        /** 인사기록카드 출력에 원문 표시(#295) */
        HR_CARD_PRINT
    }

    /** 결과(V009 ck_rrn_access_log_result 와 같아야 함). */
    public enum Result {
        SUCCESS,
        DENIED,
        NOT_FOUND
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "log_id", nullable = false, updatable = false)
    private Long logId;

    /** 대상 법인 = 조회한 주민등록번호의 법인(요청자의 현재 법인). docs/tenant-design.md 4.4 */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    /** 주체 법인 = 조회한 사람이 로그인한 법인. accessorId 는 이 법인의 login_id */
    @Column(name = "accessor_enter_cd", nullable = false, updatable = false)
    private String accessorEnterCd;

    @Column(name = "accessor_id", nullable = false, updatable = false)
    private String accessorId;

    @Column(name = "accessor_role", updatable = false)
    private String accessorRole;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "accessed_at", nullable = false, updatable = false)
    private LocalDateTime accessedAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose_code", nullable = false, updatable = false)
    private Purpose purpose;

    @Column(name = "client_ip", updatable = false)
    private String clientIp;

    @Enumerated(EnumType.STRING)
    @Column(name = "result", nullable = false, updatable = false)
    private Result result;

    /** 지원 전환 중 열람이면 전환 id(#198, docs/support-login-design.md 4.3). 평소엔 null. */
    @Column(name = "support_id", updatable = false)
    private Long supportId;

    /** 지원 전환 중 열람이면 화면에 보인 대상자 아이디. 이때 accessorId 는 실제로 본 관리자. 평소엔 null. */
    @Column(name = "subject_login_id", updatable = false)
    private String subjectLoginId;

    protected RrnAccessLog() {
    }

    RrnAccessLog(String enterCd, RequestActor actor, long empId, Purpose purpose, Result result, LocalDateTime at) {
        this.enterCd = enterCd;
        this.accessorEnterCd = actor.homeEnterCd();
        // 개인정보 보호법 제29조·안전성 확보조치 기준(접속기록): 지원 전환 중이면 실제로 본 사람(관리자)과 대상자를 함께 남긴다.
        if (actor.supportId() != null) {
            this.accessorId = actor.supportActorId();
            this.supportId = actor.supportId();
            this.subjectLoginId = actor.actorId();
        } else {
            this.accessorId = actor.actorId();
        }
        this.accessorRole = actor.role() == null ? null : actor.role().name();
        this.empId = empId;
        this.purpose = purpose;
        this.clientIp = actor.clientIp();
        this.result = result;
        this.accessedAt = at;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public String getAccessorEnterCd() {
        return accessorEnterCd;
    }

    public String getAccessorId() {
        return accessorId;
    }

    public String getAccessorRole() {
        return accessorRole;
    }

    public Long getEmpId() {
        return empId;
    }

    public LocalDateTime getAccessedAt() {
        return accessedAt;
    }

    public Purpose getPurpose() {
        return purpose;
    }

    public String getClientIp() {
        return clientIp;
    }

    public Result getResult() {
        return result;
    }

    public Long getSupportId() {
        return supportId;
    }

    public String getSubjectLoginId() {
        return subjectLoginId;
    }
}
