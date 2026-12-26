package com.glassehr.auth;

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
 * 개인정보 조회·다운로드 로그(추가만). 테이블: V013 privacy_access_log. 원문 값은 남기지 않는다.
 * 개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준(접속기록 보관): 누가(accessor), 언제(accessedAt),
 * 누구의(targetEmpId), 무엇을(item·action), 결과, 접속 IP.
 */
@Entity
@Immutable
@Table(name = "privacy_access_log")
public class PrivacyAccessLog {

    /** 무엇을(V013 ck_privacy_log_item 과 같아야 함). */
    public enum Item {
        /** 인적사항(생년월일·주소·이력·메모) */
        EMP_PERSONAL,
        /** 사원 목록 파일 */
        EMP_LIST,
        /** 주민등록번호 */
        RRN,
        /** 타각 좌표 원문(위도·경도, #395). 사유·타각 id 를 함께 남긴다 */
        PUNCH_LOCATION,
        /** 사원 급여 정보 상세(임금·고정 수당·가족 수·보험, #415) */
        PAY_INFO,
        /** 급여 지급 계좌번호 원문(#415). 사유를 함께 남긴다 */
        PAY_ACCOUNT
    }

    /** V013 ck_privacy_log_action 과 같아야 함. */
    public enum Action {
        VIEW,
        DOWNLOAD
    }

    /** V013 ck_privacy_log_result 와 같아야 함. */
    public enum Result {
        SUCCESS,
        DENIED,
        NOT_FOUND
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "log_id", nullable = false, updatable = false)
    private Long logId;

    /** 대상 법인 = 조회한 데이터의 법인(요청자의 현재 법인). V032(#119), docs/tenant-design.md 4.4 */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    /** 주체 법인 = 요청자가 로그인한 법인. accessorId 는 이 법인의 login_id. */
    @Column(name = "accessor_enter_cd", nullable = false, updatable = false)
    private String accessorEnterCd;

    @Column(name = "accessor_id", nullable = false, updatable = false)
    private String accessorId;

    @Column(name = "accessor_roles", updatable = false)
    private String accessorRoles;

    @Column(name = "target_emp_id", updatable = false)
    private Long targetEmpId;

    @Enumerated(EnumType.STRING)
    @Column(name = "item_code", nullable = false, updatable = false)
    private Item item;

    @Enumerated(EnumType.STRING)
    @Column(name = "action_code", nullable = false, updatable = false)
    private Action action;

    @Enumerated(EnumType.STRING)
    @Column(name = "result", nullable = false, updatable = false)
    private Result result;

    @Column(name = "client_ip", updatable = false)
    private String clientIp;

    @Column(name = "request_path", updatable = false)
    private String requestPath;

    @Column(name = "accessed_at", nullable = false, updatable = false)
    private LocalDateTime accessedAt;

    /** 지원 전환 중 열람이면 전환 id(#198, docs/support-login-design.md 4.3). 평소엔 null. */
    @Column(name = "support_id", updatable = false)
    private Long supportId;

    /** 지원 전환 중 열람이면 화면에 보인 대상자 아이디. 이때 accessorId 는 실제로 본 관리자. 평소엔 null. */
    @Column(name = "subject_login_id", updatable = false)
    private String subjectLoginId;

    /** 열람 사유(타각 좌표처럼 사유를 받는 열람만, V123). 평소엔 null. */
    @Column(name = "reason", updatable = false)
    private String reason;

    /** 어느 타각의 좌표인지(항목 PUNCH_LOCATION 만, V123). 평소엔 null. */
    @Column(name = "target_punch_id", updatable = false)
    private Long targetPunchId;

    protected PrivacyAccessLog() {
    }

    /** 사유·타각 id 를 함께 남기는 행(#395). */
    PrivacyAccessLog withReason(String reason, Long targetPunchId) {
        this.reason = cut(reason, 200);
        this.targetPunchId = targetPunchId;
        return this;
    }

    PrivacyAccessLog(String enterCd, String accessorEnterCd, String accessorId, String accessorRoles,
            Long targetEmpId, Item item, Action action, Result result, String clientIp, String requestPath,
            LocalDateTime accessedAt) {
        this(enterCd, accessorEnterCd, accessorId, accessorRoles, targetEmpId, item, action, result, clientIp,
                requestPath, accessedAt, null, null);
    }

    PrivacyAccessLog(String enterCd, String accessorEnterCd, String accessorId, String accessorRoles,
            Long targetEmpId, Item item, Action action, Result result, String clientIp, String requestPath,
            LocalDateTime accessedAt, Long supportId, String subjectLoginId) {
        this.supportId = supportId;
        this.subjectLoginId = cut(subjectLoginId, 50);
        this.enterCd = enterCd;
        this.accessorEnterCd = accessorEnterCd;
        this.accessorId = cut(accessorId, 50);
        this.accessorRoles = cut(accessorRoles, 200);
        this.targetEmpId = targetEmpId;
        this.item = item;
        this.action = action;
        this.result = result;
        this.clientIp = cut(clientIp, 45);
        this.requestPath = cut(requestPath, 200);
        this.accessedAt = accessedAt;
    }

    private static String cut(String s, int max) {
        return s != null && s.length() > max ? s.substring(0, max) : s;
    }

    public Long getLogId() {
        return logId;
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

    public String getAccessorRoles() {
        return accessorRoles;
    }

    public Long getTargetEmpId() {
        return targetEmpId;
    }

    public Item getItem() {
        return item;
    }

    public Action getAction() {
        return action;
    }

    public Result getResult() {
        return result;
    }

    public String getClientIp() {
        return clientIp;
    }

    public String getRequestPath() {
        return requestPath;
    }

    public LocalDateTime getAccessedAt() {
        return accessedAt;
    }

    public Long getSupportId() {
        return supportId;
    }

    public String getReason() {
        return reason;
    }

    public Long getTargetPunchId() {
        return targetPunchId;
    }

    public String getSubjectLoginId() {
        return subjectLoginId;
    }
}
