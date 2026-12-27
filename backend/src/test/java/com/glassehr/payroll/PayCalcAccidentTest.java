package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.PayCalcEngine.Ledger;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import com.glassehr.payroll.PayEmpInfoStore.InsuranceProfile;
import com.glassehr.payroll.PayRunStore.Target;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * 산재보험 월 보험료(2026-12-27): 사업장 요율(회사 입력, ‰) × 월평균보수, 사업주만. 자격은 산재 신고 이력, 없으면 고용보험 이력.
 * 요율·끝수 단위·취득월 기준은 모두 테스트용 가상 값이다(법정 수치를 새로 쓰지 않는다 — 끝수 단위 시드가 아직 없다).
 */
class PayCalcAccidentTest {

    private static final YearMonth MONTH = YearMonth.of(2026, 3);
    private static final InsuranceProfile PROFILE = new InsuranceProfile(1L, LocalDate.of(1990, 5, 5), 2400);
    private static final Target TARGET = new Target(1L, LocalDate.of(2024, 1, 1), null, false, false, false);
    /** 가상: 사업종류 7.5‰ + 출퇴근재해 0.6‰. */
    private static final AccidentRateStore.Row RATE = new AccidentRateStore.Row(1L, "S01", "본사", null, "가상 업종",
            new BigDecimal("7.5"), new BigDecimal("0.6"), LocalDate.of(2026, 1, 1), null, null);

    /** 가상 기준값: 1일 취득만 그 달 부과, 끝수 10원. */
    private static Function<String, Optional<BigDecimal>> rates(boolean withUnit) {
        return key -> switch (key) {
            case "EMPLOYMENT_ACQUIRE_MONTH_DAY" -> Optional.of(BigDecimal.ONE);
            case "EMPLOYMENT_LOSS_LOOKBACK_DAYS" -> Optional.of(BigDecimal.ONE);
            case "INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT" -> withUnit ? Optional.of(BigDecimal.TEN) : Optional.empty();
            default -> Optional.empty();
        };
    }

    private static Insurance ins(String kind, String status, Long base, LocalDate event) {
        return new Insurance(1L, 1L, kind, status, base, event, event, null, null);
    }

    @Test
    void 월중_재취득해도_상실_전_보수로_부과하고_정산은_한번만_반영한다() {
        var rows = List.of(ins("INDUSTRIAL_ACCIDENT", "ACQUIRED", 3_000_000L, MONTH.minusMonths(1).atDay(1)),
                ins("INDUSTRIAL_ACCIDENT", "LOST", null, MONTH.atDay(10)),
                ins("INDUSTRIAL_ACCIDENT", "ACQUIRED", 2_000_000L, MONTH.atDay(20)));
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var row = PayCalcService.accident(TARGET, MONTH, rows, PROFILE, RATE,
                Map.of("INDUSTRIAL_ACCIDENT_SETTLE", List.of(new Ledger(1, 300L, null))), rates(true), warnings);
        assertThat(row.baseApplied()).isEqualTo(3_000_000L);
        assertThat(row.employerAmount()).isEqualTo(24_300L);
        assertThat(row.employeeAmount()).isEqualTo(300L);
        assertThat(warnings).isEmpty();
    }

    @Test
    void 다음달_산재_취득은_이번달_고용보험_이력_대체를_막지_않는다() {
        var rows = List.of(ins("EMPLOYMENT", "ACQUIRED", 3_000_000L, MONTH.minusMonths(1).atDay(1)),
                ins("INDUSTRIAL_ACCIDENT", "ACQUIRED", 2_000_000L, MONTH.plusMonths(1).atDay(1)));
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var row = PayCalcService.accident(TARGET, MONTH, rows, PROFILE, RATE, Map.of(), rates(true), warnings);
        assertThat(row.employerAmount()).isEqualTo(24_300L);
        assertThat(warnings).isEmpty();
    }

