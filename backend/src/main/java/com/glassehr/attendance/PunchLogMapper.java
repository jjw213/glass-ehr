package com.glassehr.attendance;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 타각 기록 조회(#394). 출퇴근 원시 기록(attendance_punch) 한 건이 한 행이다. 읽기만 한다.
 * 좌표 원문(attendance_punch_location)은 읽지 않는다 — 판정·거리·정확도만.
 *
 * <p>범위: {@code deptIds}가 있으면 현재 소속이 그 부서인 사원(+ {@code orEmpId} 본인), 없고 {@code onlyEmpId}가 있으면 그
 * 사원만, 둘 다 없으면 법인 전체. 법인은 항상 {@code enterCd}로 거른다.
 */
@Mapper
public interface PunchLogMapper {

    List<PunchLogRow> search(@Param("enterCd") String enterCd, @Param("deptIds") Collection<Long> deptIds,
            @Param("orEmpId") Long orEmpId, @Param("onlyEmpId") Long onlyEmpId, @Param("empId") Long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to, @Param("sources") Collection<String> sources,
            @Param("geos") Collection<String> geos, @Param("check") String check, @Param("offset") Integer offset,
            @Param("limit") Integer limit);

    int count(@Param("enterCd") String enterCd, @Param("deptIds") Collection<Long> deptIds,
            @Param("orEmpId") Long orEmpId, @Param("onlyEmpId") Long onlyEmpId, @Param("empId") Long empId,
            @Param("from") LocalDate from, @Param("to") LocalDate to, @Param("sources") Collection<String> sources,
            @Param("geos") Collection<String> geos, @Param("check") String check);

    /**
     * 타각 한 건. {@code corrected}: 그 사원·근무일에 승인된 근태 정정(attendance_correction)이 있어 집계가 이 원시 기록 대신
     * 정정 시각을 쓴다(원시 기록 자체는 바뀌지 않는다, V076). 근무일은 집계와 같이 귀속 근무일이다 — 자정을 넘긴 퇴근은 출근한
     * 근무일의 정정으로 판정한다.
     */
    /**
     * 좌표 열람용 타각 한 건(#395). 좌표 원문(attendance_punch_location)이 보관 기간이 지나 지워졌으면 latitude·longitude 가
     * null 이다. 법인은 {@code enterCd}로 거른다(다른 법인 타각은 null).
     */
    PunchLocationRow findLocation(@Param("enterCd") String enterCd, @Param("punchId") long punchId);

    record PunchLocationRow(Long punchId, Long empId, Long deptId, String source, Integer distanceM,
            Integer accuracyM, LocalDateTime measuredAt, java.math.BigDecimal latitude,
            java.math.BigDecimal longitude, String siteCode, LocalDate workDate) {
    }

    record PunchLogRow(Long punchId, Long empId, String empNo, String empName, Long deptId, LocalDate workDate,
            LocalDateTime punchedAt, String type, String source, String geoStatus, Integer distanceM,
            Integer accuracyM, String mockedYn, String check, String correctedYn) {
    }
}
