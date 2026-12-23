package com.glassehr.attendance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 휴가 발생 규칙·회사 휴가 원장(V084, #160). SQL: resources/mapper/attendance/LeaveGrantMapper.xml
 * 모든 SQL 에 법인(enterCd) 조건을 건다(#126). 원장은 추가만 한다.
 */
@Mapper
public interface LeaveGrantMapper {

    /** 법인의 규칙 전체(근태코드·ID 순). 구간표는 {@link #findSteps}. */
    List<RuleRow> findRules(@Param("enterCd") String enterCd);

    RuleRow findRule(@Param("enterCd") String enterCd, @Param("ruleId") long ruleId);

    /** 삭제와 원장 발생을 직렬화하기 위한 규칙 행 잠금. */
    RuleRow findRuleForUpdate(@Param("enterCd") String enterCd, @Param("ruleId") long ruleId);

    /** 배치가 참조할 법인의 규칙을 잠근다. */
    List<RuleRow> findRulesForUpdate(@Param("enterCd") String enterCd);

    List<StepRow> findSteps(@Param("enterCd") String enterCd);

    /** 넣은 뒤 row.ruleId 가 채워진다(XML useGeneratedKeys). */
    int insertRule(@Param("enterCd") String enterCd, @Param("row") RuleRow row);

    int updateRule(@Param("enterCd") String enterCd, @Param("row") RuleRow row);

    int deleteRule(@Param("enterCd") String enterCd, @Param("ruleId") long ruleId);

    int deleteSteps(@Param("enterCd") String enterCd, @Param("ruleId") long ruleId);

    int insertStep(@Param("enterCd") String enterCd, @Param("ruleId") long ruleId, @Param("step") StepRow step);

    /** 원장으로 관리하는 휴가 종류인가: 규칙이 있거나 원장 행이 있다. */
    boolean isManaged(@Param("enterCd") String enterCd, @Param("leaveTypeCode") String leaveTypeCode);

    /** 한 사원의 원장(종류 지정 시 그 종류만), 날짜·ID 순. */
    List<EntryRow> findEntries(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("leaveTypeCode") String leaveTypeCode);

    /** 법인 내 지정 사원들의 원장(종류 지정 시 그 종류만), 사원·날짜·ID 순. 직원별 요약 목록(#344)용. */
    List<EntryRow> findEntriesByEmpIds(@Param("enterCd") String enterCd, @Param("empIds") Set<Long> empIds,
            @Param("leaveTypeCode") String leaveTypeCode);

    /** 발생 행 하나(법인 조건). */
    EntryRow findEntry(@Param("enterCd") String enterCd, @Param("entryId") long entryId);

    /** 넣은 뒤 row.entryId 가 채워진다(XML useGeneratedKeys). */
    int insertEntry(@Param("enterCd") String enterCd, @Param("row") EntryRow row);

    /** 규칙 한 행. 쓰기용으로 ruleId 를 채우려고 가변 클래스다(MyBatis useGeneratedKeys). */
    final class RuleRow {
        public Long ruleId;
        public String leaveTypeCode;
        public String ruleName;
        public String grantCycle;
        public String periodStartMmdd;
        public String periodEndMmdd;
        public String validityType;
        public Integer validityMonths;
        public String targetRule;
        public String carryOverYn;
        public BigDecimal carryOverLimitDays;
        public LocalDate validFrom;
        public LocalDate validTo;
        public String useYn;
        public String actor;
        public LocalDateTime at;
    }

    /** 구간 한 행. */
    final class StepRow {
        public Long ruleId;
        public int minServiceMonths;
        public BigDecimal days;

        public StepRow() {
        }

        public StepRow(Long ruleId, int minServiceMonths, BigDecimal days) {
            this.ruleId = ruleId;
            this.minServiceMonths = minServiceMonths;
            this.days = days;
        }
    }

    /**
     * 원장 한 행. 일수 = daysNum / daysDen.
     * entryType GRANT·USE·EXPIRE·ADJUST, source RULE·MANUAL·IMPORT·CARRY·LEAVE·BATCH.
     */
    final class EntryRow {
        public Long entryId;
        public long empId;
        public String leaveTypeCode;
        public String entryType;
        public String source;
        public String grantKey;
        public Long grantId;
        public Long ruleId;
        public Long requestId;
        public LocalDate entryDate;
        public long daysNum;
        public long daysDen;
        public LocalDate validFrom;
        public LocalDate validTo;
        public String memo;
        public String createdBy;
        public LocalDateTime createdAt;
    }
}
