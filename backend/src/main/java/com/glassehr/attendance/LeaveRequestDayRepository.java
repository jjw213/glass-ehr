package com.glassehr.attendance;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 휴가 신청의 휴가일(#34). 법인 안에서만 찾는다. */
public interface LeaveRequestDayRepository extends JpaRepository<LeaveRequestDay, LeaveRequestDay.Key> {

    List<LeaveRequestDay> findByEnterCdAndRequestIdOrderByLeaveDateAsc(String enterCd, long requestId);

    @Query("select d from LeaveRequestDay d where d.enterCd = :enterCd and d.requestId in :ids"
            + " and d.leaveDate between :from and :to order by d.leaveDate")
    List<LeaveRequestDay> findDays(@Param("enterCd") String enterCd, @Param("ids") Collection<Long> requestIds,
            @Param("from") LocalDate from, @Param("to") LocalDate to);
}
