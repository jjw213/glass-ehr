package com.glassehr.attendance;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;

/**
 * 근로시간 집계(#29)가 참조하는 승인된 연장·휴일근로 신청(#30). 구현은 com.glassehr.overtime.
 * 집계 결과에 연장·휴일근로가 있는데 그날 승인된 신청이 없으면 {@code OVERTIME_NOT_APPROVED} 확인 표시를 남긴다.
 * 간주(SCHEDULE) 실적(#285)은 승인된 신청의 시각 구간을 실근로로 더한다.
 */
public interface ApprovedOvertimeProvider {

    /** 승인된 신청 한 건의 근로일·시작·끝 시각·휴게 분. */
    record ApprovedWork(LocalDate workDate, LocalDateTime startAt, LocalDateTime endAt, int breakMinutes) {
    }

    /** 그 법인 사원의 [from, to](양 끝 포함) 중 승인된 신청이 있는 근로일(#127). */
    Set<LocalDate> approvedDates(String enterCd, long empId, LocalDate from, LocalDate to);

    /** 그 법인 사원의 [from, to](근로일 기준, 양 끝 포함) 승인된 신청(#285 간주 실적). */
    List<ApprovedWork> approvedWork(String enterCd, long empId, LocalDate from, LocalDate to);
}
