package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.payroll.PayYearTotalService.Source;
import com.glassehr.payroll.PayYearTotalService.YearTotals;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 연간 누계(#419·#422): 기초 데이터·우리 계산·외부 결과를 출처별로 나누고 전체 합계를 낸다. 금액은 가짜 값. */
class PayYearTotalServiceTest {

    private static final PayOpeningStore.YearSum NO_OPENING = new PayOpeningStore.YearSum(0, 0, 0, 0, 0, 0, 0, 0, 0);

    private PayCalcStore store;
    private PayOpeningStore opening;

    @BeforeEach
    void setUp() {
        store = mock(PayCalcStore.class);
        opening = mock(PayOpeningStore.class);
        when(opening.yearSum("C001", 10L, 2026)).thenReturn(NO_OPENING);
    }

    @Test
    void 우리_계산과_외부_결과를_출처별로_나누고_합친다() {
        when(store.yearTotals("C001", 10L, 2026)).thenReturn(List.of(
                new PayCalcStore.YearTotalRow("EXTERNAL", 1_000L, 100L, 30L, 3L, 0, 0, 0, 0, 2),
                new PayCalcStore.YearTotalRow("INTERNAL", 2_000L, 200L, 50L, 5L, 0, 0, 0, 0, 3)));

        YearTotals t = new PayYearTotalService(store, opening).totals("C001", 10L, 2026);

        assertThat(t.bySource()).extracting(PayYearTotalService.Total::source)
                .containsExactly(Source.EXTERNAL, Source.CALC);
        assertThat(t.sum().taxable()).isEqualTo(3_000L);
        assertThat(t.sum().nontax()).isEqualTo(300L);
        assertThat(t.sum().incomeTax()).isEqualTo(80L);
        assertThat(t.sum().localTax()).isEqualTo(8L);
        assertThat(t.sum().count()).isEqualTo(5);
    }

    @Test
    void 누계는_기초_데이터에_우리_계산을_이어_더한다() {
        // 1~3월 우리 계산, 4~6월(끊긴 기간) 기초 데이터, 7월~ 재구독 후 우리 계산. 기초 데이터는 겹치지 않는 달만 있다(가져오기가 보장).
        when(opening.yearSum("C001", 10L, 2026))
                .thenReturn(new PayOpeningStore.YearSum(9_000L, 600L, 270L, 27L, 11L, 12L, 13L, 14L, 3));
        when(store.yearTotals("C001", 10L, 2026)).thenReturn(List.of(
                new PayCalcStore.YearTotalRow("INTERNAL", 12_000L, 800L, 360L, 36L, 0, 0, 0, 0, 4)));

        YearTotals t = new PayYearTotalService(store, opening).totals("C001", 10L, 2026);

        assertThat(t.bySource()).extracting(PayYearTotalService.Total::source)
                .containsExactly(Source.OPENING, Source.CALC);
        assertThat(t.bySource().get(0).count()).isEqualTo(3);
        assertThat(t.sum().taxable()).isEqualTo(21_000L);
        assertThat(t.sum().nontax()).isEqualTo(1_400L);
        assertThat(t.sum().incomeTax()).isEqualTo(630L);
        assertThat(t.sum().localTax()).isEqualTo(63L);
        assertThat(t.sum().npEmp()).isEqualTo(11L);
        assertThat(t.sum().eiEmp()).isEqualTo(14L);
        assertThat(t.sum().count()).isEqualTo(7);
    }

    @Test
    void 확정_결과가_없으면_합계는_0() {
        when(store.yearTotals("C001", 10L, 2026)).thenReturn(List.of());

        YearTotals t = new PayYearTotalService(store, opening).totals("C001", 10L, 2026);

        assertThat(t.bySource()).isEmpty();
        assertThat(t.sum().taxable()).isZero();
        assertThat(t.sum().incomeTax()).isZero();
    }

    @Test
    void 정산을_포함한_근로자_보험료를_기초_누계에_더한다() {
        when(opening.yearSum("C001", 10L, 2026))
                .thenReturn(new PayOpeningStore.YearSum(0, 0, 0, 0, 10, 20, 30, 40, 1));
        when(store.yearTotals("C001", 10L, 2026)).thenReturn(List.of(
                new PayCalcStore.YearTotalRow("INTERNAL", 0, 0, 0, 0, 1, -2, 3, 4, 1)));

        var total = new PayYearTotalService(store, opening).totals("C001", 10L, 2026).sum();
        assertThat(total).isEqualTo(new PayYearTotalService.Total(null, 0, 0, 0, 0, 11, 18, 33, 44, 2));
    }
}
