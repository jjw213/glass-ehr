package com.glassehr.overtime;

import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 연장·휴일근로 신청은 법인 안에서만 찾는다(#127). */
public interface OvertimeRequestRepository extends JpaRepository<OvertimeRequest, Long> {

    Optional<OvertimeRequest> findByEnterCdAndRequestId(String enterCd, long requestId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from OvertimeRequest r where r.enterCd = :enterCd and r.requestId = :id")
    Optional<OvertimeRequest> findForUpdate(@Param("enterCd") String enterCd, @Param("id") long id);

    List<OvertimeRequest> findByEnterCdAndEmpIdOrderByWorkDateDescStartAtDesc(String enterCd, long empId,
            Pageable page);

    /** [from, to] 근로일의 해당 상태 신청. */
    List<OvertimeRequest> findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(String enterCd, long empId,
            LocalDate from, LocalDate to, Collection<OvertimeRequest.Status> statuses);

    /** 같은 근로일에 승인된 동일 종류 신청. 휴일근로의 일 기준 가산 구간을 합산할 때 사용한다. */
    List<OvertimeRequest> findByEnterCdAndEmpIdAndWorkDateAndWorkKindAndStatus(String enterCd, long empId,
            LocalDate workDate, OvertimeRequest.Kind workKind, OvertimeRequest.Status status);

    /** [from, to] 근로일의 승인 신청 중 그 보상 방식이 아닌 것(#161: 가산수당 계산 대상 고르기). */
    List<OvertimeRequest> findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodNotOrderByWorkDateAscStartAtAsc(
            String enterCd, long empId, LocalDate from, LocalDate to, OvertimeRequest.Status status,
            CompensationMethod compMethod);

    /** [from, to] 근로일의 승인 신청 중 해당 보상 방식인 신청. */
    List<OvertimeRequest> findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
            String enterCd, long empId, LocalDate from, LocalDate to, OvertimeRequest.Status status,
            CompensationMethod compMethod);

    /** 시간이 겹치는 결재 중·승인 신청(같은 시간대 중복 신청 막기). */
    @Query("select r from OvertimeRequest r where r.enterCd = :enterCd and r.empId = :empId"
            + " and r.status in :statuses and r.startAt < :endAt and r.endAt > :startAt")
    List<OvertimeRequest> findOverlapping(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("startAt") LocalDateTime startAt, @Param("endAt") LocalDateTime endAt,
            @Param("statuses") Collection<OvertimeRequest.Status> statuses);
}
