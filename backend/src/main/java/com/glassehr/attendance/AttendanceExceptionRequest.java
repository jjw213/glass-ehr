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
 * 근태 예외 신청 한 건(결근·지각·조퇴·외출, #285·#286). 테이블: V093·V103.
 * 공통 결재로 승인되면 간주(SCHEDULE) 실적에 반영한다({@link WorkHoursService}). 결재 결과로 상태가 한 번 바뀌고,
 * 승인된 신청은 취소 결재({@link ExceptionCancelApprovalHandler})가 승인되면 CANCELED 가 된다.
 */
@Entity
@Table(name = "attendance_exception_request")
public class AttendanceExceptionRequest {

    /**
     * 근태코드(ATTENDANCE_TYPE) 처리방식 중 예외 신청 구분(V103 ck_att_exc_req_kind). 결근 / 지각(시업을 minutes 만큼
     * 늦춤) / 조퇴(종업을 minutes 만큼 당김) / 외출(외출 시각 구간을 뺌).
     */
    public enum Kind { ABSENT, LATE, EARLY_LEAVE, OUTING }

    /** V103 ck_att_exc_req_status. CANCELED = 승인 후 취소 결재가 승인됨. */
    public enum Status { IN_PROGRESS, APPROVED, REJECTED, WITHDRAWN, CANCELED }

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

    /** 신청한 근태코드(ATTENDANCE_TYPE). kind 는 신청 당시 이 코드의 처리방식이다. */
    @Column(name = "exception_code", nullable = false, updatable = false)
    private String code;

    @Enumerated(EnumType.STRING)
    @Column(name = "exception_kind", nullable = false, updatable = false)
    private Kind kind;

    /** 지각·조퇴 분. 결근·외출이면 null(V103 ck_att_exc_req_minutes). */
    @Column(name = "minutes", updatable = false)
    private Integer minutes;

    /** 외출 시작·끝(근무일 0시부터 분, 각 시각이 다음 날이면 1440 이상). 외출만 값이 있다(V103 ck_att_exc_req_outing). */
    @Column(name = "outing_start_min", updatable = false)
    private Integer outingStartMin;

    @Column(name = "outing_end_min", updatable = false)
    private Integer outingEndMin;

    @Column(name = "reason", nullable = false, updatable = false)
    private String reason;

    /** 관리자 대리 등록이면 등록한 계정 아이디. 본인 신청은 null. */
    @Column(name = "registered_by", updatable = false)
    private String registeredBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    protected AttendanceExceptionRequest() {
    }

    /** 기본 코드(코드값 = 처리방식)로 하는 본인 신청. 결근·지각·조퇴만(테스트·이전 호출용). */
    AttendanceExceptionRequest(String enterCd, long empId, LocalDate workDate, Kind kind, Integer minutes,
            String reason, LocalDateTime requestedAt) {
        this(enterCd, empId, workDate, kind.name(), kind, minutes, null, null, reason, null, requestedAt);
    }

    AttendanceExceptionRequest(String enterCd, long empId, LocalDate workDate, String code, Kind kind,
            Integer minutes, Integer outingStartMin, Integer outingEndMin, String reason, String registeredBy,
            LocalDateTime requestedAt) {
        boolean usesMinutes = kind == Kind.LATE || kind == Kind.EARLY_LEAVE;
        if (usesMinutes == (minutes == null)) {
            throw new IllegalArgumentException("지각·조퇴만 분을 적어요");
        }
        if ((kind == Kind.OUTING) == (outingStartMin == null || outingEndMin == null)) {
            throw new IllegalArgumentException("외출만 시작·끝 시각을 적어요");
        }
        this.enterCd = enterCd;
        this.empId = empId;
        this.workDate = workDate;
        this.code = code;
        this.kind = kind;
        this.minutes = minutes;
        this.outingStartMin = outingStartMin;
        this.outingEndMin = outingEndMin;
        this.reason = reason;
        this.registeredBy = registeredBy;
        this.status = Status.IN_PROGRESS;
        this.requestedAt = requestedAt;
    }

    void decide(Status result, LocalDateTime now) {
        if (status != Status.IN_PROGRESS) {
            throw new IllegalStateException("이미 처리된 신청이에요: " + requestId);
        }
        if (result == Status.IN_PROGRESS || result == Status.CANCELED) {
            throw new IllegalArgumentException("결과 상태가 필요해요");
        }
        this.status = result;
        this.decidedAt = now;
    }

    /** 승인된 신청을 취소 결재 승인으로 없앤다. decidedAt 은 취소가 확정된 시각으로 바꾼다. */
    void cancel(LocalDateTime now) {
        if (status != Status.APPROVED) {
            throw new IllegalStateException("승인된 신청만 취소할 수 있어요: " + requestId);
        }
        this.status = Status.CANCELED;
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

    public String getCode() {
        return code;
    }

    public Kind getKind() {
        return kind;
    }

    public Integer getMinutes() {
        return minutes;
    }

    public Integer getOutingStartMin() {
        return outingStartMin;
    }

    public Integer getOutingEndMin() {
        return outingEndMin;
    }

    public String getReason() {
        return reason;
    }

    public String getRegisteredBy() {
        return registeredBy;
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
