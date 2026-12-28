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

    private static PayItemStore.Row formula(String code, String name, String f) {
        return new PayItemStore.Row(2L, code, name, "DEDUCT", "TAXABLE", null, false, false, false, true, JAN, null,
                "FORMULA", f, null, false);
    }

    @Test
    void 계산식_공제는_지급_항목_금액과_원장_값을_읽고_원_단위는_식이_정한다() {
        var items = List.of(formula("UNION_PCT", "노조회비(기본급 1%)", "floor(ITEM_BASE_PAY * 0.01, -1)"),
                formula("SAVING", "적립금", "INPUT_SAVING_CNT * 10000 + ITEM_NOT_PAID"));
        var warnings = new java.util.ArrayList<PayCalcEngine.Warning>();
        var rows = PayCalcService.deductions(1L, items, Map.of("SAVING_CNT", List.of(new Ledger(3L, null, 2L))), Map.of(),
                Map.of("BASE_PAY", 2_345_678L), warnings);
        assertThat(warnings).isEmpty();
        assertThat(rows).extracting(PayCalcStore.DeductRow::amount).containsExactly(23_450L, 20_000L);
        assertThat(rows.get(0).basisText()).contains("floor(ITEM_BASE_PAY * 0.01, -1)", "ITEM_BASE_PAY=2345678");
    }

    @Test
    void 공제_원장_입력이_누락되면_경고하고_입력된_0은_계산에_쓴다() {
        var items = List.of(formula("A", "누락", "INPUT_MISSING * 10000"),
                formula("B", "빈 목록", "INPUT_EMPTY * 10000"), formula("C", "영 입력", "INPUT_ZERO + 100"));
        var warnings = new java.util.ArrayList<PayCalcEngine.Warning>();
        var rows = PayCalcService.deductions(1L, items,
                Map.of("EMPTY", List.of(), "ZERO", List.of(new Ledger(3L, null, 0L))), Map.of(), Map.of(), warnings);
        assertThat(rows).extracting(PayCalcStore.DeductRow::amount).containsExactly(100L);
        assertThat(warnings).extracting(PayCalcEngine.Warning::itemCode).containsExactly("A", "B");
        assertThat(warnings).allSatisfy(w -> assertThat(w.code()).isEqualTo("DEDUCT_FORMULA_FAILED"));
    }

    @Test
    void 계산식이_원_단위가_아니거나_음수거나_계산할_수_없으면_그_항목만_빼고_경고() {
        var items = List.of(formula("A", "원 단위 아님", "ITEM_BASE_PAY * 0.015"), formula("B", "음수", "0 - ITEM_BASE_PAY"),
                formula("C", "없는 변수", "ORDINARY_HOURLY_WAGE * 2"), formula("D", "정상", "1000"));
        var warnings = new java.util.ArrayList<PayCalcEngine.Warning>();
        var rows = PayCalcService.deductions(1L, items, Map.of(), Map.of(), Map.of("BASE_PAY", 1_001L), warnings);
        assertThat(rows).extracting(PayCalcStore.DeductRow::itemCode).containsExactly("D");
        assertThat(warnings).extracting(PayCalcEngine.Warning::itemCode).containsExactly("A", "B", "C");
        assertThat(warnings).allSatisfy(w -> assertThat(w.code()).isEqualTo("DEDUCT_FORMULA_FAILED"));
        assertThat(warnings.get(0).message()).contains("원 단위");
    }
}
