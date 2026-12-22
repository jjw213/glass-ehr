package com.glassehr.attendance;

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
 * 승인된 근태 예외 신청의 취소 요청 한 건(#286, V103 attendance_exception_cancel). 공통 결재
 * ATTENDANCE_EXCEPTION_CANCEL 로 승인되면 원 신청이 CANCELED 가 된다. 반려·회수되면 새로 요청할 수 있다.
 */
@Entity
@Table(name = "attendance_exception_cancel")
public class AttendanceExceptionCancel {

    /** V103 ck_att_exc_cancel_status. */
    public enum Status { IN_PROGRESS, APPROVED, REJECTED, WITHDRAWN }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "cancel_id", nullable = false, updatable = false)
    private Long cancelId;

    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "request_id", nullable = false, updatable = false)
    private Long requestId;

    @Column(name = "reason", nullable = false, updatable = false)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "requested_by", nullable = false, updatable = false)
    private String requestedBy;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    protected AttendanceExceptionCancel() {
    }

    AttendanceExceptionCancel(String enterCd, long requestId, String reason, String requestedBy,
            LocalDateTime requestedAt) {
        this.enterCd = enterCd;
        this.requestId = requestId;
        this.reason = reason;
        this.requestedBy = requestedBy;
        this.status = Status.IN_PROGRESS;
        this.requestedAt = requestedAt;
    }

    void decide(Status result, LocalDateTime now) {
        if (status != Status.IN_PROGRESS) {
            throw new IllegalStateException("이미 처리된 취소 요청이에요: " + cancelId);
        }
        if (result == Status.IN_PROGRESS) {
            throw new IllegalArgumentException("결과 상태가 필요해요");
        }
        this.status = result;
        this.decidedAt = now;
    }

    public Long getCancelId() {
        return cancelId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public Long getRequestId() {
        return requestId;
    }

    public String getReason() {
        return reason;
    }

    public Status getStatus() {
        return status;
    }

    public String getRequestedBy() {
        return requestedBy;
    }

    public LocalDateTime getRequestedAt() {
        return requestedAt;
    }

    public LocalDateTime getDecidedAt() {
        return decidedAt;
    }
}
