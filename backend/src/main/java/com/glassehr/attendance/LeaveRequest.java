package com.glassehr.attendance;

import com.glassehr.code.YnConverter;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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
 * 휴가 신청 한 건(#34). 테이블: V080__leave_request.sql. 상태와 반려 사유·확정 시각만 한 번 바뀐다.
 * 휴가일은 {@link LeaveRequestDay}(소정근로일만).
 */
@Entity
@Table(name = "leave_request")
public class LeaveRequest {

    /** 휴가 종류 처리방식. V082 ck_leave_request_process(법정휴가 STATUTORY 는 #36). */
    public enum ProcessType { ANNUAL, STATUTORY, COMPANY, UNPAID }

    /** 출산전후휴가 산전 분할 사유(근로기준법 시행령 제43조제1항제1호~제3호). NONE = 법정 사유 없음. V082. */
    public enum SplitReason { MISCARRIAGE_HISTORY, AGE_40_OR_OVER, MISCARRIAGE_RISK_DIAGNOSIS, NONE }

    /** 출산 정보(임신·출산 민감정보, #36). 신청자·결재자·전체 조회 권한자만 본다. */
    public record BirthInfo(LocalDate dueDate, LocalDate birthDate, Boolean multipleBirth, Boolean premature,
            SplitReason prenatalSplitReason) {
    }

    /** V080·V119 ck_leave_request_unit. HOUR 시간 단위(#357, 지금은 외부 근태 가져오기만 넣는다). */
    public enum Unit { DAY, HALF_AM, HALF_PM, HOUR }

    /** V080·V119 ck_leave_request_status. CANCELED 는 되돌린 가져온 휴가(#357). */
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

    @Column(name = "leave_type_code", nullable = false, updatable = false)
    private String leaveTypeCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "process_type", nullable = false, updatable = false)
    private ProcessType processType;

    @Convert(converter = YnConverter.class)
    @Column(name = "paid_yn", nullable = false, updatable = false)
    private Boolean paid;

    @Enumerated(EnumType.STRING)
    @Column(name = "leave_unit", nullable = false, updatable = false)
    private Unit leaveUnit;

    @Column(name = "start_date", nullable = false, updatable = false)
    private LocalDate startDate;

    @Column(name = "end_date", nullable = false, updatable = false)
    private LocalDate endDate;

    @Column(name = "days_num", nullable = false, updatable = false)
    private Long daysNum;

    @Column(name = "days_den", nullable = false, updatable = false)
    private Long daysDen;

    @Column(name = "reason", updatable = false)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "reject_reason")
    private String rejectReason;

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

    @Column(name = "requested_by", nullable = false, updatable = false)
    private String requestedBy;

    @Column(name = "requested_at", nullable = false, updatable = false)
    private LocalDateTime requestedAt;

    @Column(name = "decided_at")
    private LocalDateTime decidedAt;

    /** 외부 근태 가져오기 묶음(V119, #357). 가져온 휴가만 값이 있다. */
    @Column(name = "import_batch_id")
    private Long importBatchId;

    @Column(name = "due_date", updatable = false)
    private LocalDate dueDate;

    @Column(name = "birth_date", updatable = false)
    private LocalDate birthDate;

    @Convert(converter = YnConverter.class)
    @Column(name = "multiple_birth_yn", updatable = false)
    private Boolean multipleBirth;

    @Convert(converter = YnConverter.class)
    @Column(name = "premature_yn", updatable = false)
    private Boolean premature;

    @Enumerated(EnumType.STRING)
    @Column(name = "prenatal_split_reason", updatable = false)
    private SplitReason prenatalSplitReason;

    protected LeaveRequest() {
    }

    /** 법정휴가(출산전후휴가·배우자 출산휴가)의 출산 정보. 저장 전에만 넣는다. */
    void setBirthInfo(BirthInfo info) {
        if (requestId != null || processType != ProcessType.STATUTORY) {
            throw new IllegalStateException("출산 정보는 저장 전 법정휴가에만 넣어요");
        }
        this.dueDate = info.dueDate();
        this.birthDate = info.birthDate();
        this.multipleBirth = info.multipleBirth();
        this.premature = info.premature();
        this.prenatalSplitReason = info.prenatalSplitReason();
    }

    public LocalDate getDueDate() { return dueDate; }
    public LocalDate getBirthDate() { return birthDate; }

    /** 출산 정보. 없으면 null. */
    public BirthInfo getBirthInfo() {
        if (dueDate == null && birthDate == null) {
            return null;
        }
        return new BirthInfo(dueDate, birthDate, multipleBirth, premature, prenatalSplitReason);
    }

    /** 결재 중으로 만든다. 일수는 분수(daysNum / daysDen). */
    public LeaveRequest(String enterCd, long empId, String leaveTypeCode, ProcessType processType, boolean paid,
            Unit leaveUnit, LocalDate startDate, LocalDate endDate, long daysNum, long daysDen, String reason,
            Proof proof, String requestedBy, LocalDateTime requestedAt) {
        this.enterCd = enterCd;
        this.empId = empId;
        this.leaveTypeCode = leaveTypeCode;
        this.processType = processType;
        this.paid = paid;
        this.leaveUnit = leaveUnit;
        this.startDate = startDate;
        this.endDate = endDate;
        this.daysNum = daysNum;
        this.daysDen = daysDen;
        this.reason = reason;
        if (proof != null) {
            this.proofFileName = proof.fileName();
            this.proofContentType = proof.contentType();
            this.proofContent = proof.content();
            this.proofSha256 = proof.sha256();
        }
        this.requestedBy = requestedBy;
        this.requestedAt = requestedAt;
        this.status = Status.IN_PROGRESS;
    }

    /** 증빙 파일. sha256 은 소문자 16진수 64자. */
    public record Proof(String fileName, String contentType, byte[] content, String sha256) {
    }

    /**
     * 결재 결과 반영. 결재 중일 때만 한 번 바뀐다. 반려는 사유가 있어야 한다(연차 반려는 근로기준법 제60조 제5항 단서의
     * 시기변경권 행사 기록).
     */
    void decide(Status result, String rejectReasonText, LocalDateTime at) {
        if (status != Status.IN_PROGRESS || result == Status.IN_PROGRESS) {
            throw new IllegalStateException("이미 처리된 휴가 신청이에요: " + requestId);
        }
        if (result == Status.REJECTED && (rejectReasonText == null || rejectReasonText.isBlank())) {
            throw new IllegalArgumentException("반려 사유가 없어요: " + requestId);
        }
        this.status = result;
        this.rejectReason = result == Status.REJECTED ? rejectReasonText.strip() : null;
        this.decidedAt = at;
    }

    /** 외부 근태 가져오기(#357): 결재 없이 승인 상태로 만들고 묶음 번호를 남긴다. */
    void approveImported(long batchId, LocalDateTime at) {
        decide(Status.APPROVED, null, at);
        this.importBatchId = batchId;
    }

    /** 가져온 승인 휴가를 되돌린다(묶음 되돌리기·같은 날 다시 가져오기). */
    void cancelImported() {
        if (importBatchId == null || status != Status.APPROVED) {
            throw new IllegalStateException("가져온 승인 휴가만 취소할 수 있어요: " + requestId);
        }
        this.status = Status.CANCELED;
    }

    public Long getImportBatchId() { return importBatchId; }
    public boolean isPaid() { return Boolean.TRUE.equals(paid); }
    public boolean hasProof() { return proofSha256 != null; }
    public Long getRequestId() { return requestId; }
    public String getEnterCd() { return enterCd; }
    public Long getEmpId() { return empId; }
    public String getLeaveTypeCode() { return leaveTypeCode; }
    public ProcessType getProcessType() { return processType; }
    public Unit getLeaveUnit() { return leaveUnit; }
    public LocalDate getStartDate() { return startDate; }
    public LocalDate getEndDate() { return endDate; }
    public long getDaysNum() { return daysNum; }
    public long getDaysDen() { return daysDen; }
    public String getReason() { return reason; }
    public Status getStatus() { return status; }
    public String getRejectReason() { return rejectReason; }
    public String getProofFileName() { return proofFileName; }
    public String getProofContentType() { return proofContentType; }
    public byte[] getProofContent() { return proofContent; }
    public String getProofSha256() { return proofSha256; }
    public String getRequestedBy() { return requestedBy; }
    public LocalDateTime getRequestedAt() { return requestedAt; }
    public LocalDateTime getDecidedAt() { return decidedAt; }
}
