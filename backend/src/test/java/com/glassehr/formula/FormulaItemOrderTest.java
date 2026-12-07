package com.glassehr.formula;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.formula.FormulaException.Code;
import com.glassehr.formula.FormulaVariable.Unit;
import java.util.Map;
import org.junit.jupiter.api.Test;

class FormulaItemOrderTest {

    private static Formula f(String source) {
        return Formula.compile(source, Unit.WON);
    }

    @Test
    void 참조되는_항목을_먼저_계산한다() {
        Map<String, Formula> formulas = Map.of(
                "TOTAL", f("ITEM_BASE + ITEM_DUTY"),
                "DUTY", f("ITEM_BASE * 0"),
                "BASE", f("INPUT_BASE"),
                "MEAL", f("200000"));

        assertThat(FormulaItemOrder.order(formulas)).containsExactly("BASE", "DUTY", "MEAL", "TOTAL");
    }

    @Test
    void 순환_참조를_거부한다() {
        assertThatThrownBy(() -> FormulaItemOrder.order(Map.of(
                "A", f("ITEM_B + 1"), "B", f("ITEM_C + 1"), "C", f("ITEM_A + 1"))))
                .isInstanceOfSatisfying(FormulaException.class, e -> {
                    assertThat(e.code()).isEqualTo(Code.CYCLE);
                    assertThat(e.getMessage()).contains("A → B → C → A");
                });
        assertThatThrownBy(() -> FormulaItemOrder.order(Map.of("A", f("ITEM_A + 1"))))
                .isInstanceOfSatisfying(FormulaException.class, e -> assertThat(e.code()).isEqualTo(Code.CYCLE));
    }

    @Test
    void 없는_항목_참조를_거부한다() {
        assertThatThrownBy(() -> FormulaItemOrder.order(Map.of("A", f("ITEM_NONE + 1"))))
                .isInstanceOfSatisfying(FormulaException.class, e -> assertThat(e.code()).isEqualTo(Code.UNKNOWN_ITEM));
    }
}
