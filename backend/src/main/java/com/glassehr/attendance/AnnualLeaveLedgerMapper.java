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

    /** 기준일에 유효한 법인 산정 방식 설정(없으면 null = 입사일 기준). */
    BasisSetting findSetting(@Param("enterCd") String enterCd, @Param("date") LocalDate date);

    /** 기간 중 처음 유효해지는 산정 방식 설정. 기간 시작일에 설정이 없을 때만 사용한다. */
    EffectiveBasisSetting findFirstSetting(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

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
