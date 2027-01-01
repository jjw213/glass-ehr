package com.glassehr.payroll;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class DeductionCarryTest {
    private final LocalDate day = LocalDate.of(2028, 2, 29);

    private PayItemStore.Row rule(String code, int priority) {
        return new PayItemStore.Row(1, code, code, "DEDUCT", "TAXABLE", null, false, false, false,
                true, day, null, "INPUT", null, null, false, false, priority, 3);
    }

    @Test
    void priorityAndInsufficientEligibleAmount() {
        var lines = List.of(new PayCalcService.DeductView("A", "A", 50, ""),
                new PayCalcService.DeductView("B", "B", 30, ""), new PayCalcService.DeductView("C", "C", 90, ""));
        var rules = Map.of("A", rule("A", 2), "B", rule("B", 1), "C", rule("C", 0));
        assertThat(DeductionCarry.defer(60, lines, rules)).containsExactly(
                new DeductionCarry.Reduction("A", 50, 3), new DeductionCarry.Reduction("B", 10, 3));
        assertThatThrownBy(() -> DeductionCarry.defer(81, lines, rules)).hasMessageContaining("부족");
        assertThatThrownBy(() -> DeductionCarry.defer(0, lines, rules)).hasMessageContaining("없어요");
    }

    @Test
    void partialAndFinalRemainderKeepOriginalInput() {
        var current = List.of(new PayCalcStore.DeductRow(7, "A", "A", 20, "원장", List.of(8L)));
        var rules = Map.of("A", rule("A", 1));
        var moves = new ArrayList<DeductionCarry.Movement>();
        long balance = 101;
        int number = 0;
        for (long[] step : new long[][] {{-1, 0}, {50, 33}, {10, 10}, {5, 5}, {100, 53}}) {
            var debt = new DeductionCarry.Debt(7, 1, "1", day, "A", "A", balance, number, 3, 33);
            var rows = DeductionCarry.recover(step[0], current, List.of(debt), rules, moves::add);
            var m = moves.get(moves.size() - 1);
            assertThat(m.applied()).isEqualTo(step[1]);
            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).amount()).isEqualTo(20 + step[1]);
            assertThat(rows.get(0).inputIds()).containsExactly(8L);
            balance -= m.applied();
            number = m.number();
        }
        assertThat(balance).isZero();
        assertThat(number).isEqualTo(3);
    }

    @Test
    void oneTimeRecoveryRespectsPriorityAndDisabledItems() {
        var moves = new ArrayList<DeductionCarry.Movement>();
        var debts = List.of("A","B","C").stream().map(code ->
                new DeductionCarry.Debt(7, 1, code, day, code, code, 50, 0, 1, 50)).toList();
        var rows = DeductionCarry.recover(70, List.of(), debts,
                Map.of("A", rule("A", 2), "B", rule("B", 1)), moves::add);
        assertThat(rows).extracting(PayCalcStore.DeductRow::itemCode).containsExactly("B", "A");
        assertThat(rows).extracting(PayCalcStore.DeductRow::amount).containsExactly(50L, 20L);
        assertThat(moves).extracting(DeductionCarry.Movement::applied).containsExactly(0L, 50L, 20L);
    }

    @Test
    void adjustedDeductionRecoversWithinAdjustedAmount() {
        // 담당자가 최종 공제액을 12,000원으로 조정: 이월 회수 5,000원은 그 안에서 세고 더하지 않는다.
        var current = List.of(new PayCalcStore.DeductRow(7, "A", "A", 12_000, "담당자 조정", List.of()));
        var rules = Map.of("A", rule("A", 1));
        var moves = new ArrayList<DeductionCarry.Movement>();
        var debt = new DeductionCarry.Debt(7, 1, "1", day, "A", "A", 5_000, 0, 1, 5_000);
        var rows = DeductionCarry.recover(100_000, current, List.of(debt), rules, java.util.Set.of("A"), moves::add);
        assertThat(rows.get(0).amount()).isEqualTo(12_000);
        assertThat(moves.get(0).applied()).isEqualTo(5_000);

        // 조정액이 이월 잔액보다 작으면 조정액까지만 회수하고 나머지는 남긴다.
        var small = List.of(new PayCalcStore.DeductRow(7, "A", "A", 3_000, "담당자 조정", List.of()));
        rows = DeductionCarry.recover(100_000, small, List.of(debt), rules, java.util.Set.of("A"), moves::add);
        assertThat(rows.get(0).amount()).isEqualTo(3_000);
        assertThat(moves.get(1).applied()).isEqualTo(3_000);
    }
}
