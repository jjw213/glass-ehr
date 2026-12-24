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

/** 근태 구분 신청(#374). 법인 안에서만 찾는다. 삭제 메서드를 쓰지 않는다(이력). */
public interface AttendanceTypeRequestRepository extends JpaRepository<AttendanceTypeRequest, Long> {

    Optional<AttendanceTypeRequest> findByEnterCdAndRequestId(String enterCd, long requestId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from AttendanceTypeRequest r where r.enterCd = :enterCd and r.requestId = :id")
    Optional<AttendanceTypeRequest> findForUpdate(@Param("enterCd") String enterCd, @Param("id") long id);

    /** 기간이 [from, to]와 겹치는 해당 상태 신청. */
    @Query("select r from AttendanceTypeRequest r where r.enterCd = :enterCd and r.empId = :empId"
            + " and r.fromDate <= :to and r.toDate >= :from and r.status in :statuses")
    List<AttendanceTypeRequest> findOverlapping(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to,
            @Param("statuses") Collection<AttendanceTypeRequest.Status> statuses);

    /** 여러 사원의 기간이 [from, to]와 겹치는 해당 상태 신청(근태 현황). */
    @Query("select r from AttendanceTypeRequest r where r.enterCd = :enterCd and r.empId in :empIds"
            + " and r.fromDate <= :to and r.toDate >= :from and r.status in :statuses")
    List<AttendanceTypeRequest> findOverlappingForEmps(@Param("enterCd") String enterCd,
            @Param("empIds") Collection<Long> empIds, @Param("from") LocalDate from, @Param("to") LocalDate to,
            @Param("statuses") Collection<AttendanceTypeRequest.Status> statuses);

    List<AttendanceTypeRequest> findByEnterCdAndEmpIdOrderByFromDateDescRequestIdDesc(String enterCd, long empId,
            Pageable page);
}
