package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.LeaveGrantRules.Cycle;
import com.glassehr.attendance.LeaveGrantRules.Grant;
import com.glassehr.attendance.LeaveGrantRules.Rule;
import com.glassehr.attendance.LeaveGrantRules.Step;
import com.glassehr.attendance.LeaveGrantRules.Validity;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.MonthDay;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 회사 휴가 발생 규칙 순수 계산(#160). 회사 약정 값이라 법령 fixture 가 아니다. */
class LeaveGrantRulesTest {

    private static final MonthDay JAN1 = MonthDay.of(1, 1);

    /** 근속 3년(36개월) 리프레시 5일, 발생일부터 12개월. */
    private static Rule refresh() {
        return new Rule(1, Cycle.HIRE_ANNIVERSARY, null, null, Validity.MONTHS, 12,
                List.of(new Step(36, LeaveDays.of(5))), LocalDate.of(2020, 1, 1), null);
    }

    /** 여름휴가 7/1 ~ 8/31 기간 한정 3일. */
    private static Rule summer() {
        return new Rule(2, Cycle.PERIOD, MonthDay.of(7, 1), MonthDay.of(8, 31), Validity.PERIOD_END, null,
                List.of(new Step(0, LeaveDays.of(3))), LocalDate.of(2026, 1, 1), null);
    }

    @Test
    void 근속_3년_리프레시는_입사_3주년에_5일_발생하고_12개월_유효() {
        LocalDate hire = LocalDate.of(2023, 3, 15);
        assertThat(LeaveGrantRules.due(refresh(), hire, null, JAN1, LocalDate.of(2026, 3, 14))).isEmpty();
        List<Grant> due = LeaveGrantRules.due(refresh(), hire, null, JAN1, LocalDate.of(2026, 3, 15));
        assertThat(due).containsExactly(new Grant(LocalDate.of(2026, 3, 15), 36, LeaveDays.of(5),
                LocalDate.of(2027, 3, 14), "R1-2026-03-15"));
    }

    @Test
    void 퇴직일_뒤와_규칙_종료일_뒤에는_발생하지_않는다() {
        LocalDate hire = LocalDate.of(2023, 3, 15);
        assertThat(LeaveGrantRules.due(refresh(), hire, LocalDate.of(2026, 3, 14), JAN1, LocalDate.of(2027, 1, 1)))
                .isEmpty();
        Rule ended = new Rule(1, Cycle.HIRE_ANNIVERSARY, null, null, Validity.MONTHS, 12,
                List.of(new Step(36, LeaveDays.of(5))), LocalDate.of(2020, 1, 1), LocalDate.of(2026, 3, 1));
        assertThat(LeaveGrantRules.due(ended, hire, null, JAN1, LocalDate.of(2027, 1, 1))).isEmpty();
    }

    @Test
    void 여름휴가는_기간_시작일에_3일_발생하고_기간_끝까지_유효() {
        LocalDate hire = LocalDate.of(2020, 5, 1);
        assertThat(LeaveGrantRules.due(summer(), hire, null, JAN1, LocalDate.of(2026, 6, 30))).isEmpty();
        assertThat(LeaveGrantRules.due(summer(), hire, null, JAN1, LocalDate.of(2026, 7, 1)))
                .extracting(Grant::grantDate, Grant::days, Grant::validTo)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 7, 1), LeaveDays.of(3),
                        LocalDate.of(2026, 8, 31)));
        // 규칙 시작(2026-01-01) 전 해는 생기지 않고, 다음 해는 다시 생긴다.
        assertThat(LeaveGrantRules.due(summer(), hire, null, JAN1, LocalDate.of(2027, 7, 1)))
                .extracting(Grant::grantDate).containsExactly(LocalDate.of(2026, 7, 1), LocalDate.of(2027, 7, 1));
    }

    @Test
    void 기간_시작일_뒤_입사자는_그해_여름휴가가_없다() {
        assertThat(LeaveGrantRules.due(summer(), LocalDate.of(2026, 7, 2), null, JAN1, LocalDate.of(2026, 8, 1)))
                .isEmpty();
    }

    @Test
    void 연말을_넘는_기간은_다음_해_끝날이_유효기간() {
        Rule winter = new Rule(3, Cycle.PERIOD, MonthDay.of(12, 1), MonthDay.of(2, 28), Validity.PERIOD_END, null,
                List.of(new Step(0, LeaveDays.of(2))), LocalDate.of(2026, 1, 1), null);
        assertThat(LeaveGrantRules.validTo(winter, LocalDate.of(2026, 12, 1))).isEqualTo(LocalDate.of(2027, 2, 28));
    }

    @Test
    void 윤년_2월_29일_입사자의_평년_기념일은_2월_28일() {
        List<Grant> due = LeaveGrantRules.due(new Rule(4, Cycle.HIRE_ANNIVERSARY, null, null, Validity.YEAR_END, null,
                List.of(new Step(12, LeaveDays.of(1))), LocalDate.of(2020, 1, 1), null),
                LocalDate.of(2024, 2, 29), null, JAN1, LocalDate.of(2025, 3, 1));
        assertThat(due).extracting(Grant::grantDate, Grant::validTo).containsExactly(
                org.assertj.core.groups.Tuple.tuple(LocalDate.of(2025, 2, 28), LocalDate.of(2025, 12, 31)));
    }

    @Test
    void 매월_주기는_해당일이_없는_달은_말일이고_구간이_근속월수로_바뀐다() {
        Rule monthly = new Rule(5, Cycle.MONTHLY, null, null, Validity.MONTHS, 1,
                List.of(new Step(1, new LeaveDays(1, 2)), new Step(2, LeaveDays.of(1))), LocalDate.of(2020, 1, 1),
                null);
        assertThat(LeaveGrantRules.due(monthly, LocalDate.of(2026, 1, 31), null, JAN1, LocalDate.of(2026, 3, 31)))
                .extracting(Grant::grantDate, Grant::serviceMonths, Grant::days)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 2, 28), 1, new LeaveDays(1, 2)),
                        org.assertj.core.groups.Tuple.tuple(LocalDate.of(2026, 3, 31), 2, LeaveDays.of(1)));
    }

    @Test
    void 회계연도_주기는_시작_월일에_근속월수_구간으로_발생한다() {
        Rule fy = new Rule(6, Cycle.FISCAL_YEAR, null, null, Validity.YEAR_END, null,
                List.of(new Step(0, LeaveDays.ZERO), new Step(24, LeaveDays.of(2))), LocalDate.of(2020, 1, 1), null);
        // 2024-03-01 입사: 2026-01-01 근속 22개월 → 0일(빠짐), 2027-01-01 근속 34개월 → 2일
        assertThat(LeaveGrantRules.due(fy, LocalDate.of(2024, 3, 1), null, JAN1, LocalDate.of(2027, 1, 1)))
                .extracting(Grant::grantDate, Grant::days)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(LocalDate.of(2027, 1, 1), LeaveDays.of(2)));
    }

    @Test
    void 일수는_0_5일_단위만() {
        assertThat(LeaveGrantRules.halfDays(new BigDecimal("2.5"))).isEqualTo(new LeaveDays(5, 2));
        assertThatThrownBy(() -> LeaveGrantRules.halfDays(new BigDecimal("0.3")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
