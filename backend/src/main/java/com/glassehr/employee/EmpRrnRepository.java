package com.glassehr.employee;

import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * 주민등록번호 암호문. 법인별 테이블이므로 상속 메서드(findById 등)는 쓰지 않고 첫 인자로 enterCd 를 받는 메서드만 쓴다
 * (docs/tenant-design.md 5.2, #123). HMAC 중복 검사도 법인 안에서만 한다(같은 사람이 두 법인에 재직할 수 있음, 3.2 ※).
 * 고객사 키 재암호화 배치(#179)만 고객사의 모든 법인 행을 고객사 ID 로 읽는다.
 */
public interface EmpRrnRepository extends JpaRepository<EmpRrn, Long> {

    Optional<EmpRrn> findByEnterCdAndEmpId(String enterCd, Long empId);

    /** 해지 고객사 내보내기(#181)에서 법인의 모든 행을 사원 ID 순으로 읽는다. */
    List<EmpRrn> findByEnterCdOrderByEmpIdAsc(String enterCd);

    boolean existsByEnterCdAndRrnHash(String enterCd, byte[] rrnHash);

    boolean existsByEnterCdAndRrnHashAndEmpIdNot(String enterCd, byte[] rrnHash, Long empId);

    /** 고객사 현재 키(version)로 옮겨야 하는 행(SERVER 이거나 다른 버전), emp_id 순으로 afterEmpId 다음부터. */
    @Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM EmpRrn r WHERE r.enterCd IN"
            + " (SELECT c.enterCd FROM EnterCompany c WHERE c.tenantId = :tenantId)"
            + " AND (r.keyScope <> 'TENANT' OR r.keyVersion <> :version) AND r.empId > :afterEmpId ORDER BY r.empId")
    List<EmpRrn> findPendingForTenant(@Param("tenantId") String tenantId, @Param("version") int version,
            @Param("afterEmpId") long afterEmpId, Pageable page);

    @Query("SELECT COUNT(r) FROM EmpRrn r WHERE r.enterCd IN"
            + " (SELECT c.enterCd FROM EnterCompany c WHERE c.tenantId = :tenantId)")
    long countForTenant(@Param("tenantId") String tenantId);

    @Query("SELECT COUNT(r) FROM EmpRrn r WHERE r.enterCd IN"
            + " (SELECT c.enterCd FROM EnterCompany c WHERE c.tenantId = :tenantId)"
            + " AND (r.keyScope <> 'TENANT' OR r.keyVersion <> :version)")
    long countPendingForTenant(@Param("tenantId") String tenantId, @Param("version") int version);

    @Query("SELECT COUNT(r) FROM EmpRrn r WHERE r.enterCd IN"
            + " (SELECT c.enterCd FROM EnterCompany c WHERE c.tenantId = :tenantId) AND r.keyScope <> 'TENANT'")
    long countServerScopedForTenant(@Param("tenantId") String tenantId);
}
