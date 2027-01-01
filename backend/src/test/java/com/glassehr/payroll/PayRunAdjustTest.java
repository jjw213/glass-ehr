package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 차수 금액 조정(V169, 2026-12-30): 조정이 조건·사원 예외보다 먼저, 소득세 조정, 반영·미반영 안내. 금액은 가짜 값. */
class PayRunAdjustTest {

    private static PayRunAdjustStore.Row adj(String code, long amount) {
        return new PayRunAdjustStore.Row(1L, code, amount, "사유", "pay1", LocalDateTime.of(2099, 1, 1, 9, 0));
    }

    @Test
    void 조정은_사원_예외보다_먼저고_0원도_금액으로_본다() {
        var decisions = Map.of("BASE", new PayItemRules.Decision(1000L, "사원 예외"),
                "MEAL", new PayItemRules.Decision(null, "제외"));
        var out = PayCalcService.withAdjustments(decisions,
                Map.of("BASE", adj("BASE", 5000), "BONUS", adj("BONUS", 0), PayCalcService.INCOME_TAX, adj("INCOME_TAX", 7)));
        assertThat(out.get("BASE").amount()).isEqualTo(5000L);
        assertThat(out.get("BASE").basis()).contains("담당자 조정");
        assertThat(out.get("BONUS").amount()).isZero();
        assertThat(out.get("BONUS").excluded()).isFalse();
        assertThat(out.get("MEAL").excluded()).isTrue();
        assertThat(out).doesNotContainKey(PayCalcService.INCOME_TAX);   // 세금은 결정이 아니라 세액에서
        assertThat(PayCalcService.withAdjustments(decisions, Map.of())).isSameAs(decisions);
    }

    @Test
    void 소득세_지방소득세_조정() {
        var calc = new IncomeTaxCalculator.Tax(100, 10, "간이세액표");
        List<PayCalcEngine.Warning> w = new ArrayList<>();
        var both = PayCalcService.adjustTax(calc, Map.of("INCOME_TAX", adj("INCOME_TAX", 50), "LOCAL_TAX", adj("LOCAL_TAX", 5)), w);
        assertThat(both.incomeTax()).isEqualTo(50);
        assertThat(both.localTax()).isEqualTo(5);
        assertThat(both.basis()).contains("담당자 조정").contains("계산값 소득세 100원");
        assertThat(w).isEmpty();

        var onlyIncome = PayCalcService.adjustTax(calc, Map.of("INCOME_TAX", adj("INCOME_TAX", 50)), w);
        assertThat(onlyIncome.localTax()).isEqualTo(10);
        assertThat(w).extracting(PayCalcEngine.Warning::code).containsExactly("ADJUST_PARTIAL");

        var noCalc = PayCalcService.adjustTax(null, Map.of("LOCAL_TAX", adj("LOCAL_TAX", 3)), new ArrayList<>());
        assertThat(noCalc.incomeTax()).isZero();
        assertThat(noCalc.localTax()).isEqualTo(3);
        assertThat(PayCalcService.adjustTax(calc, Map.of("BASE", adj("BASE", 1)), w)).isSameAs(calc);
    }

    @Test
    void 반영된_조정은_확인사항_없는_항목은_경고() {
        List<PayCalcEngine.Warning> w = new ArrayList<>();
        PayCalcService.adjustNotes(Map.of("BASE", adj("BASE", 5000), "GONE", adj("GONE", 1)), Set.of("BASE"),
                Map.of("BASE", "기본급"), w);
        assertThat(w).anySatisfy(x -> {
            assertThat(x.code()).isEqualTo("ITEM_ADJUSTED");
            assertThat(x.note()).isTrue();
            assertThat(x.message()).contains("기본급").contains("5000원");
        });
        assertThat(w).anySatisfy(x -> {
            assertThat(x.code()).isEqualTo("ADJUST_UNUSED");
            assertThat(x.note()).isFalse();
        });
    }
}
