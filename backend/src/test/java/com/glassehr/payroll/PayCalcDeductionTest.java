package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.PayCalcEngine.Ledger;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 공제 항목 결과(V151, 2026-12-28): 원장 금액 합 + 사원 고정 공제, 0원은 줄 없음. 금액은 가짜 값. */
class PayCalcDeductionTest {

    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);

    private static PayItemStore.Row deduct(String code, String name) {
        return new PayItemStore.Row(1L, code, name, "DEDUCT", "TAXABLE", null, false, false, false, true, JAN, null,
                "INPUT", null, null, false);
    }

    @Test
    void 원장_금액과_고정_공제를_더하고_근거와_원장_번호를_남긴다() {
        var items = List.of(deduct("UNION", "노조회비"), deduct("LOAN", "사내대출 상환"), deduct("CLUB", "동호회비"));
        var ledger = Map.of("LOAN", List.of(new Ledger(7L, 100_000L, null), new Ledger(8L, -20_000L, null)),
                "UNION", List.of(new Ledger(9L, 5_000L, null)));
        var rows = PayCalcService.deductions(1L, items, ledger, Map.of("UNION", 10_000L, "BASE_PAY", 3_000_000L));
        assertThat(rows).extracting(PayCalcStore.DeductRow::itemCode).containsExactly("UNION", "LOAN");
        assertThat(rows.get(0)).satisfies(r -> {
            assertThat(r.amount()).isEqualTo(15_000L);
            assertThat(r.basisText()).isEqualTo("원장 1건 합계 5000원 + 사원 고정 공제 10000원");
            assertThat(r.inputIds()).containsExactly(9L);
        });
        assertThat(rows.get(1)).satisfies(r -> {
            assertThat(r.amount()).isEqualTo(80_000L);
            assertThat(r.inputIds()).containsExactly(7L, 8L);
        });
    }

    @Test
    void 고정_공제만_있으면_원장_번호_없이_0원이면_줄이_없다() {
        var items = List.of(deduct("UNION", "노조회비"), deduct("UNION", "노조회비(옛 버전)"));
        assertThat(PayCalcService.deductions(1L, items, Map.of(), Map.of("UNION", 10_000L)))
                .singleElement().satisfies(r -> {
                    assertThat(r.inputIds()).isEmpty();
                    assertThat(r.basisText()).isEqualTo("사원 고정 공제 10000원");
                });
        assertThat(PayCalcService.deductions(1L, items, Map.of("UNION", List.of(new Ledger(1L, 0L, null))), Map.of()))
                .isEmpty();
    }
}
