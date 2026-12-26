package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveRules.Attendance;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

/**
 * 연차 자동 계산 시작일(도입일). Glass HR 을 쓰기 전 기간은 일별 근태 집계가 없어서 입사일부터 출근율을 판단할 수 없다.
 * <ul>
 *   <li>시작일 전에 발생하는 연차는 자동으로 만들지 않는다. 그 몫은 담당자가 '도입 시점 잔여 연차'(원장 발생 종류
 *       OPENING)로 넣는다.</li>
 *   <li>시작일을 걸친 출근율 판단 기간은 시작일 전 평일을 모두 출근한 소정근로일로 본다(도입 전 결근 기록이 없음).
 *       공휴일을 따로 빼지 않는 단순화이며, 시작일 이후는 실제 일별 판정을 쓴다.</li>
 * </ul>
 * 시작일 = 법인 설정(annual_leave_cutover)이 있으면 그 날, 없으면 고객사 근태 모듈 사용 시작일, 둘 다 없으면 없음(입사일부터 계산).
 */
public interface AnnualLeaveCutover {

    /** 시작일이 없는 구현(시험·근태 모듈 없음). */
    AnnualLeaveCutover NONE = enterCd -> null;

    /** 법인의 연차 자동 계산 시작일. 없으면 null. */
    LocalDate resolve(String enterCd);

    /**
     * 시작일 전 [from, beforeEnd] 의 평일을 출근한 소정근로일로 더한다(결근 아님). beforeEnd 가 from 보다 앞이면 그대로.
     * 그 기간에 실제 판정이 있으면(시작일을 늦게 바꾼 경우 등) 실제 판정을 남긴다.
     */
    static Attendance assumePresentBefore(Attendance a, LocalDate from, LocalDate beforeEnd) {
        if (beforeEnd.isBefore(from)) {
            return a;
        }
        Set<LocalDate> scheduled = new HashSet<>(a.scheduledWorkDays());
        for (LocalDate d = from; !d.isAfter(beforeEnd); d = d.plusDays(1)) {
            DayOfWeek w = d.getDayOfWeek();
            if (w != DayOfWeek.SATURDAY && w != DayOfWeek.SUNDAY) {
                scheduled.add(d);
            }
        }
        return new Attendance(scheduled, a.absentDays(), a.deemedAttendance());
    }
}
