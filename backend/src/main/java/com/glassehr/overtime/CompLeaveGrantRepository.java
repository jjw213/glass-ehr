package com.glassehr.overtime;

import java.time.LocalDate;
import java.util.List;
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
}
