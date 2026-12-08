package com.glassehr.overtime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 보상휴가 발생 내역(#161, V058 comp_leave_grant). 승인된 보상휴가 신청마다 한 행.
 * 사용(used_minutes 차감)은 휴가 신청과 잇는 후속 이슈에서 한다.
 */
@Entity
@Table(name = "comp_leave_grant")
public class CompLeaveGrant {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "grant_id", nullable = false, updatable = false)
    private Long grantId;

    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "request_id", nullable = false, updatable = false)
    private Long requestId;

    @Column(name = "work_date", nullable = false, updatable = false)
    private LocalDate workDate;

    @Column(name = "work_minutes", nullable = false, updatable = false)
    private Integer workMinutes;

    @Column(name = "granted_minutes", nullable = false, updatable = false)
    private Integer grantedMinutes;

    @Column(name = "used_minutes", nullable = false)
    private Integer usedMinutes;

    @Column(name = "expires_on", nullable = false, updatable = false)
    private LocalDate expiresOn;

    @Column(name = "agreement_id", nullable = false, updatable = false)
    private Long agreementId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    protected CompLeaveGrant() {
    }

    CompLeaveGrant(OvertimeRequest r, int grantedMinutes, LocalDate expiresOn, LocalDateTime createdAt) {
        this.enterCd = r.getEnterCd();
        this.empId = r.getEmpId();
        this.requestId = r.getRequestId();
        this.workDate = r.getWorkDate();
        this.workMinutes = r.getPlannedMinutes();
        this.grantedMinutes = grantedMinutes;
        this.usedMinutes = 0;
        this.expiresOn = expiresOn;
        this.agreementId = r.getCompAgreementId();
        this.createdAt = createdAt;
    }

    public int remainingMinutes() {
        return grantedMinutes - usedMinutes;
    }

    public Long getGrantId() {
        return grantId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public Long getEmpId() {
        return empId;
    }

    public Long getRequestId() {
        return requestId;
    }

    public LocalDate getWorkDate() {
        return workDate;
    }

    public Integer getWorkMinutes() {
        return workMinutes;
    }

    public Integer getGrantedMinutes() {
        return grantedMinutes;
    }

    public Integer getUsedMinutes() {
        return usedMinutes;
    }

    public LocalDate getExpiresOn() {
        return expiresOn;
    }

    public Long getAgreementId() {
        return agreementId;
    }
}
