package com.glassehr.attendance;

import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 1주 시작 요일 설정(WEEK_START_DAY·WEEK_START_TRANSITION)을 바꾼 뒤 다시 계산해야 하는 기간 안내(#355).
 *
 * <p>1주 연장(근로기준법 제50조 제1항·제56조 제1항)은 주 단위로 쌓이므로, 바뀐 적용시작일이 든 주의 첫날부터 오늘까지
 * 저장된 일별 집계가 옛 경계로 계산돼 있다. 바꾼 날짜 직전 주(짧은 주)도 영향을 받으므로 적용시작일 전날이 속한 주의
 * 첫날부터 안내한다. 근태 마감된 달은 다시 계산하지 않으므로(WorkPeriodGuard) 건너뛰는 달로 따로 알린다.
 * 실제 재계산은 근무 집계 화면의 일괄 다시 계산(마감 월 건너뜀)으로 한다 — 저장만으로 집계를 고치지 않는다.
 */
@Service
public class WeekStartImpactService {

    /**
     * @param from 다시 계산할 첫날(그 날짜 전날이 속한 주의 첫날)
     * @param to 다시 계산할 끝날(오늘). from 이 오늘보다 뒤면 저장된 집계가 없어 recalcNeeded=false
     * @param openMonths 다시 계산할 달
     * @param lockedMonths 마감돼 건너뛰는 달
     */
    public record Impact(LocalDate effectiveFrom, LocalDate from, LocalDate to, boolean recalcNeeded,
            List<YearMonth> openMonths, List<YearMonth> lockedMonths, String message) {
    }

    private final WeekStartService weekStarts;
    private final WorkPeriodGuard periods;
    private final Clock clock;

    @Autowired
    public WeekStartImpactService(WeekStartService weekStarts, WorkPeriodGuard periods) {
        this(weekStarts, periods, Clock.system(java.time.ZoneId.of("Asia/Seoul")));
    }

    WeekStartImpactService(WeekStartService weekStarts, WorkPeriodGuard periods, Clock clock) {
        this.weekStarts = weekStarts;
        this.periods = periods;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public Impact impact(String enterCd, LocalDate effectiveFrom) {
        Objects.requireNonNull(enterCd, "enterCd");
        Objects.requireNonNull(effectiveFrom, "effectiveFrom");
        LocalDate today = LocalDate.now(clock.withZone(java.time.ZoneId.of("Asia/Seoul")));
        LocalDate from = weekStarts.weekOf(enterCd, effectiveFrom.minusDays(1)).start();
        if (from.isAfter(today)) {
            return new Impact(effectiveFrom, from, today, false, List.of(), List.of(),
                    "적용 시작일이 아직 오지 않아 다시 계산할 집계가 없어요. " + effectiveFrom + "부터 새 주 경계로 계산해요.");
        }
        List<YearMonth> open = new ArrayList<>();
        List<YearMonth> locked = new ArrayList<>();
        for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(today)); m = m.plusMonths(1)) {
            (periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m) ? locked : open).add(m);
        }
        StringBuilder msg = new StringBuilder();
        msg.append(from).append(" ~ ").append(today).append(" 의 저장된 근무 집계를 다시 계산해야 해요. ")
                .append("근태 마감 > 근무 집계에서 일괄 다시 계산을 해 주세요.")
                .append(" 전환으로 생긴 7일 미만 주는 기준이 확인될 때까지 계산·연장 승인이 막혀요.");
        if (!locked.isEmpty()) {
            msg.append(" 마감된 달(").append(String.join(", ", locked.stream().map(YearMonth::toString).toList()))
                    .append(")은 건너뛰어요.");
        }
        return new Impact(effectiveFrom, from, today, !open.isEmpty(), List.copyOf(open), List.copyOf(locked),
                msg.toString());
    }
}
