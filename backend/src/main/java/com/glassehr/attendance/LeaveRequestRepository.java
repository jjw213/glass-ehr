package com.glassehr.attendance;

import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 휴가 신청(#34). 법인 안에서만 찾는다. 삭제 메서드를 쓰지 않는다(이력). */
public interface LeaveRequestRepository extends JpaRepository<LeaveRequest, Long> {

    Optional<LeaveRequest> findByEnterCdAndRequestId(String enterCd, long requestId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from LeaveRequest r where r.enterCd = :enterCd and r.requestId = :id")
    Optional<LeaveRequest> findForUpdate(@Param("enterCd") String enterCd, @Param("id") long id);

    /** 사원들의 신청 중 [from, to]와 겹치는 것(상태 지정). 시작일 순. */
    @Query("select r from LeaveRequest r where r.enterCd = :enterCd and r.empId in :empIds"
            + " and r.status in :statuses and r.startDate <= :to and r.endDate >= :from"
            + " order by r.startDate, r.requestId")
    List<LeaveRequest> findOverlapping(@Param("enterCd") String enterCd, @Param("empIds") Collection<Long> empIds,
            @Param("statuses") Collection<LeaveRequest.Status> statuses, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** 한 사원의 휴가 종류별 신청(상태 지정) 중 [from, to]와 겹치는 것. 연간 한도 계산용. */
    @Query("select r from LeaveRequest r where r.enterCd = :enterCd and r.empId = :empId"
            + " and r.leaveTypeCode = :code and r.status in :statuses and r.startDate <= :to and r.endDate >= :from")
    List<LeaveRequest> findByTypeOverlapping(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("code") String code, @Param("statuses") Collection<LeaveRequest.Status> statuses,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 한 사원의 처리방식·상태별 신청, 신청 순. 결재 중 연차가 잡아 둔 일수 계산용. */
    List<LeaveRequest> findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(String enterCd, long empId,
            LeaveRequest.ProcessType processType, LeaveRequest.Status status);

    /** 법인 내 지정 사원들의 상태·처리방식별 신청(직원별 휴가 요약의 결재 중 일수, #344). */
    List<LeaveRequest> findByEnterCdAndEmpIdInAndStatusAndProcessTypeIn(String enterCd, Collection<Long> empIds,
            LeaveRequest.Status status, Collection<LeaveRequest.ProcessType> processTypes);

    /** 한 사원의 신청 이력, 시작일 최근 먼저. */
    List<LeaveRequest> findByEnterCdAndEmpIdAndStartDateLessThanEqualAndEndDateGreaterThanEqualOrderByStartDateDescRequestIdDesc(
            String enterCd, long empId, LocalDate to, LocalDate from);

    /** 외부 근태 가져오기(#357): 한 묶음이 넣은 상태별 휴가. */
    List<LeaveRequest> findByEnterCdAndImportBatchIdAndStatus(String enterCd, Long importBatchId,
            LeaveRequest.Status status);

    /** 외부 근태 가져오기(#357): 같은 사원·날짜를 다시 가져올 때 이전에 가져온 휴가(하루짜리). */
    List<LeaveRequest> findByEnterCdAndEmpIdAndStartDateAndStatusAndImportBatchIdIsNotNull(String enterCd,
            long empId, LocalDate startDate, LeaveRequest.Status status);
}
