package com.glassehr.attendance;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 근태 구분 신청 취소 요청(#374). 법인 안에서만 찾는다. */
public interface AttendanceTypeCancelRepository extends JpaRepository<AttendanceTypeCancel, Long> {

    Optional<AttendanceTypeCancel> findByEnterCdAndCancelId(String enterCd, long cancelId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AttendanceTypeCancel c where c.enterCd = :enterCd and c.cancelId = :id")
    Optional<AttendanceTypeCancel> findForUpdate(@Param("enterCd") String enterCd, @Param("id") long id);

    boolean existsByEnterCdAndRequestIdAndStatus(String enterCd, long requestId, AttendanceTypeCancel.Status status);

    List<AttendanceTypeCancel> findByEnterCdAndRequestIdInOrderByCancelIdAsc(String enterCd,
            Collection<Long> requestIds);
}
