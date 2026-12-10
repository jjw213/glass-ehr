package com.glassehr.overtime;

import java.time.LocalDate;
import java.util.List;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 보상휴가 발생 내역은 법인 안에서만 찾는다(#161). */
public interface CompLeaveGrantRepository extends JpaRepository<CompLeaveGrant, Long> {

    boolean existsByEnterCdAndRequestId(String enterCd, long requestId);

    /** 사용기한(expires_on)이 asOf 전에 끝났는데 남은 시간이 있는 내역. */
    @Query("select g from CompLeaveGrant g where g.enterCd = :enterCd and g.expiresOn < :asOf"
            + " and g.usedMinutes < g.grantedMinutes order by g.expiresOn, g.empId, g.grantId")
    List<CompLeaveGrant> findExpiredUnused(@Param("enterCd") String enterCd, @Param("asOf") LocalDate asOf);

    /** 같은 발생 내역을 서로 다른 귀속월에서 동시에 수집하지 못하도록 잠근다. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from CompLeaveGrant g where g.enterCd = :enterCd and g.grantId = :grantId")
    Optional<CompLeaveGrant> findForUpdate(@Param("enterCd") String enterCd, @Param("grantId") long grantId);
}
