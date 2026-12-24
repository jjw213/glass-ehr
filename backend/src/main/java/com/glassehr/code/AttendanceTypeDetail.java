package com.glassehr.code;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 근태 구분(ATTENDANCE_TYPE, 처리방식 WORK) 코드별 속성(V116 attendance_type_detail, #373). 코드와 1:1이며
 * 코드를 지울 때 함께 지운다. 휴가 종류의 {@link AttendanceLeaveType} 과 같은 방식이다. 법령 수치 없음(회사 운영 속성).
 */
@Entity
@Table(name = "attendance_type_detail")
@IdClass(AttendanceTypeDetail.Key.class)
public class AttendanceTypeDetail {

    /** 복합키 (enter_cd, code). */
    public record Key(String enterCd, String code) implements Serializable {
    }

    @Id
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Id
    @Column(name = "code", nullable = false, updatable = false)
    private String code;

    @Column(name = "group_code", nullable = false, updatable = false)
    private String groupCode = CodeGroups.ATTENDANCE_TYPE;

    @Enumerated(EnumType.STRING)
    @Column(name = "work_recognition", nullable = false)
    private WorkRecognition workRecognition;

    @Convert(converter = YnConverter.class)
    @Column(name = "unit_day_yn", nullable = false)
    private Boolean unitDay;

    @Convert(converter = YnConverter.class)
    @Column(name = "unit_half_day_yn", nullable = false)
    private Boolean unitHalfDay;

    @Convert(converter = YnConverter.class)
    @Column(name = "unit_hour_yn", nullable = false)
    private Boolean unitHour;

    @Convert(converter = YnConverter.class)
    @Column(name = "record_exempt_yn", nullable = false)
    private Boolean recordExempt;

    @Convert(converter = YnConverter.class)
    @Column(name = "approval_required_yn", nullable = false)
    private Boolean approvalRequired;

    @Convert(converter = YnConverter.class)
    @Column(name = "proof_required_yn", nullable = false)
    private Boolean proofRequired;

    @Convert(converter = YnConverter.class)
    @Column(name = "place_required_yn", nullable = false)
    private Boolean placeRequired;

    /** 근태 현황·근태표 칸에 보일 이름. null = 코드명. */
    @Column(name = "display_name")
    private String displayName;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected AttendanceTypeDetail() {
    }

    AttendanceTypeDetail(String enterCd, String code, LocalDateTime now) {
        this.enterCd = enterCd;
        this.code = code;
        this.createdAt = now;
        this.updatedAt = now;
    }

    void change(WorkRecognition workRecognition, boolean unitDay, boolean unitHalfDay, boolean unitHour,
            boolean recordExempt, boolean approvalRequired, boolean proofRequired, boolean placeRequired,
            String displayName, LocalDateTime now) {
        this.workRecognition = workRecognition;
        this.unitDay = unitDay;
        this.unitHalfDay = unitHalfDay;
        this.unitHour = unitHour;
        this.recordExempt = recordExempt;
        this.approvalRequired = approvalRequired;
        this.proofRequired = proofRequired;
        this.placeRequired = placeRequired;
        this.displayName = displayName;
        this.updatedAt = now;
    }

    /** 이 코드로 이 단위를 신청할 수 있는지. */
    public boolean allows(WorkRecognition.Unit unit) {
        return switch (unit) {
            case DAY -> unitDay;
            case HALF_DAY -> unitHalfDay;
            case HOUR -> unitHour;
        };
    }

    /**
     * 이 코드 속성(근무 인정 방식·사용 단위)으로 인정하는 근무 분. 코드가 허용하지 않는 단위면 거부한다.
     * 인자는 {@link WorkRecognition#recognizedMinutes} 와 같다.
     */
    public int recognizedMinutes(WorkRecognition.Unit unit, int scheduledMinutes, Integer recordedMinutes,
            int requestedMinutes) {
        if (!allows(unit)) {
            throw new IllegalArgumentException("이 근태 구분은 이 단위로 쓸 수 없어요: " + unit);
        }
        return workRecognition.recognizedMinutes(unit, scheduledMinutes, recordedMinutes, requestedMinutes);
    }

    /** 미출근·퇴근 누락을 표시할지. 출퇴근 기록 면제 코드면 표시하지 않는다. */
    public boolean flagsMissingRecord() {
        return !recordExempt;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public String getCode() {
        return code;
    }

    public WorkRecognition getWorkRecognition() {
        return workRecognition;
    }

    public boolean isUnitDay() {
        return unitDay;
    }

    public boolean isUnitHalfDay() {
        return unitHalfDay;
    }

    public boolean isUnitHour() {
        return unitHour;
    }

    public boolean isRecordExempt() {
        return recordExempt;
    }

    public boolean isApprovalRequired() {
        return approvalRequired;
    }

    public boolean isProofRequired() {
        return proofRequired;
    }

    public boolean isPlaceRequired() {
        return placeRequired;
    }

    public String getDisplayName() {
        return displayName;
    }
}
