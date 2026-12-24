package com.glassehr.attendance;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 월 근태 마감(#39): 마감 전 점검 목록과 확정 데이터(V083). SQL: resources/mapper/attendance/AttendanceMonthCloseMapper.xml
 * 모든 SQL 에 법인(enterCd) 조건을 건다(#126). 월(period_month)은 YYYYMM.
 */
@Mapper
public interface AttendanceMonthCloseMapper {

    /** 점검 항목 한 건. kind: CORRECTION(결재 중 근태 정정)·LEAVE(결재 중 휴가)·MISSING_OUT(퇴근 누락). */
    record CheckItem(String kind, Long refId, Long empId, String empNo, String empName, LocalDate workDate,
            boolean resolved) {
    }

    /** 마감 한 번의 머리 행. */
    record CloseHead(int closeSeq, int empCount, String closedBy, Long closedEmpId, LocalDateTime closedAt) {
    }

    /**
     * 확정된 사원 한 명의 월 합계(분·일). 일수(absentDays~partialLeaveDays, #427 V128)는 V128 전에 확정된 행이면 null.
     */
    record ClosedEmp(Long empId, String empNo, String empName, int scheduledDays, int workedDays, int leaveMinutes,
            int recognizedMinutes, int regularMinutes, int extraMinutes, int overtimeMinutes, int nightMinutes,
            int holidayMinutes, int holidayExcessMinutes, Integer absentDays, Integer halfAbsentDays, Integer lateDays,
            Integer earlyLeaveDays, Integer leaveDays, Integer partialLeaveDays) {

        /** 일수가 없는 확정본(V128 전) — 테스트 자료용. */
        public ClosedEmp(Long empId, String empNo, String empName, int scheduledDays, int workedDays,
                int leaveMinutes, int recognizedMinutes, int regularMinutes, int extraMinutes, int overtimeMinutes,
                int nightMinutes, int holidayMinutes, int holidayExcessMinutes) {
            this(empId, empNo, empName, scheduledDays, workedDays, leaveMinutes, recognizedMinutes, regularMinutes,
                    extraMinutes, overtimeMinutes, nightMinutes, holidayMinutes, holidayExcessMinutes, null, null, null,
                    null, null, null);
        }
    }

    /** 외부 사번 매핑(V113 att_import_emp_map) 한 건. */
    record ExtEmpNo(Long empId, String extEmpNo) {
    }

    /** [from, to] 근무일의 결재 중(IN_PROGRESS) 근태 정정. */
    List<CheckItem> pendingCorrections(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** [from, to]와 겹치는 결재 중(IN_PROGRESS) 휴가 신청. workDate 는 휴가 시작일. */
    List<CheckItem> pendingLeaves(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** [from, to] 근무일의 결재 중(IN_PROGRESS) 근태 예외 신청. */
    List<CheckItem> pendingExceptions(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** [from, to] 일별 집계 중 퇴근 누락(MISSING_OUT) 날. resolved = 집계 퇴근 시각이 채워졌는지(정책이 종업 시각으로 채움). */
    List<CheckItem> missingOuts(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** [from, to] 일별 집계 중 미타각 확인 필요(MISSING_PUNCH_REVIEW) 날. */
    List<CheckItem> missingPunchReviews(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** 그 법인 [from, to] 일별 집계 행 전부(사원·날짜 순). */
    List<DailyWorkSummaryRow> findMonthRows(@Param("enterCd") String enterCd, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** 그 월 마지막 마감 번호. 없으면 0. */
    int maxCloseSeq(@Param("enterCd") String enterCd, @Param("month") String month);

    int insertHead(@Param("enterCd") String enterCd, @Param("month") String month, @Param("seq") int seq,
            @Param("empCount") int empCount, @Param("closedBy") String closedBy, @Param("closedEmpId") Long closedEmpId);

    int insertEmp(@Param("enterCd") String enterCd, @Param("month") String month, @Param("seq") int seq,
            @Param("t") MonthlyAttendanceTotals t, @Param("d") MonthlyAttendanceDays d);

    /** 그 월 마감 머리 행 전부(close_seq 순) — 재마감 이력. */
    List<CloseHead> heads(@Param("enterCd") String enterCd, @Param("month") String month);

    /** 한 마감의 사원별 합계(사번 순). empId 가 있으면 그 사원만. */
    List<ClosedEmp> closedEmps(@Param("enterCd") String enterCd, @Param("month") String month, @Param("seq") int seq,
            @Param("empId") Long empId);

    /** 그 법인 외부 사번 매핑(사원마다 가장 작은 외부 사번 하나, #427 급여 연계 자료). */
    List<ExtEmpNo> extEmpNos(@Param("enterCd") String enterCd);
}
