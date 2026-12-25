package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.payroll.PayYearTotalService.Source;
import com.glassehr.payroll.PayYearTotalService.YearTotals;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 연간 누계(#419): 차수 계산 방식으로 출처(우리 계산·외부)를 나누고 전체 합계를 낸다. 금액은 가짜 값. */
class PayYearTotalServiceTest {

    @Test
    void 우리_계산과_외부_결과를_출처별로_나누고_합친다() {
        PayCalcStore store = mock(PayCalcStore.class);
        when(store.yearTotals("C001", 10L, 2026)).thenReturn(List.of(
                new PayCalcStore.YearTotalRow("EXTERNAL", 1_000L, 100L, 30L, 3L, 2),
                new PayCalcStore.YearTotalRow("INTERNAL", 2_000L, 200L, 50L, 5L, 3)));

        YearTotals t = new PayYearTotalService(store).totals("C001", 10L, 2026);

        assertThat(t.bySource()).extracting(PayYearTotalService.Total::source)
                .containsExactly(Source.EXTERNAL, Source.CALC);
        assertThat(t.sum().taxable()).isEqualTo(3_000L);
        assertThat(t.sum().nontax()).isEqualTo(300L);
        assertThat(t.sum().incomeTax()).isEqualTo(80L);
        assertThat(t.sum().localTax()).isEqualTo(8L);
        assertThat(t.sum().runCount()).isEqualTo(5);
    }

    @Test
    void 확정_결과가_없으면_합계는_0() {
        PayCalcStore store = mock(PayCalcStore.class);
        when(store.yearTotals("C001", 10L, 2026)).thenReturn(List.of());

        YearTotals t = new PayYearTotalService(store).totals("C001", 10L, 2026);

        assertThat(t.bySource()).isEmpty();
        assertThat(t.sum().taxable()).isZero();
        assertThat(t.sum().incomeTax()).isZero();
    }
}
