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
 * 사원의 자격·면허 1건. 테이블: V094__hr_family_education_license.sql (#292).
 *
 * <p>자격 종류 코드(LICENSE_TYPE)는 대분류이고, 자격 이름(예: 정보처리기사)은 {@code licenseName} 에 따로 적는다.
 * 유효기간이 없는 자격은 {@code expiryDate} 를 비운다(만료 앞목록에는 나오지 않는다).
 */
@Entity
@Table(name = "hr_license")
public class HrLicense {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "license_id", nullable = false, updatable = false)
    private Long licenseId;

    /** 사원 법인(#124). PK 는 DB 에서 (enter_cd, license_id). license_id 는 전체에서 유일하므로 JPA 식별자는 그대로 둔다. */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    @Column(name = "license_type_code", nullable = false)
    private String licenseTypeCode;

    @Column(name = "license_name", nullable = false)
    private String licenseName;

    @Column(name = "issuer")
    private String issuer;

    @Column(name = "acquired_date")
    private LocalDate acquiredDate;

    /** 만료일. 유효기간이 없으면 비운다. */
    @Column(name = "expiry_date")
    private LocalDate expiryDate;

    @Column(name = "license_no")
    private String licenseNo;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    protected HrLicense() {
    }

    /** 등록·수정 API가 바꿀 수 있는 값. */
    public record Terms(String licenseTypeCode, String licenseName, String issuer, LocalDate acquiredDate,
            LocalDate expiryDate, String licenseNo) {
    }

    HrLicense(String enterCd, long empId, Terms terms, LocalDateTime now) {
        this.enterCd = enterCd;
        this.empId = empId;
        this.createdAt = now;
        apply(terms, now);
    }

    void update(Terms t, LocalDateTime now) {
        apply(t, now);
    }

    private void apply(Terms t, LocalDateTime now) {
        this.licenseTypeCode = t.licenseTypeCode();
        this.licenseName = t.licenseName();
        this.issuer = t.issuer();
        this.acquiredDate = t.acquiredDate();
        this.expiryDate = t.expiryDate();
        this.licenseNo = t.licenseNo();
        this.updatedAt = now;
    }

    public Terms terms() {
        return new Terms(licenseTypeCode, licenseName, issuer, acquiredDate, expiryDate, licenseNo);
    }

    public Long getLicenseId() {
        return licenseId;
    }

    public Long getEmpId() {
        return empId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public String getLicenseTypeCode() {
        return licenseTypeCode;
    }

    public String getLicenseName() {
        return licenseName;
    }

    public String getIssuer() {
        return issuer;
    }

    public LocalDate getAcquiredDate() {
        return acquiredDate;
    }

    public LocalDate getExpiryDate() {
        return expiryDate;
    }

    public String getLicenseNo() {
        return licenseNo;
    }
}