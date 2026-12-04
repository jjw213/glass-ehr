package com.glassehr.auth;

import java.time.LocalDateTime;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** 추가·조회만 한다(수정·삭제 메서드를 노출하지 않음). */
public interface PrivacyAccessLogRepository extends Repository<PrivacyAccessLog, Long> {

    PrivacyAccessLog save(PrivacyAccessLog log);

    /** 지원 전환 한 번 동안의 열람 기록(시간순, #199 계정 접속 기록). enterCd = 대상 법인. */
    List<PrivacyAccessLog> findByEnterCdAndSupportIdOrderByAccessedAtAsc(String enterCd, Long supportId);

    /**
     * 대상 법인(enterCd)의 기간 [from, to) 안에서 조건(빈 값이면 조건 없음)에 맞는 로그, 최근 순.
     * 다른 법인 관리자가 이 법인 데이터를 본 기록도 대상 법인 기준이라 이 법인 조회에 나온다(tenant-design.md 4.4).
     */
    @Query("""
            select l from PrivacyAccessLog l
            where l.enterCd = :enterCd
              and l.accessedAt >= :from and l.accessedAt < :to
              and (:accessorId is null or l.accessorId = :accessorId)
              and (:targetEmpId is null or l.targetEmpId = :targetEmpId)
            order by l.accessedAt desc, l.logId desc""")
    List<PrivacyAccessLog> search(@Param("enterCd") String enterCd,
            @Param("from") LocalDateTime from, @Param("to") LocalDateTime to,
            @Param("accessorId") String accessorId, @Param("targetEmpId") Long targetEmpId, Pageable page);
}
