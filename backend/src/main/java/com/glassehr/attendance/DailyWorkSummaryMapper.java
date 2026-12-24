package com.glassehr.attendance;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 일별 근로시간 집계(V023, 법인 키 V043). SQL: resources/mapper/attendance/DailyWorkSummaryMapper.xml
 * 모든 SQL 에 법인(enterCd) 조건을 건다(#126).
 */
@Mapper
public interface DailyWorkSummaryMapper {

    /** [from, to] 기간(양 끝 포함)의 한 사원 집계 행을 지운다. 재계산 전에 쓴다. */
    int deleteRange(@Param("enterCd") String enterCd, @Param("empId") long empId, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    int insert(@Param("enterCd") String enterCd, @Param("row") DailyWorkSummaryRow row);

    /** [from, to] 기간(양 끝 포함)의 한 사원 집계 행, 날짜 순. */
    List<DailyWorkSummaryRow> findRange(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 집계 원자료: [from, to] 근무일(양 끝 포함)의 출퇴근 기록(attendance_punch, 읽기만), 시각·ID 순. */
    List<PunchRecord> findPunches(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * 집계 원자료(#32): [from, to] 근무일마다 가장 나중에 확정된 승인 정정(attendance_correction, 읽기만)의 출근·퇴근.
     * 정정이 있는 근무일은 원시 기록 대신 이 값을 그날 근무로 쓴다.
     */
    List<CorrectedShift> findCorrectedShifts(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 여러 사원(1000명 이하)의 [from, to] 집계 행, 사원·날짜 순(#40 팀 근태 현황). */
    List<DailyWorkSummaryRow> findRangeForEmps(@Param("enterCd") String enterCd,
            @Param("empIds") java.util.Collection<Long> empIds, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** 여러 사원(1000명 이하)의 [from, to] 근무일 출퇴근 기록, 사원·시각 순(#40 팀 근태 현황). */
    List<EmpPunch> findPunchesForEmps(@Param("enterCd") String enterCd,
            @Param("empIds") java.util.Collection<Long> empIds, @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    /** 사원 ID 가 붙은 출퇴근 기록. type 은 IN/OUT. */
    record EmpPunch(Long empId, String type, java.time.LocalDateTime punchedAt, LocalDate workDate) {
    }

    /** 승인 정정으로 확정된 한 근무일의 출근·퇴근. */
    record CorrectedShift(LocalDate workDate, java.time.LocalDateTime inAt, java.time.LocalDateTime outAt) {
    }

    /** 외부 근태 가져오기(#357, V119 att_import_day)의 가져온 날 속성. */
    List<ImportDay> findImportDays(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 근태 구분 사용 기록(#357, V119 attendance_type_use)과 그 코드의 근무 인정 방식(V116 work_recognition). */
    List<TypeUse> findTypeUses(@Param("enterCd") String enterCd, @Param("empId") long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    record ImportDay(LocalDate workDate, String deemedYn, java.time.LocalDateTime breakStartAt,
            java.time.LocalDateTime breakEndAt, String overtimeApprovedYn) {
    }

    /** useUnit DAY·HALF_AM·HALF_PM·HOUR, workRecognition SCHEDULE·RECORD·NONE, recordExemptYn 출퇴근 기록 면제(Y/N). */
    record TypeUse(LocalDate workDate, String useUnit, Integer useMinutes, String workRecognition,
            String recordExemptYn) {
    }

    /** 출퇴근 기록 중 집계에 쓰는 값. type 은 {@link AttendancePunch.Type} 이름(IN/OUT). */
    record PunchRecord(String type, java.time.LocalDateTime punchedAt, LocalDate workDate) {
        boolean isIn() {
            return AttendancePunch.Type.IN.name().equals(type);
        }

        boolean isOut() {
            return AttendancePunch.Type.OUT.name().equals(type);
        }
    }
}
