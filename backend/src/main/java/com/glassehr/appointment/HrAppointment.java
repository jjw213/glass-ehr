package com.glassehr.appointment;

import com.glassehr.code.YnConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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
 * 인사발령 1건. 테이블: V014__hr_appointment.sql. 설계: docs/hr-appointment-design.md.
 *
 * <p>근로기준법 제23조 제1항(정당한 이유 없는 전직·휴직 등 금지): 사유를 반드시 적는다.
 * 확정 전에만 고치거나 지울 수 있다. 확정된 발령은 이력으로 남긴다(바뀐 내용은 새 발령으로 등록).
 */
@Entity
@Table(name = "hr_appointment")
public class HrAppointment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "appt_id", nullable = false, updatable = false)
    private Long apptId;

    @Column(name = "appt_no", nullable = false, updatable = false)
    private String apptNo;

    @Column(name = "appt_type_code", nullable = false)
    private String apptTypeCode;

    /**
     * 사원의 법인(#122). 이전·이후 부서 FK 가 (enter_cd, 부서) 복합이라 등록할 때 사원 법인을 넣는다.
     * 키·DEFAULT 전환은 인사발령 법인 이슈에서 한다.
     */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "effective_date", nullable = false)
    private LocalDate effectiveDate;

    @Column(name = "before_dept_id")
    private Long beforeDeptId;

    @Column(name = "before_job_grade_code")
    private String beforeJobGradeCode;

    @Column(name = "before_job_title_code")
    private String beforeJobTitleCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "before_emp_status")
    private EmpStatus beforeEmpStatus;

    @Column(name = "after_dept_id")
    private Long afterDeptId;

    @Column(name = "after_job_grade_code")
    private String afterJobGradeCode;

    @Column(name = "after_job_title_code")
    private String afterJobTitleCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "after_emp_status", nullable = false)
    private EmpStatus afterEmpStatus;

    /** 필수 여부는 발령코드별 사유 규칙(#142, V053). 값이 있으면 공백이 아니다. */
    @Column(name = "reason")
    private String reason;

    /** 퇴직 처리방식 발령의 퇴직사유 코드(RETIREMENT_REASON, #142). 다른 발령은 null. */
    @Column(name = "retire_reason_code")
    private String retireReasonCode;

    @Column(name = "leave_start_date")
    private LocalDate leaveStartDate;

    @Column(name = "leave_end_date")
    private LocalDate leaveEndDate;

    /** 휴직 유형(공통코드 LEAVE_OF_ABSENCE_TYPE, #115, V078). 휴직 기간이 있는 발령에만 있다. */
    @Column(name = "leave_type_code")
    private String leaveTypeCode;

    @Convert(converter = YnConverter.class)
    @Column(name = "confirmed_yn", nullable = false)
    private boolean confirmed;

    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    /** 인사발령 화면에서 신규 입사자 정보와 함께 사원을 만든 입사 발령(#446, V134). 확정 전에 지우면 사원도 지운다. */
    @Convert(converter = YnConverter.class)
    @Column(name = "new_hire_yn", nullable = false, updatable = false)
    private boolean newHire;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected HrAppointment() {
    }

    /** 발령 시점의 소속·직급·직책·재직상태. 입사 발령의 이전 값은 모두 null. */
    public record Snapshot(Long deptId, String jobGradeCode, String jobTitleCode, EmpStatus status) {

        static final Snapshot NONE = new Snapshot(null, null, null, null);
    }

    /**
     * 등록·수정 API가 정하는 내용(이전 값은 서비스가 사원 현재 값으로 채운다).
     * typeCode 는 발령코드(공통코드 APPOINTMENT_TYPE), 처리방식은 그 코드의 sys_type(#142).
     */
    public record Content(String typeCode, LocalDate effectiveDate, Snapshot before, Snapshot after,
            String reason, LocalDate leaveStartDate, LocalDate leaveEndDate, String retireReasonCode,
            String leaveTypeCode) {

        public Content(String typeCode, LocalDate effectiveDate, Snapshot before, Snapshot after, String reason,
                LocalDate leaveStartDate, LocalDate leaveEndDate, String retireReasonCode) {
            this(typeCode, effectiveDate, before, after, reason, leaveStartDate, leaveEndDate, retireReasonCode, null);
        }
    }

    HrAppointment(String enterCd, String apptNo, long empId, Content c, LocalDateTime now) {
        this(enterCd, apptNo, empId, c, false, now);
    }

    HrAppointment(String enterCd, String apptNo, long empId, Content c, boolean newHire, LocalDateTime now) {
        this.newHire = newHire;
        this.enterCd = enterCd;
        this.apptNo = apptNo;
        this.empId = empId;
        this.confirmed = false;
        this.createdAt = now;
        apply(c, now);
    }

    void update(Content c, LocalDateTime now) {
        requireUnconfirmed();
        apply(c, now);
    }

    /** 확정. 확정할 때 이전·이후 값을 다시 채운 내용을 함께 받는다. */
    void confirm(Content c, LocalDateTime now) {
        requireUnconfirmed();
        apply(c, now);
        this.confirmed = true;
        this.confirmedAt = now;
    }

    private void requireUnconfirmed() {
        if (confirmed) {
            throw new IllegalStateException("확정된 발령은 바꿀 수 없어요: " + apptNo);
        }
    }

    private void apply(Content c, LocalDateTime now) {
        this.apptTypeCode = c.typeCode();
        this.effectiveDate = c.effectiveDate();
        this.beforeDeptId = c.before().deptId();
        this.beforeJobGradeCode = c.before().jobGradeCode();
        this.beforeJobTitleCode = c.before().jobTitleCode();
        this.beforeEmpStatus = c.before().status();
        this.afterDeptId = c.after().deptId();
        this.afterJobGradeCode = c.after().jobGradeCode();
        this.afterJobTitleCode = c.after().jobTitleCode();
        this.afterEmpStatus = c.after().status();
        this.reason = c.reason();
        this.leaveStartDate = c.leaveStartDate();
        this.leaveEndDate = c.leaveEndDate();
        this.retireReasonCode = c.retireReasonCode();
        this.leaveTypeCode = c.leaveTypeCode();
        this.updatedAt = now;
    }

    public String getLeaveTypeCode() {
        return leaveTypeCode;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public Snapshot before() {
        return new Snapshot(beforeDeptId, beforeJobGradeCode, beforeJobTitleCode, beforeEmpStatus);
    }

    public Snapshot after() {
        return new Snapshot(afterDeptId, afterJobGradeCode, afterJobTitleCode, afterEmpStatus);
    }

    public Long getApptId() {
        return apptId;
    }

    public String getApptNo() {
        return apptNo;
    }

    public String getApptTypeCode() {
        return apptTypeCode;
    }

    public Long getEmpId() {
        return empId;
    }

    public LocalDate getEffectiveDate() {
        return effectiveDate;
    }

    public EmpStatus getAfterEmpStatus() {
        return afterEmpStatus;
    }

    public String getReason() {
        return reason;
    }

    public String getRetireReasonCode() {
        return retireReasonCode;
    }

    public LocalDate getLeaveStartDate() {
        return leaveStartDate;
    }

    public LocalDate getLeaveEndDate() {
        return leaveEndDate;
    }

    public boolean isNewHire() {
        return newHire;
    }

    public boolean isConfirmed() {
        return confirmed;
    }

    public LocalDateTime getConfirmedAt() {
        return confirmedAt;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }
}
