package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.attendance.AnnualLeaveAllocator.Day;
import com.glassehr.attendance.AnnualLeaveAllocator.Pool;
import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 연차 휴가일을 원장 발생분에 나눠 담기(#34). 일수는 계산 구조 확인용 시험 값(법정 정답 아님). */
class AnnualLeaveAllocatorTest {

    private static LedgerRow row(String type, String kind, LocalDate grant, LocalDate entry, long num, long den,
            LocalDate lastUsable) {
        return new LedgerRow(null, 1L, type, "HIRE_DATE", kind, grant, entry, num, den,
                "ACCRUAL".equals(type) ? grant.minusYears(1) : null, "ACCRUAL".equals(type) ? grant.minusDays(1) : null,
                lastUsable, "test", null, "test", null);
    }

    private static final LocalDate G1 = LocalDate.of(2099, 1, 1);
    private static final LocalDate G2 = LocalDate.of(2099, 2, 1);

    @Test
    void 사용과_소멸을_반영하고_마지막_사용일이_빠른_발생분부터_쓴다() {
        List<Pool> pools = AnnualLeaveAllocator.pools(List.of(
                row("ACCRUAL", "ANNUAL", G1, G1, 3, 1, LocalDate.of(2099, 12, 31)),
                row("ACCRUAL", "MONTHLY_FIRST_YEAR", G2, G2, 1, 1, LocalDate.of(2099, 6, 30)),
                row("USE", "ANNUAL", G1, LocalDate.of(2099, 1, 5), 1, 2, null),
                row("ACCRUAL", "MONTHLY_FIRST_YEAR", G1, G1, 1, 1, LocalDate.of(2099, 1, 31)),
                row("EXPIRE", "MONTHLY_FIRST_YEAR", G1, LocalDate.of(2099, 2, 1), 1, 1, LocalDate.of(2099, 1, 31))));
        assertThat(pools).hasSize(2);
        assertThat(pools.get(0).accrualKind).isEqualTo("MONTHLY_FIRST_YEAR");
        assertThat(pools.get(1).remaining).isEqualTo(new LeaveDays(5, 2));

        AnnualLeaveAllocator.Result r = AnnualLeaveAllocator.allocate(pools, List.of(
                new Day(LocalDate.of(2099, 3, 2), new LeaveDays(1, 2)),
                new Day(LocalDate.of(2099, 3, 3), LeaveDays.of(1))));
        assertThat(r.ok()).isTrue();
        // 3/2 반차는 6/30 만료분에서, 3/3 하루는 6/30 만료분 남은 1/2 + 연말 만료분 1/2.
        assertThat(r.uses()).extracting(u -> u.pool().accrualKind, u -> u.days())
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("MONTHLY_FIRST_YEAR", new LeaveDays(1, 2)),
                        org.assertj.core.groups.Tuple.tuple("MONTHLY_FIRST_YEAR", new LeaveDays(1, 2)),
                        org.assertj.core.groups.Tuple.tuple("ANNUAL", new LeaveDays(1, 2)));
        assertThat(pools.get(1).remaining).isEqualTo(LeaveDays.of(2));
    }

    @Test
    void 발생_전이나_마지막_사용일_뒤에는_쓸_수_없어_모자란_날을_알려_준다() {
        List<Pool> pools = AnnualLeaveAllocator.pools(List.of(
                row("ACCRUAL", "ANNUAL", G2, G2, 1, 1, LocalDate.of(2099, 2, 28))));
        AnnualLeaveAllocator.Result before = AnnualLeaveAllocator.allocate(pools,
                List.of(new Day(LocalDate.of(2099, 1, 31), LeaveDays.of(1))));
        assertThat(before.ok()).isFalse();
        assertThat(before.shortDate()).isEqualTo(LocalDate.of(2099, 1, 31));

        // 마지막 사용일 당일은 쓸 수 있고 다음 날은 못 쓴다.
        AnnualLeaveAllocator.Result r = AnnualLeaveAllocator.allocate(pools, List.of(
                new Day(LocalDate.of(2099, 2, 28), new LeaveDays(1, 2)),
                new Day(LocalDate.of(2099, 3, 1), new LeaveDays(1, 2))));
        assertThat(r.ok()).isFalse();
        assertThat(r.shortDate()).isEqualTo(LocalDate.of(2099, 3, 1));
        assertThat(r.shortage()).isEqualTo(new LeaveDays(1, 2));
    }

    @Test
    void 잔여보다_많이_쓰면_모자란_일수를_돌려준다() {
        List<Pool> pools = AnnualLeaveAllocator.pools(List.of(
                row("ACCRUAL", "ANNUAL", G1, G1, 1, 1, LocalDate.of(2099, 12, 31)),
                row("USE", "ANNUAL", G1, LocalDate.of(2099, 1, 2), 1, 2, null)));
        AnnualLeaveAllocator.Result r = AnnualLeaveAllocator.allocate(pools,
                List.of(new Day(LocalDate.of(2099, 1, 3), LeaveDays.of(1))));
        assertThat(r.ok()).isFalse();
        assertThat(r.shortage()).isEqualTo(new LeaveDays(1, 2));
    }
}
