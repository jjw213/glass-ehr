package com.glassehr.attendance;

import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 근태 예외 신청(#285). 법인 안에서만 찾는다. 삭제 메서드를 쓰지 않는다(이력). */
public interface AttendanceExceptionRequestRepository extends JpaRepository<AttendanceExceptionRequest, Long> {

    Optional<AttendanceExceptionRequest> findByEnterCdAndRequestId(String enterCd, long requestId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from AttendanceExceptionRequest r where r.enterCd = :enterCd and r.requestId = :id")
    Optional<AttendanceExceptionRequest> findForUpdate(@Param("enterCd") String enterCd, @Param("id") long id);

    /** [from, to] 근무일의 해당 상태 신청. */
    List<AttendanceExceptionRequest> findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(String enterCd, long empId,
            LocalDate from, LocalDate to, Collection<AttendanceExceptionRequest.Status> statuses);

    List<AttendanceExceptionRequest> findByEnterCdAndEmpIdOrderByWorkDateDescRequestIdDesc(String enterCd, long empId,
            Pageable page);
}
