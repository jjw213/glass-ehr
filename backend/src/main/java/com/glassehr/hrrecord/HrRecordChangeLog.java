package com.glassehr.hrrecord;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/**
 * 가족·학력·자격의 추가·수정·삭제 이력 한 줄. 테이블: V094__hr_family_education_license.sql (#292).
 *
 * <p>append only 다. 고치지 않고 지우지 않는다(인사 기록 변경 흔적). {@code detail} 에는 값이 실제로 바뀐 항목만 적는다.
 * {@code recordId} 는 삭제한 뒤에는 가리키는 행이 없다(그래서 NULL 을 허용하고 이 테이블에 남긴다).
 */
@Entity
@Table(name = "hr_record_change_log")
public class HrRecordChangeLog {

    /** 기록 종류. DB CHECK(ck_hr_rec_log_kind)와 같다. */
    public enum Kind {
        /** 가족 정보(hr_family) */
        FAMILY,
        /** 학력 정보(hr_education) */
        EDUCATION,
        /** 자격 정보(hr_license) */
        LICENSE
    }

    /** 바뀐 종류. DB CHECK(ck_hr_rec_log_change)와 같다. */
    public enum Change {
        /** 추가 */
        CREATE,
        /** 수정 */
        UPDATE,
        /** 삭제 */
        DELETE
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "log_id", nullable = false, updatable = false)
    private Long logId;

    /** 사원 법인(#124). PK 는 DB 에서 (enter_cd, log_id). */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Enumerated(EnumType.STRING)
    @Column(name = "record_kind", nullable = false, length = 12)
    private Kind recordKind;

    @Column(name = "record_id")
    private Long recordId;

    @Enumerated(EnumType.STRING)
    @Column(name = "change_kind", nullable = false, length = 10)
    private Change changeKind;

    @Column(name = "changed_at", nullable = false, updatable = false)
    private LocalDateTime changedAt;

    /** 바꾼 사람 ID. */
    @Column(name = "changed_by", nullable = false, length = 50, updatable = false)
    private String changedBy;

    @Column(name = "detail", nullable = false, length = 2000)
    private String detail;

    protected HrRecordChangeLog() {
    }

    HrRecordChangeLog(String enterCd, long empId, Kind recordKind, Long recordId, Change changeKind,
            LocalDateTime changedAt, String changedBy, String detail) {
        this.enterCd = enterCd;
        this.empId = empId;
        this.recordKind = recordKind;
        this.recordId = recordId;
        this.changeKind = changeKind;
        this.changedAt = changedAt;
        this.changedBy = changedBy;
        this.detail = detail;
    }

    public Long getLogId() {
        return logId;
    }

    public Long getEmpId() {
        return empId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public Kind getRecordKind() {
        return recordKind;
    }

    public Long getRecordId() {
        return recordId;
    }

    public Change getChangeKind() {
        return changeKind;
    }

    public LocalDateTime getChangedAt() {
        return changedAt;
    }

    public String getChangedBy() {
        return changedBy;
    }

    public String getDetail() {
        return detail;
    }
}