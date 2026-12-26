package com.glassehr.attendance;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 연차 원장·산정 방식 설정(V079). SQL: resources/mapper/attendance/AnnualLeaveLedgerMapper.xml
 * 모든 SQL 에 법인(enterCd) 조건을 건다(#126). 원장은 추가만 한다.
 */
@Mapper
public interface AnnualLeaveLedgerMapper {

    /** 한 사원의 원장 행 전체, 발생일·ID 순. */
    List<LedgerRow> findEntries(@Param("enterCd") String enterCd, @Param("empId") long empId);

    int insert(@Param("enterCd") String enterCd, @Param("row") LedgerRow row);

    /** 소멸(EXPIRE) 행의 날짜나 근로자 명부 퇴직일이 from~to(양끝 포함)인 사원(#426 연차 미사용 수당 대상). */
    List<Long> findUnpaidCandidates(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** 기준일에 유효한 법인 산정 방식 설정(없으면 null = 입사일 기준). */
    BasisSetting findSetting(@Param("enterCd") String enterCd, @Param("date") LocalDate date);

    /** 기간 중 처음 유효해지는 산정 방식 설정. 기간 시작일에 설정이 없을 때만 사용한다. */
    EffectiveBasisSetting findFirstSetting(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** 사원별 마지막 반영 결과를 넣거나 덮어쓴다(V112, #346). */
    int upsertSyncResult(@Param("enterCd") String enterCd, @Param("row") SyncResultRow row);

    SyncResultRow findSyncResult(@Param("enterCd") String enterCd, @Param("empId") long empId);

    /**
     * 반영 결과 목록, 사번 순. filter: ISSUES(보류·실패·불일치) / CONFLICT / DONE / UNRESOLVED / FAILED / SKIPPED / ALL.
     */
    List<SyncResultRow> findSyncResults(@Param("enterCd") String enterCd, @Param("filter") String filter,
            @Param("offset") int offset, @Param("limit") int limit);

    int countSyncResults(@Param("enterCd") String enterCd, @Param("filter") String filter);

    /**
     * 반영 결과 한 행(V112). 보류 사유·불일치 내용은 줄바꿈으로 이어 저장한다. empNo·empName 은 조회 때만 채운다.
     */
    record SyncResultRow(long empId, String empNo, String empName, LocalDate runDate, String status,
            String unresolvedReason, int conflictCount, String conflicts, String failureReason, String updatedBy,
            LocalDateTime updatedAt) {
    }

    /**
     * 원장 한 행. 일수 = daysNum / daysDen.
     *
     * @param entryType   ACCRUAL / USE / EXPIRE / SETTLEMENT
     * @param leaveBasis  HIRE_DATE / FISCAL_YEAR
     * @param accrualKind 발생 종류(SETTLEMENT 는 null)
     */
    record LedgerRow(Long entryId, long empId, String entryType, String leaveBasis, String accrualKind,
            LocalDate grantDate, LocalDate entryDate, long daysNum, long daysDen, LocalDate periodFrom,
            LocalDate periodTo, LocalDate lastUsableDate, String legalBasis, String inputNote, String createdBy,
            LocalDateTime createdAt) {
    }

    /** 산정 방식 설정. fiscalYearStartMmdd 는 FISCAL_YEAR 일 때만(MMDD). */
    record BasisSetting(String leaveBasis, String fiscalYearStartMmdd) {
    }

    record EffectiveBasisSetting(LocalDate validFrom, String leaveBasis, String fiscalYearStartMmdd) {
    }
}