    @Test
    void 고용보험_이력의_월평균보수에_사업장_요율을_곱해_사업주만_부담한다() {
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var row = PayCalcService.accident(TARGET, MONTH, List.of(ins("EMPLOYMENT", "ACQUIRED", 3_012_345L,
                LocalDate.of(2025, 1, 1))), PROFILE, RATE, Map.of(), rates(true), warnings);
        // 3,012,345 × 8.1 / 1000 = 24,399.99… → 10원 미만 버림 24,390
        assertThat(row.insurance()).isEqualTo("INDUSTRIAL_ACCIDENT");
        assertThat(row.baseApplied()).isEqualTo(3_012_345L);
        assertThat(row.premium()).isZero();
        assertThat(row.employeeAmount()).isZero();
        assertThat(row.employerAmount()).isEqualTo(24_390L);
        assertThat(row.basisText()).contains("8.1‰", "본사 가상 업종");
        assertThat(warnings).isEmpty();
    }

    @Test
    void 산재_신고_이력이_있으면_그것을_쓰고_고용보험_적용_제외는_옮기지_않는다() {
        var rows = List.of(ins("EMPLOYMENT", "EXEMPT", null, LocalDate.of(2025, 1, 1)),
                ins("INDUSTRIAL_ACCIDENT", "ACQUIRED", 2_000_000L, LocalDate.of(2025, 1, 1)));
        var row = PayCalcService.accident(TARGET, MONTH, rows, PROFILE, RATE, Map.of(), rates(true), new ArrayList<>());
        assertThat(row.employerAmount()).isEqualTo(16_200L);
        assertThat(row.exempt()).isFalse();
        // 고용보험이 적용 제외뿐이면 산재 자격 이력이 없는 것으로 본다
        assertThat(PayCalcService.accident(TARGET, MONTH, List.of(rows.get(0)), PROFILE, RATE, Map.of(), rates(true),
                new ArrayList<>())).isNull();
    }

    @Test
    void 사업장_요율이나_끝수_기준값이_없으면_경고_없이_행을_만들지_않는다() {
        var history = List.of(ins("EMPLOYMENT", "ACQUIRED", 3_000_000L, LocalDate.of(2025, 1, 1)));
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        assertThat(PayCalcService.accident(TARGET, MONTH, history, PROFILE, null, Map.of(), rates(true), warnings)).isNull();
        assertThat(PayCalcService.accident(TARGET, MONTH, history, PROFILE, RATE, Map.of(), rates(false), warnings)).isNull();
        assertThat(warnings).isEmpty();
    }

    @Test
    void 신고_금액이_없으면_그_달_과세_급여로_계산한다() {
        var noBase = List.of(ins("EMPLOYMENT", "ACQUIRED", null, LocalDate.of(2025, 1, 1)));
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var row = PayCalcService.accident(TARGET, MONTH, noBase, PROFILE, RATE, Map.of(), rates(true), 3_000_000L, warnings);
        var same = PayCalcService.accident(TARGET, MONTH, List.of(ins("EMPLOYMENT", "ACQUIRED", 3_000_000L,
                LocalDate.of(2025, 1, 1))), PROFILE, RATE, Map.of(), rates(true), new ArrayList<>());
        assertThat(row.employerAmount()).isEqualTo(same.employerAmount()).isPositive();
        assertThat(PayCalcService.accident(TARGET, MONTH, noBase, PROFILE, RATE, Map.of(), rates(true), warnings)).isNull();
        assertThat(warnings).isEmpty();
    }

    @Test
    void 월중_취득은_그_달_부과하지_않고_상실_뒤에는_정산만_반영한다() {
        var midMonth = List.of(ins("EMPLOYMENT", "ACQUIRED", 3_000_000L, MONTH.atDay(10)));
        assertThat(PayCalcService.accident(TARGET, MONTH, midMonth, PROFILE, RATE, Map.of(), rates(true),
                new ArrayList<>())).isNull();
        var lost = List.of(ins("EMPLOYMENT", "ACQUIRED", 3_000_000L, LocalDate.of(2025, 1, 1)),
                ins("EMPLOYMENT", "LOST", null, MONTH.minusMonths(1).atDay(5)));
        var row = PayCalcService.accident(TARGET, MONTH, lost, PROFILE, RATE,
                Map.of("INDUSTRIAL_ACCIDENT_SETTLE", List.of(new Ledger(1, 300L, null))), rates(true), new ArrayList<>());
        assertThat(row.settleAmount()).isEqualTo(300L);
        assertThat(row.employerAmount()).isZero();
    }
}
