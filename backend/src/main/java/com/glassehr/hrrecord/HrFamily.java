package com.glassehr.hrrecord;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 사원의 가족 1명. 테이블: V094__hr_family_education_license.sql (#292).
 *
 * <p>가족의 주민등록번호는 저장하지 않는다(개인정보 보호법 minimizing, #292 결정). 생년월일만 둔다.
 * 관계 코드(FAMILY_RELATION)는 관리자가 공통코드로 추가·삭제하므로 로직이 코드값을 해석하지 않는다.
 */
@Entity
@Table(name = "hr_family")
public class HrFamily {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "family_id", nullable = false, updatable = false)
    private Long familyId;

    /** 사원 법인(#124). PK 는 DB 에서 (enter_cd, family_id). family_id 는 전체에서 유일하므로 JPA 식별자는 그대로 둔다. */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "relation_code", nullable = false)
    private String relationCode;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "birth_date")
    private LocalDate birthDate;

    /** 동거 여부. */
    @Column(name = "live_yn", nullable = false)
    private String liveYn;

    /** 부양 여부. */
    @Column(name = "support_yn", nullable = false)
    private String supportYn;

    @Column(name = "note")
    private String note;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected HrFamily() {
    }

    /** 등록·수정 API가 바꿀 수 있는 값. */
    public record Terms(String relationCode, String name, LocalDate birthDate, boolean live, boolean support,
            String note) {
    }

    HrFamily(String enterCd, long empId, Terms terms, LocalDateTime now) {
        this.enterCd = enterCd;
        this.empId = empId;
        this.createdAt = now;
        apply(terms, now);
    }

    void update(Terms t, LocalDateTime now) {
        apply(t, now);
    }

    private void apply(Terms t, LocalDateTime now) {
        this.relationCode = t.relationCode();
        this.name = t.name();
        this.birthDate = t.birthDate();
        this.liveYn = t.live() ? "Y" : "N";
        this.supportYn = t.support() ? "Y" : "N";
        this.note = t.note();
        this.updatedAt = now;
    }

    public Terms terms() {
        return new Terms(relationCode, name, birthDate, "Y".equals(liveYn), "Y".equals(supportYn), note);
    }

    public Long getFamilyId() {
        return familyId;
    }

    public Long getEmpId() {
        return empId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public String getRelationCode() {
        return relationCode;
    }

    public String getName() {
        return name;
    }

    public LocalDate getBirthDate() {
        return birthDate;
    }

    public boolean isLive() {
        return "Y".equals(liveYn);
    }

    public boolean isSupport() {
        return "Y".equals(supportYn);
    }

    public String getNote() {
        return note;
    }
}