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
 * 근태 예외 신청 한 건(결근·지각·조퇴, #285). 테이블: V093__attendance_exception_request.sql.
 * 공통 결재로 승인되면 간주(SCHEDULE) 실적에 반영한다({@link WorkHoursService}). 상태만 한 번 바뀐다.
 */
@Entity
@Table(name = "attendance_exception_request")
public class AttendanceExceptionRequest {

    /** V093 ck_att_exc_req_kind. 결근 / 지각(시업을 minutes 만큼 늦춤) / 조퇴(종업을 minutes 만큼 당김). */
    public enum Kind { ABSENT, LATE, EARLY_LEAVE }

    /** V093 ck_att_exc_req_status. */
    public enum Status { IN_PROGRESS, APPROVED, REJECTED, WITHDRAWN }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "request_id", nullable = false, updatable = false)
    private Long requestId;

    /** 법인 코드. PK 는 DB 에서 (enter_cd, request_id). */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "work_date", nullable = false, updatable = false)
    private LocalDate workDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "exception_kind", nullable = false, updatable = false)
    private Kind kind;

    /** 지각·조퇴 분. 결근이면 null(V093 ck_att_exc_req_minutes). */
    @Column(name = "minutes", updatable = false)
    private Integer minutes;

    @Column(name = "reason", nullable = false, updatable = false)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    protected AttendanceExceptionRequest() {
    }

    AttendanceExceptionRequest(String enterCd, long empId, LocalDate workDate, Kind kind, Integer minutes,
            String reason, LocalDateTime requestedAt) {
        if ((kind == Kind.ABSENT) != (minutes == null)) {
            throw new IllegalArgumentException("지각·조퇴만 분을 적어요");
        }
        this.enterCd = enterCd;
        this.empId = empId;
        this.workDate = workDate;
        this.kind = kind;
        this.minutes = minutes;
        this.reason = reason;
        this.status = Status.IN_PROGRESS;
        this.requestedAt = requestedAt;
    }

    void decide(Status result, LocalDateTime now) {
        if (status != Status.IN_PROGRESS) {
            throw new IllegalStateException("이미 처리된 신청이에요: " + requestId);
        }
        if (result == Status.IN_PROGRESS) {
            throw new IllegalArgumentException("결과 상태가 필요해요");
        }
        this.status = result;
        this.decidedAt = now;
    }

    public Long getRequestId() {
        return requestId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public Long getEmpId() {
        return empId;
    }

    public LocalDate getWorkDate() {
        return workDate;
    }

    public Kind getKind() {
        return kind;
    }

    public Integer getMinutes() {
        return minutes;
    }

    public String getReason() {
        return reason;
    }

    public Status getStatus() {
        return status;
    }

    public LocalDateTime getRequestedAt() {
        return requestedAt;
    }

    public LocalDateTime getDecidedAt() {
        return decidedAt;
    }
}
