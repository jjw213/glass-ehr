package com.glassehr.attendance;

import com.glassehr.code.WorkRecognition;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 근태 구분 신청 한 건(출장·외근·재택·교육 등 처리방식 WORK 코드, #374). 테이블: V117 attendance_type_request.
 * 근태 예외 신청({@link AttendanceExceptionRequest})과 같은 상태 흐름이다. 공통 결재로 승인되면 그 기간 집계에
 * 코드 속성(근무 인정 방식)대로 반영하고({@link WorkHoursService}), 취소 결재가 승인되면 CANCELED 가 된다.
 */
@Entity
@Table(name = "attendance_type_request")
public class AttendanceTypeRequest {

    /** V117 ck_att_type_req_unit. 반일의 앞·뒤. */
    public enum HalfPart { AM, PM }

    /** V117 ck_att_type_req_status. */
    public enum Status { IN_PROGRESS, APPROVED, REJECTED, WITHDRAWN, CANCELED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "request_id", nullable = false, updatable = false)
    private Long requestId;

    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "type_code", nullable = false, updatable = false)
    private String code;

    @Column(name = "from_date", nullable = false, updatable = false)
    private LocalDate fromDate;

    @Column(name = "to_date", nullable = false, updatable = false)
    private LocalDate toDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "unit", nullable = false, updatable = false)
    private WorkRecognition.Unit unit;

    @Enumerated(EnumType.STRING)
    @Column(name = "half_part", updatable = false)
    private HalfPart halfPart;

    /** 시간 단위 시작·끝(근무일 0시부터 분, 다음 날이면 1440 이상). 시간 단위만. */
    @Column(name = "start_min", updatable = false)
    private Integer startMin;

    @Column(name = "end_min", updatable = false)
    private Integer endMin;

    @Column(name = "place", updatable = false)
    private String place;

    @Column(name = "reason", nullable = false, updatable = false)
    private String reason;

    @Column(name = "proof_file_name", updatable = false)
    private String proofFileName;

    @Column(name = "proof_content_type", updatable = false)
    private String proofContentType;

    @Lob
    @Basic(fetch = FetchType.LAZY)
    @Column(name = "proof_content", updatable = false)
    private byte[] proofContent;

    @Column(name = "proof_sha256", updatable = false)
    private String proofSha256;

    @Column(name = "registered_by", updatable = false)
    private String registeredBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    protected AttendanceTypeRequest() {
    }

    AttendanceTypeRequest(String enterCd, long empId, String code, LocalDate fromDate, LocalDate toDate,
            WorkRecognition.Unit unit, HalfPart halfPart, Integer startMin, Integer endMin, String place,
            String reason, LeaveRequest.Proof proof, String registeredBy, LocalDateTime requestedAt) {
        if ((unit == WorkRecognition.Unit.HALF_DAY) == (halfPart == null)) {
            throw new IllegalArgumentException("반일만 앞·뒤를 골라요");
        }
        if ((unit == WorkRecognition.Unit.HOUR) == (startMin == null || endMin == null)) {
            throw new IllegalArgumentException("시간 단위만 시작·끝 시각을 적어요");
        }
        this.enterCd = enterCd;
        this.empId = empId;
        this.code = code;
        this.fromDate = fromDate;
        this.toDate = toDate;
        this.unit = unit;
        this.halfPart = halfPart;
        this.startMin = startMin;
        this.endMin = endMin;
        this.place = place;
        this.reason = reason;
        if (proof != null) {
            this.proofFileName = proof.fileName();
            this.proofContentType = proof.contentType();
            this.proofContent = proof.content();
            this.proofSha256 = proof.sha256();
        }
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

    /** 승인된 신청을 취소 결재 승인으로 없앤다. */
    void cancel(LocalDateTime now) {
        if (status != Status.APPROVED) {
            throw new IllegalStateException("승인된 신청만 취소할 수 있어요: " + requestId);
        }
        this.status = Status.CANCELED;
        this.decidedAt = now;
    }

    /** 날짜 d 가 신청 기간 안인지. */
    boolean covers(LocalDate d) {
        return !d.isBefore(fromDate) && !d.isAfter(toDate);
    }

    public boolean hasProof() { return proofSha256 != null; }
    public Long getRequestId() { return requestId; }
    public String getEnterCd() { return enterCd; }
    public Long getEmpId() { return empId; }
    public String getCode() { return code; }
    public LocalDate getFromDate() { return fromDate; }
    public LocalDate getToDate() { return toDate; }
    public WorkRecognition.Unit getUnit() { return unit; }
    public HalfPart getHalfPart() { return halfPart; }
    public Integer getStartMin() { return startMin; }
    public Integer getEndMin() { return endMin; }
    public String getPlace() { return place; }
    public String getReason() { return reason; }
    public String getProofFileName() { return proofFileName; }
    public String getProofContentType() { return proofContentType; }
    public byte[] getProofContent() { return proofContent; }
    public String getRegisteredBy() { return registeredBy; }
    public Status getStatus() { return status; }
    public LocalDateTime getRequestedAt() { return requestedAt; }
    public LocalDateTime getDecidedAt() { return decidedAt; }
}
