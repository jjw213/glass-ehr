package com.glassehr.attendance;

import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 근태 정정(#32). 법인 안에서만 찾는다. 삭제 메서드를 쓰지 않는다(이력). */
public interface AttendanceCorrectionRepository extends JpaRepository<AttendanceCorrection, Long> {

    Optional<AttendanceCorrection> findByEnterCdAndCorrectionId(String enterCd, long correctionId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from AttendanceCorrection c where c.enterCd = :enterCd and c.correctionId = :id")
    Optional<AttendanceCorrection> findForUpdate(@Param("enterCd") String enterCd, @Param("id") long id);

    boolean existsByEnterCdAndEmpIdAndWorkDateAndStatus(String enterCd, long empId, LocalDate workDate,
            AttendanceCorrection.Status status);

    /** [from, to] 근무일의 정정 이력, 근무일·요청 순(최근 먼저). */
    List<AttendanceCorrection> findByEnterCdAndEmpIdAndWorkDateBetweenOrderByWorkDateDescRequestedAtDescCorrectionIdDesc(
            String enterCd, long empId, LocalDate from, LocalDate to);
}
