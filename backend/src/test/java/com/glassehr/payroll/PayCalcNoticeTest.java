package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.PayCalcEngine.Ledger;
import com.glassehr.payroll.PayRunStore.Target;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 공단 고지 금액 공제(회사 설정 PAY_INSURANCE_NOTICE_MODE = 1, 2026-12-27). 금액은 가짜 값. */
class PayCalcNoticeTest {

    private static final YearMonth MONTH = YearMonth.of(2026, 12);
    private static final Target TARGET = new Target(1L, LocalDate.of(2024, 1, 1), null, false, false, false);

    @Test
    void 올린_고지_금액을_그대로_공제하고_원장_정산을_더한다() {
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var rows = PayCalcService.noticeRows(TARGET, MONTH, Map.of("HEALTH", new long[] {90_000, 90_000},
                "NATIONAL_PENSION", new long[] {120_000, 120_000}, "INDUSTRIAL_ACCIDENT", new long[] {0, 24_000}),
                Map.of("HEALTH_SETTLE", List.of(new Ledger(1, -5_000L, null)),
                        "EMPLOYMENT_SETTLE", List.of(new Ledger(2, 1_000L, null))), warnings);
        assertThat(rows).extracting(PayCalcStore.InsuranceRow::insurance)
                .containsExactly("NATIONAL_PENSION", "HEALTH", "EMPLOYMENT", "INDUSTRIAL_ACCIDENT");
        assertThat(rows.get(1)).satisfies(r -> {
            assertThat(r.premium()).isEqualTo(90_000L);
            assertThat(r.settleAmount()).isEqualTo(-5_000L);
            assertThat(r.employeeAmount()).isEqualTo(85_000L);
            assertThat(r.employerAmount()).isEqualTo(90_000L);
            assertThat(r.baseApplied()).isZero();
            assertThat(r.basisText()).contains("공단 고지 금액(2026-12)");
        });
        assertThat(rows.get(2).employeeAmount()).isEqualTo(1_000L);
        assertThat(rows.get(3).employerAmount()).isEqualTo(24_000L);
        assertThat(warnings).isEmpty();
    }

    @Test
    void 고지_금액이_하나도_없으면_공제하지_않고_경고한다() {
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        assertThat(PayCalcService.noticeRows(TARGET, MONTH, Map.of(), Map.of(), warnings)).isEmpty();
        assertThat(warnings).singleElement().satisfies(w -> {
            assertThat(w.code()).isEqualTo("INSURANCE_NOTICE_MISSING");
            assertThat(w.message()).contains("2026-12", "4대보험 관리");
        });
    }
}
