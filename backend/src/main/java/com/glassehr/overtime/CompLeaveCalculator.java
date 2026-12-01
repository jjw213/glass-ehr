package com.glassehr.overtime;

import com.glassehr.attendance.WorkHoursLegalRules;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 보상휴가 시간 계산(#161). 근로기준법 제57조: 사용자는 근로자대표와의 서면합의에 따라 제56조에 따른 연장·야간·휴일근로
 * 임금을 지급하는 것을 갈음하여 휴가를 줄 수 있다. 그래서 보상휴가 시간 = 근로시간 × (1 + 제56조 가산율)이다.
 * <ul>
 *   <li>연장근로: 근로기준법 제56조 제1항 가산율(legal_rate OVERTIME_PREMIUM_RATE).</li>
 *   <li>휴일근로: 제56조 제2항 — 기준시간(HOLIDAY_PREMIUM_THRESHOLD_HOURS) 이내 HOLIDAY_PREMIUM_RATE,
 *       초과분 HOLIDAY_EXCESS_PREMIUM_RATE.</li>
 *   <li>야간근로: 제56조 제3항 — 야간 시각(NIGHT_WORK_START_HOUR~NIGHT_WORK_END_HOUR)에 든 시간에 NIGHT_PREMIUM_RATE 를 더한다.</li>
 * </ul>
 * 가산율·기준시간·야간 시각은 모두 호출하는 쪽이 넘긴 legal_rate 적용값({@link WorkHoursLegalRules.Applied})이다.
 * 끝수: 법령에 휴가 시간 끝수 규정이 없어 근로자에게 불리하지 않게 1분 미만은 올린다(분 단위 정수).
 * 야간 시간: 신청에는 휴게 위치가 없으므로 시작~종료가 야간 시각과 겹친 분을 예정 근로시간까지만 인정한다.
 */
final class CompLeaveCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private CompLeaveCalculator() {
    }

    static int minutes(OvertimeRequest.Kind kind, LocalDateTime start, LocalDateTime end, int workMinutes,
            WorkHoursLegalRules.Applied applied) {
        return minutes(kind, start, end, workMinutes, 0, applied);
    }

    /** 같은 근로일에 먼저 승인된 휴일근로분을 반영하여 현재 신청분에 적용할 구간을 정한다. */
    static int minutes(OvertimeRequest.Kind kind, LocalDateTime start, LocalDateTime end, int workMinutes,
            int priorHolidayMinutes, WorkHoursLegalRules.Applied applied) {
        if (workMinutes <= 0) {
            throw new IllegalArgumentException("근로시간은 0보다 커야 해요");
        }
        WorkHoursLegalRules.Rates r = applied.rates();
        BigDecimal percentMinutes;
        if (kind == OvertimeRequest.Kind.OVERTIME) {
            // 근로기준법 제56조 제1항: 연장근로 가산
            percentMinutes = BigDecimal.valueOf(workMinutes).multiply(HUNDRED.add(r.overtime()));
        } else {
            // 근로기준법 제56조 제2항 제1호·제2호: 휴일근로 기준시간 이내·초과 가산
            int threshold = applied.rules().holidayThresholdMinutes();
            int remainingWithin = Math.max(0, threshold - priorHolidayMinutes);
            int within = Math.min(workMinutes, remainingWithin);
            int excess = workMinutes - within;
            percentMinutes = BigDecimal.valueOf(within).multiply(HUNDRED.add(r.holiday()))
                    .add(BigDecimal.valueOf(excess).multiply(HUNDRED.add(r.holidayExcess())));
        }
        // 근로기준법 제56조 제3항: 야간근로 가산(연장·휴일 가산과 별도로 더한다)
        int night = Math.min(workMinutes, nightMinutes(start, end, applied.rules().nightStartMinute(),
                applied.rules().nightEndMinute()));
        percentMinutes = percentMinutes.add(BigDecimal.valueOf(night).multiply(r.night()));
        return percentMinutes.divide(HUNDRED, 0, RoundingMode.CEILING).intValueExact();
    }

    /** [start, end) 가 야간 시각과 겹친 분. nightStart > nightEnd 이면 자정을 넘는 구간(예: 22시~다음 날 6시). */
    static int nightMinutes(LocalDateTime start, LocalDateTime end, int nightStartMinute, int nightEndMinute) {
        long total = 0;
        for (LocalDate d = start.toLocalDate().minusDays(1); !d.isAfter(end.toLocalDate()); d = d.plusDays(1)) {
            LocalDateTime ws = d.atStartOfDay().plusMinutes(nightStartMinute);
            LocalDateTime we = nightStartMinute > nightEndMinute
                    ? d.plusDays(1).atStartOfDay().plusMinutes(nightEndMinute)
                    : d.atStartOfDay().plusMinutes(nightEndMinute);
            LocalDateTime s = start.isAfter(ws) ? start : ws;
            LocalDateTime e = end.isBefore(we) ? end : we;
            if (e.isAfter(s)) {
                total += Duration.between(s, e).toMinutes();
            }
        }
        return Math.toIntExact(total);
    }
}
