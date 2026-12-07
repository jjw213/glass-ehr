package com.glassehr.attendance;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 근태 정정 한 건(#32). 테이블: V076__attendance_correction.sql. 원시 기록(attendance_punch)은 그대로 두고
 * 한 근무일의 출근·퇴근 시각을 새로 정한 행을 추가한다. 상태만 한 번 바뀌고 다른 칼럼은 바뀌지 않는다.
 */
@Entity
@Table(name = "attendance_correction")
public class AttendanceCorrection {

    /** REQUEST 사원 요청(결재), HR_DIRECT 인사담당 직권 정정(결재 없이 확정). V076 ck_att_corr_origin. */
    public enum Origin { REQUEST, HR_DIRECT }

    /** V076 ck_att_corr_status. */
    public enum Status { IN_PROGRESS, APPROVED, REJECTED, WITHDRAWN }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "correction_id", nullable = false, updatable = false)
    private Long correctionId;

    /** 법인 코드. PK 는 DB 에서 (enter_cd, correction_id). */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "work_date", nullable = false, updatable = false)
    private LocalDate workDate;

    @Column(name = "before_in_at", updatable = false)
    private LocalDateTime beforeInAt;

    @Column(name = "before_out_at", updatable = false)
    private LocalDateTime beforeOutAt;

    @Column(name = "in_at", nullable = false, updatable = false)
    private LocalDateTime inAt;

    @Column(name = "out_at", nullable = false, updatable = false)
    private LocalDateTime outAt;

    @Column(name = "reason", nullable = false, updatable = false)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(name = "origin", nullable = false, updatable = false)
    private Origin origin;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "requested_by", nullable = false, updatable = false)
    private String requestedBy;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    protected AttendanceCorrection() {
    }

    /** 사원 요청이면 결재 중, 직권 정정이면 요청 시각에 바로 승인으로 만든다. */
    public AttendanceCorrection(String enterCd, long empId, LocalDate workDate, LocalDateTime beforeInAt,
            LocalDateTime beforeOutAt, LocalDateTime inAt, LocalDateTime outAt, String reason, Origin origin,
            String requestedBy, LocalDateTime requestedAt) {
        this.enterCd = enterCd;
        this.empId = empId;
        this.workDate = workDate;
        this.beforeInAt = beforeInAt;
        this.beforeOutAt = beforeOutAt;
        this.inAt = inAt;
        this.outAt = outAt;
        this.reason = reason;
        this.origin = origin;
        this.requestedBy = requestedBy;
        this.requestedAt = requestedAt;
        if (origin == Origin.HR_DIRECT) {
            this.status = Status.APPROVED;
            this.decidedAt = requestedAt;
        } else {
            this.status = Status.IN_PROGRESS;
        }
    }

    /** 결재 결과 반영. 결재 중일 때만 한 번 바뀐다. */
    void decide(Status result, LocalDateTime at) {
        if (status != Status.IN_PROGRESS || result == Status.IN_PROGRESS) {
            throw new IllegalStateException("이미 처리된 정정이에요: " + correctionId);
        }
        this.status = result;
        this.decidedAt = at;
    }

    public Long getCorrectionId() { return correctionId; }
    public String getEnterCd() { return enterCd; }
    public Long getEmpId() { return empId; }
    public LocalDate getWorkDate() { return workDate; }
    public LocalDateTime getBeforeInAt() { return beforeInAt; }
    public LocalDateTime getBeforeOutAt() { return beforeOutAt; }
    public LocalDateTime getInAt() { return inAt; }
    public LocalDateTime getOutAt() { return outAt; }
    public String getReason() { return reason; }
    public Origin getOrigin() { return origin; }
    public Status getStatus() { return status; }
    public String getRequestedBy() { return requestedBy; }
    public LocalDateTime getRequestedAt() { return requestedAt; }
    public LocalDateTime getDecidedAt() { return decidedAt; }
}
