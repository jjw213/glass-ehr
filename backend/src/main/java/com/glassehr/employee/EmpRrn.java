package com.glassehr.employee;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

/**
 * 사원 주민등록번호 암호문. 테이블: V009__employee.sql(emp_rrn). 평문 컬럼은 없다(docs/rrn-design.md 2장).
 * 사원 기본정보 엔티티와 분리해 기본 조회에서 함께 읽히지 않게 한다.
 */
@Entity
@Table(name = "emp_rrn")
public class EmpRrn {

    @Id
    @Column(name = "emp_id", nullable = false, updatable = false)
    private Long empId;

    /** 사원 법인(#123). PK 는 DB 에서 (enter_cd, emp_id). emp_id 는 전체에서 유일하므로 JPA 식별자는 emp_id 로 둔다. */
    @Column(name = "enter_cd", nullable = false, updatable = false)
    private String enterCd;

    @Column(name = "rrn_enc", nullable = false)
    private byte[] rrnEnc;

    @Column(name = "rrn_masked", nullable = false)
    private String rrnMasked;

    @Column(name = "rrn_hash", nullable = false)
    private byte[] rrnHash;

    @Column(name = "key_version", nullable = false)
    private Integer keyVersion;

    /**
     * 어떤 키로 암호화했는가(#179, V062). SERVER = 서버 마스터 키 직접(옛 방식, key_version = 마스터 키 버전),
     * TENANT = 고객사 DEK(key_version = tenant_key.key_version).
     */
    @Column(name = "key_scope", nullable = false)
    private String keyScope;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Column(name = "updated_by", nullable = false)
    private String updatedBy;

    protected EmpRrn() {
    }

    EmpRrn(String enterCd, long empId, RrnCrypto.Sealed sealed, String masked, byte[] hash, String actorId,
            LocalDateTime now) {
        this.enterCd = enterCd;
        this.empId = empId;
        this.createdAt = now;
        replace(sealed, masked, hash, actorId, now);
    }

    /** sealed 는 고객사 DEK 로 암호화한 값(key_version = 고객사 키 버전). */
    void replace(RrnCrypto.Sealed sealed, String masked, byte[] hash, String actorId, LocalDateTime now) {
        reseal(sealed, hash);
        this.rrnMasked = masked;
        this.updatedBy = actorId;
        this.updatedAt = now;
    }

    /** 키 교체·기존 데이터 이전: 같은 번호를 고객사 DEK 로 다시 암호화한 값으로 바꾼다. 내용 변경이 아니라 수정자는 그대로 둔다. */
    void reseal(RrnCrypto.Sealed sealed, byte[] hash) {
        this.rrnEnc = sealed.cipherText();
        this.keyVersion = sealed.keyVersion();
        this.keyScope = TenantRrnKeys.SCOPE_TENANT;
        this.rrnHash = hash;
    }

    public String getKeyScope() {
        return keyScope;
    }

    public Long getEmpId() {
        return empId;
    }

    public String getEnterCd() {
        return enterCd;
    }

    public byte[] getRrnEnc() {
        return rrnEnc;
    }

    public String getRrnMasked() {
        return rrnMasked;
    }

    public byte[] getRrnHash() {
        return rrnHash;
    }

    public int getKeyVersion() {
        return keyVersion;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    @Override
    public String toString() {
        return "EmpRrn[empId=" + empId + ", masked=" + rrnMasked + ", keyScope=" + keyScope + ", keyVersion="
                + keyVersion + "]";
    }
}
