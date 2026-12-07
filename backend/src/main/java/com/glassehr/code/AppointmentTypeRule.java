package com.glassehr.code;

import com.glassehr.code.CodeSysTypes.ReasonRule;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 발령코드별 사유 규칙(#142). 테이블: V053 hr_appt_type_rule. 행이 없으면 처리방식 기본값
 * ({@link CodeSysTypes.AppointmentType#defaultRule()})을 쓴다. 키는 (enter_cd, code). 법인마다 따로 둔다.
 */
@Entity
@Table(name = "hr_appt_type_rule")
@IdClass(AppointmentTypeRule.Key.class)
public class AppointmentTypeRule {

    @Id
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Id
    @Column(name = "code", nullable = false, updatable = false)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason_rule", nullable = false)
    private ReasonRule reasonRule;

    @Column(name = "law_ref")
    private String lawRef;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected AppointmentTypeRule() {
    }

    AppointmentTypeRule(String enterCd, String code, ReasonRule reasonRule, String lawRef, LocalDateTime now) {
        this.enterCd = enterCd;
        this.code = code;
        change(reasonRule, lawRef, now);
    }

    void change(ReasonRule reasonRule, String lawRef, LocalDateTime now) {
        this.reasonRule = reasonRule;
        this.lawRef = lawRef;
        this.updatedAt = now;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public String getCode() {
        return code;
    }

    public ReasonRule getReasonRule() {
        return reasonRule;
    }

    public String getLawRef() {
        return lawRef;
    }

    /** 복합키 (enter_cd, code). */
    public static class Key implements Serializable {

        private String enterCd;
        private String code;

        protected Key() {
        }

        public Key(String enterCd, String code) {
            this.enterCd = enterCd;
            this.code = code;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key other && Objects.equals(enterCd, other.enterCd) && Objects.equals(code, other.code);
        }

        @Override
        public int hashCode() {
            return Objects.hash(enterCd, code);
        }
    }
}
