package com.glassehr.hrrecord;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;

/**
 * 사원의 학력 1건(학교 하나). 테이블: V094__hr_family_education_license.sql (#292).
 *
 * <p>입학·졸업일은 "연월"이므로 그 달 1일로 맞춘다(DB CHECK: enter_ym = TRUNC(enter_ym,'MM'), grad_ym = TRUNC(grad_ym,'MM')).
 * 재학 중이면 졸업 연월을 비운다. 법령 수치가 없는 사원이 넣는 기록 정보라 조문 근거는 없다.
 */
@Entity
@Table(name = "hr_education")
public class HrEducation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "education_id", nullable = false, updatable = false)
    private Long educationId;

    /** 사원 법인(#124). PK 는 DB 에서 (enter_cd, education_id). education_id 는 전체에서 유일하므로 JPA 식별자는 그대로 둔다. */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "school_type_code", nullable = false)
    private String schoolTypeCode;

    @Column(name = "school_name", nullable = false)
    private String schoolName;

    @Column(name = "major")
    private String major;

    /** 입학 연월(그 달 1일). */
    @Column(name = "enter_ym")
    private LocalDate enterYm;

    /** 졸업 연월(그 달 1일). 재학 중이면 비운다. */
    @Column(name = "grad_ym")
    private LocalDate gradYm;

    @Column(name = "graduate_type_code")
    private String graduateTypeCode;

    @Column(name = "note")
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected HrEducation() {
    }

    /** 등록·수정 API가 바꿀 수 있는 값. 연도는 그대로 두고 달 1일로 맞춘다. */
    public record Terms(String schoolTypeCode, String schoolName, String major, LocalDate enterYm, LocalDate gradYm,
            String graduateTypeCode, String note) {
    }

    HrEducation(String enterCd, long empId, Terms terms, LocalDateTime now) {
        this.enterCd = enterCd;
        this.empId = empId;
        this.createdAt = now;
        apply(terms, now);
    }

    void update(Terms t, LocalDateTime now) {
        apply(t, now);
    }

    private void apply(Terms t, LocalDateTime now) {
        this.schoolTypeCode = t.schoolTypeCode();
        this.schoolName = t.schoolName();
        this.major = t.major();
        this.enterYm = atFirstOfMonth(t.enterYm());
        this.gradYm = atFirstOfMonth(t.gradYm());
        this.graduateTypeCode = t.graduateTypeCode();
        this.note = t.note();
        this.updatedAt = now;
    }

    /** 그 달 1일. 연월은 DAY OF MONTH 를 버리므로 DB CHECK(TRUNC(...,'MM'))를 앱에서도 맞춘다. */
    static LocalDate atFirstOfMonth(LocalDate date) {
        return date == null ? null : date.with(TemporalAdjusters.firstDayOfMonth());
    }

    public Terms terms() {
        return new Terms(schoolTypeCode, schoolName, major, enterYm, gradYm, graduateTypeCode, note);
    }

    public Long getEducationId() {
        return educationId;
    }

    public Long getEmpId() {
        return empId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public String getSchoolTypeCode() {
        return schoolTypeCode;
    }

    public String getSchoolName() {
        return schoolName;
    }

    public String getMajor() {
        return major;
    }

    public LocalDate getEnterYm() {
        return enterYm;
    }

    public LocalDate getGradYm() {
        return gradYm;
    }

    public String getGraduateTypeCode() {
        return graduateTypeCode;
    }

    public String getNote() {
        return note;
    }
}