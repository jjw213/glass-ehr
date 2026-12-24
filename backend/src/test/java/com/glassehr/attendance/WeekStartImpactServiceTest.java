package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 주 시작 요일 변경 안내(#355): 바꾼 날짜 직전 주 첫날부터 오늘까지, 마감된 달은 건너뜀. 값은 가짜 예시. */
class WeekStartImpactServiceTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    private final WorkPeriodGuard periods = mock(WorkPeriodGuard.class);
    private final WeekStartImpactService service = new WeekStartImpactService(WeekStartTestSupport.mondayStart(),
            periods, Clock.fixed(TODAY.atTime(9, 0).atZone(SEOUL).toInstant(), SEOUL));

    @Test
    void 바꾼_날짜_직전_주_첫날부터_오늘까지_안내하고_마감된_달은_건너뛴다() {
        when(periods.isLocked(any(), eq(WorkPeriodKind.ATTENDANCE_MONTH), eq(YearMonth.of(2026, 11))))
                .thenReturn(true);

        // 2026-11-04(수)에 바꿈 → 직전 주(월요일 시작) 2026-11-02(월)부터 다시 계산 대상
        WeekStartImpactService.Impact i = service.impact("TMON", LocalDate.of(2026, 11, 4));

        assertThat(i.from()).isEqualTo(LocalDate.of(2026, 11, 2));
        assertThat(i.to()).isEqualTo(TODAY);
        assertThat(i.lockedMonths()).containsExactly(YearMonth.of(2026, 11));
        assertThat(i.openMonths()).containsExactly(YearMonth.of(2026, 12));
        assertThat(i.recalcNeeded()).isTrue();
        assertThat(i.message()).contains("2026-11-02 ~ 2026-12-10").contains("마감된 달(2026-11)은 건너뛰어요");
    }

    @Test
    void 적용_시작일이_앞날이면_다시_계산할_집계가_없다() {
        WeekStartImpactService.Impact i = service.impact("TMON", LocalDate.of(2027, 1, 6));

        assertThat(i.recalcNeeded()).isFalse();
        assertThat(i.openMonths()).isEqualTo(List.of());
        assertThat(i.lockedMonths()).isEqualTo(List.of());
    }
}
