package com.glassehr.attendance;

import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 근태 예외 신청 취소 요청(#286). 법인 안에서만 찾는다. 삭제 메서드를 쓰지 않는다(이력). */
public interface AttendanceExceptionCancelRepository extends JpaRepository<AttendanceExceptionCancel, Long> {

    Optional<AttendanceExceptionCancel> findByEnterCdAndCancelId(String enterCd, long cancelId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AttendanceExceptionCancel c where c.enterCd = :enterCd and c.cancelId = :id")
    Optional<AttendanceExceptionCancel> findForUpdate(@Param("enterCd") String enterCd, @Param("id") long id);

    boolean existsByEnterCdAndRequestIdAndStatus(String enterCd, long requestId,
            AttendanceExceptionCancel.Status status);

    /** 신청들의 취소 요청(목록 화면에 마지막 취소 상태를 보이려고). */
    List<AttendanceExceptionCancel> findByEnterCdAndRequestIdInOrderByCancelIdAsc(String enterCd,
            Collection<Long> requestIds);
}
