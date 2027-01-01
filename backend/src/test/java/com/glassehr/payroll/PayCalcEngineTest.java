package com.glassehr.payroll;

import com.glassehr.payroll.PayCalcEngine.CalcMethod;
import com.glassehr.payroll.PayCalcEngine.EmpInput;
import com.glassehr.payroll.PayCalcEngine.Item;
import com.glassehr.payroll.PayCalcEngine.Ledger;
import com.glassehr.payroll.PayCalcEngine.Line;
import com.glassehr.payroll.PayCalcEngine.NontaxLimit;
import com.glassehr.payroll.PayCalcEngine.Premium;
import com.glassehr.payroll.PayCalcEngine.Proration;
import com.glassehr.payroll.PayCalcEngine.Rates;
import com.glassehr.payroll.PayCalcEngine.Result;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 지급 항목 계산(#417). 일할 경계는 법정 값이 아닌 회사 계산이라 일반 테스트(설계 4.3), 비과세 한도 경계는
 * tests/legal-fixtures/payroll-nontax-limit.csv 의 한도를 정답으로 쓴다. 가산율 숫자는 산술 확인용 입력값이고,
 * 법정 가산수당 정답 검증은 가산수당 fixture 가 들어오면 별도 fixture 테스트로 한다.
 */
class PayCalcEngineTest {

    private static final Rates RATES = new Rates(BigDecimal.valueOf(50), BigDecimal.valueOf(50),
            BigDecimal.valueOf(50), BigDecimal.valueOf(100), true);

    private static Item wage(boolean prorate) {
        return new Item("BASE", "기본급", CalcMethod.WAGE, null, null, true, "TAXABLE", null, prorate);
    }

    private static Item premium(String code, Premium p) {
        return new Item(code, code, CalcMethod.PREMIUM, null, p, false, "TAXABLE", null, false);
    }

    private static EmpInput emp(Long wage, Map<String, List<Ledger>> ledger, Proration pr, Long stdMinutes) {
        return new EmpInput(1L, wage, "월급", Map.of(), ledger, pr, stdMinutes);
    }

    private static Line line(Result r, String code) {
        return r.lines().stream().filter(l -> l.code().equals(code)).findFirst().orElseThrow();
    }

    // --- 일할 경계 ---

    @Test
    void 입사일이_말일이면_하루치() {
        Proration pr = Proration.calendarDays(YearMonth.of(2026, 1), LocalDate.of(2026, 1, 31), null, 0);
        assertThat(pr.paidDays()).isEqualTo(1);
        assertThat(pr.baseDays()).isEqualTo(31);
        Result r = PayCalcEngine.calculate(List.of(wage(true)), emp(3_100_000L, Map.of(), pr, null), RATES, Map.of());
        assertThat(line(r, "BASE").amount()).isEqualTo(100_000);
    }

    @Test
    void 퇴사일이_1일이면_하루치_원미만_절사() {
        Proration pr = Proration.calendarDays(YearMonth.of(2026, 4), null, LocalDate.of(2026, 4, 1), 0);
        assertThat(pr.paidDays()).isEqualTo(1);
        Result r = PayCalcEngine.calculate(List.of(wage(true)), emp(1_000_000L, Map.of(), pr, null), RATES, Map.of());
        // 1,000,000 × 1/30 = 33,333.33… → 원 미만 절사
        assertThat(line(r, "BASE").amount()).isEqualTo(33_333);
    }

    @Test
    void 윤년_2월29일_입사와_평년_2월() {
        Proration leap = Proration.calendarDays(YearMonth.of(2028, 2), LocalDate.of(2028, 2, 29), null, 0);
        assertThat(leap.paidDays()).isEqualTo(1);
        assertThat(leap.baseDays()).isEqualTo(29);
        Proration plain = Proration.calendarDays(YearMonth.of(2027, 2), LocalDate.of(2027, 2, 15), null, 0);
        assertThat(plain.paidDays()).isEqualTo(14);
        assertThat(plain.baseDays()).isEqualTo(28);
    }

    @Test
    void 무급휴직_일수를_빼고_휴직중_지급_항목은_전액() {
        Proration pr = Proration.calendarDays(YearMonth.of(2026, 6), null, null, 10);
        Item fixed = new Item("TEAM", "직책수당", CalcMethod.FIXED, null, null, false, "TAXABLE", null, false, true);
        EmpInput in = new EmpInput(1L, 3_000_000L, "월급", Map.of("TEAM", 200_000L), Map.of(), pr, null);
        Result r = PayCalcEngine.calculate(List.of(wage(true), fixed), in, RATES, Map.of());
        assertThat(line(r, "BASE").amount()).isEqualTo(2_000_000);
        assertThat(line(r, "TEAM").amount()).isEqualTo(200_000);
        assertThat(r.gross()).isEqualTo(2_200_000);
    }

    @Test
    void 입사와_휴직을_구분하고_계산식은_한번만_일할한다() {
        Proration pr = Proration.calendarDays(YearMonth.of(2026, 11), LocalDate.of(2026, 11, 6), null, 10);
        Item fixed = new Item("TEAM", "직책수당", CalcMethod.FIXED, null, null, false, "TAXABLE", null, false);
        Item formula = new Item("EXTRA", "추가", CalcMethod.FORMULA, "ITEM_TEAM", null, false, "TAXABLE", null, false);
        Item paid = new Item("PAID", "유지", CalcMethod.WAGE, null, null, false, "TAXABLE", null, true, true);
        EmpInput in = new EmpInput(1L, 3_000_000L, "월급", Map.of("TEAM", 300_000L), Map.of(), pr, null);
        Result r = PayCalcEngine.calculate(List.of(wage(true), fixed, formula, paid), in, RATES, Map.of());
        assertThat(line(r, "BASE").amount()).isEqualTo(1_500_000);
        assertThat(line(r, "TEAM").amount()).isEqualTo(200_000);
        assertThat(line(r, "EXTRA").amount()).isEqualTo(200_000);
        assertThat(line(r, "PAID").amount()).isEqualTo(2_500_000);
    }

    @Test
    void 월_전체_재직이면_일할하지_않음() {
        Proration pr = Proration.calendarDays(YearMonth.of(2026, 3), LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), 0);
        assertThat(pr.partial()).isFalse();
    }

    @Test
    void 일할_대상_식이_일할_대상_기본급을_참조해도_비율은_한_번만() {
        Proration pr = Proration.calendarDays(YearMonth.of(2026, 6), LocalDate.of(2026, 6, 16), null, 0);
        assertThat(pr.paidDays()).isEqualTo(15);
        assertThat(pr.baseDays()).isEqualTo(30);
        Item allow = new Item("ALLOW", "수당", CalcMethod.FORMULA, "round(ITEM_BASE / 10, 0)", null, true,
                "TAXABLE", null, true);
        Item flat = new Item("FLAT", "정액 식", CalcMethod.FORMULA, "round(ITEM_BASE / 10, 0)", null, false,
                "TAXABLE", null, false);
        Result r = PayCalcEngine.calculate(List.of(wage(true), allow, flat), emp(2_000_000L, Map.of(), pr, null),
                RATES, Map.of());
        assertThat(line(r, "BASE").amount()).isEqualTo(1_000_000);
        // 월 200,000 × 15/30 = 100,000 (일할된 기본급을 다시 일할해 50,000 이 되면 안 됨)
        assertThat(line(r, "ALLOW").amount()).isEqualTo(100_000);
        // 일할 대상이 아닌 식은 참조 항목의 실제 지급액(1,000,000)으로 계산
        assertThat(line(r, "FLAT").amount()).isEqualTo(100_000);
    }

    @Test
    void 가산율이_없으면_가산수당과_그_참조_항목만_보류하고_나머지는_계산() {
        Item ref = new Item("OT_BONUS", "연장 연동", CalcMethod.FORMULA, "round(ITEM_OT / 10, 0)", null, false,
                "TAXABLE", null, false);
        Map<String, List<Ledger>> ledger = Map.of("OVERTIME_MIN", List.of(new Ledger(11L, null, 60L)));
        Result r = PayCalcEngine.calculate(List.of(wage(false), premium("OT", Premium.OVERTIME), ref),
                emp(2_000_000L, ledger, Proration.full(30), 12_540L), null, Map.of());
        assertThat(r.warnings()).noneMatch(w -> "ORDER_INVALID".equals(w.code()));
        assertThat(line(r, "BASE").amount()).isEqualTo(2_000_000);
        assertThat(r.lines()).noneMatch(l -> "OT".equals(l.code()) || "OT_BONUS".equals(l.code()));
        assertThat(r.warnings()).anyMatch(w -> "OT".equals(w.itemCode()) && "RATE_MISSING".equals(w.code()));
        assertThat(r.warnings()).anyMatch(w -> "OT_BONUS".equals(w.itemCode()));
        assertThat(r.gross()).isEqualTo(2_000_000);
    }

    @Test
    void 일할_중_식_항목의_통상임금은_일할_전_월_금액으로_합산() {
        Proration pr = Proration.calendarDays(YearMonth.of(2026, 6), LocalDate.of(2026, 6, 16), null, 0);
        Item allow = new Item("ALLOW", "수당", CalcMethod.FORMULA, "round(ITEM_BASE / 10, 0)", null, true,
                "TAXABLE", null, false);
        Map<String, List<Ledger>> ledger = Map.of("OVERTIME_MIN", List.of(new Ledger(11L, null, 60L)));
        // 통상임금 = 기본급 1,900,000 + 수당 190,000(일할 전 월 금액) = 2,090,000 ÷ 209시간 = 시급 10,000
        Result r = PayCalcEngine.calculate(List.of(wage(true), allow, premium("OT", Premium.OVERTIME)),
                emp(1_900_000L, ledger, pr, 12_540L), RATES, Map.of());
        assertThat(line(r, "ALLOW").amount()).isEqualTo(95_000);
        assertThat(line(r, "OT").amount()).isEqualTo(15_000);
    }

    @Test
    void 통상임금_항목을_계산하지_못하면_가산수당도_보류() {
        Map<String, List<Ledger>> ledger = Map.of("OVERTIME_MIN", List.of(new Ledger(11L, null, 60L)));
        Item ordFormula = new Item("ORD_X", "통상시급 식", CalcMethod.FORMULA, "round(ORDINARY_HOURLY_WAGE, 0)", null,
                false, "TAXABLE", null, false);
        Result r = PayCalcEngine.calculate(List.of(wage(false), premium("OT", Premium.OVERTIME), ordFormula),
                emp(null, ledger, Proration.full(30), 12_540L), RATES, Map.of());
        assertThat(r.lines()).isEmpty();
        assertThat(r.warnings()).extracting(PayCalcEngine.Warning::itemCode).containsExactlyInAnyOrder("BASE", "OT", "ORD_X");
        assertThat(r.warnings()).allMatch(w -> w.code().equals("SOURCE_MISSING"));
        assertThat(r.warnings().stream().filter(w -> "OT".equals(w.itemCode())).findFirst().orElseThrow().message())
                .contains("BASE");
    }

    // --- 가산수당(산술) · 근태 미구독 + 수기·엑셀 원장 ---

    @Test
    void 수기_엑셀_원장으로_가산수당과_원장_금액_항목을_계산() {
        Map<String, List<Ledger>> ledger = Map.of(
                "OVERTIME_MIN", List.of(new Ledger(11L, null, 90L)),        // 수기 입력
                "NIGHT_MIN", List.of(new Ledger(12L, null, 60L)),           // 파일 가져오기
                "HOLIDAY_MIN", List.of(new Ledger(13L, null, 480L)),
                "HOLIDAY_EXCESS_MIN", List.of(new Ledger(14L, null, 60L)),
                "BONUS_X", List.of(new Ledger(15L, 30_000L, null), new Ledger(16L, 20_000L, null)));
        List<Item> items = List.of(wage(false),
                premium("OT", Premium.OVERTIME), premium("NT", Premium.NIGHT),
                premium("HD", Premium.HOLIDAY), premium("HX", Premium.HOLIDAY_EXCESS),
                new Item("BONUS_X", "성과금", CalcMethod.INPUT, null, null, false, "TAXABLE", null, false));
        // 통상임금 2,090,000 ÷ 기준 12,540분(209시간) = 시급 10,000
        Result r = PayCalcEngine.calculate(items, emp(2_090_000L, ledger, Proration.full(31), 12_540L), RATES, Map.of());
        assertThat(r.warnings()).isEmpty();
        assertThat(line(r, "OT").amount()).isEqualTo(22_500);   // 1.5h × 10,000 × 150%
        assertThat(line(r, "NT").amount()).isEqualTo(5_000);    // 1h × 10,000 × 50%
        assertThat(line(r, "HD").amount()).isEqualTo(120_000);  // 8h × 10,000 × 150%
        assertThat(line(r, "HX").amount()).isEqualTo(20_000);   // 1h × 10,000 × 200%
        assertThat(line(r, "OT").inputIds()).containsExactly(11L);
        assertThat(line(r, "OT").basis()).contains("90분").contains("150%");
        assertThat(line(r, "BONUS_X").amount()).isEqualTo(50_000);
        assertThat(line(r, "BONUS_X").inputIds()).containsExactly(15L, 16L);
    }

    @Test
    void 가산_미적용_규모면_연장은_100퍼센트_야간은_0() {
        Rates noScope = new Rates(BigDecimal.valueOf(50), BigDecimal.valueOf(50), BigDecimal.valueOf(50),
                BigDecimal.valueOf(100), false);
        Map<String, List<Ledger>> ledger = Map.of("OVERTIME_MIN", List.of(new Ledger(1L, null, 60L)),
                "NIGHT_MIN", List.of(new Ledger(2L, null, 60L)));
        Result r = PayCalcEngine.calculate(List.of(wage(false), premium("OT", Premium.OVERTIME), premium("NT", Premium.NIGHT)),
                emp(2_090_000L, ledger, Proration.full(30), 12_540L), noScope, Map.of());
        assertThat(line(r, "OT").amount()).isEqualTo(10_000);
        assertThat(line(r, "NT").amount()).isZero();
    }

    @Test
    void 보상휴가_소멸분은_가산을_다시_곱하지_않음_원미만_올림() {
        Map<String, List<Ledger>> ledger = Map.of("COMP_LEAVE_EXPIRED_MIN", List.of(new Ledger(1L, null, 7L)));
        Result r = PayCalcEngine.calculate(List.of(wage(false), premium("CL", Premium.COMP_LEAVE_EXPIRED)),
                emp(2_090_000L, ledger, Proration.full(30), 12_540L), RATES, Map.of());
        // 7분 ÷ 60 × 10,000 = 1,166.66… → 원 미만 올림
        assertThat(line(r, "CL").amount()).isEqualTo(1_167);
    }

    // --- 연차 미사용 수당(#426): 월 통상임금 2,090,000 ÷ 209시간 = 시급 10,000, 1일 8시간 → 1일 통상임금 80,000 ---

    private static Result annualLeave(List<Ledger> rows, PayCalcEngine.DailyWage dw, PayCalcEngine.AverageDaily avg,
                                      Rates rates) {
        EmpInput in = new EmpInput(1L, 2_090_000L, "월급", Map.of(), Map.of("ANNUAL_LEAVE_UNUSED_DAY", rows),
                Proration.full(30), 12_540L, 480L, dw, avg);
        return PayCalcEngine.calculate(List.of(wage(false), premium("AL", Premium.ANNUAL_LEAVE_UNUSED)), in, rates,
                Map.of());
    }

    @Test
    void 연차_미사용_수당_통상임금_분수_일수_원미만_올림_가산율_없어도_계산() {
        // 3/2 + 1/3 = 11/6 일 × 80,000 = 146,666.66… → 원 미만 올림
        Result r = annualLeave(List.of(new Ledger(1L, null, 3L, 2L), new Ledger(2L, null, 1L, 3L)),
                PayCalcEngine.DailyWage.ORDINARY, null, null);
        assertThat(line(r, "AL").amount()).isEqualTo(146_667);
        assertThat(line(r, "AL").inputIds()).containsExactly(1L, 2L);
        assertThat(line(r, "AL").basis()).contains("1일 통상임금 80000원");
    }

    @Test
    void 연차_미사용_수당_평균임금이_통상임금보다_크면_평균임금() {
        Result r = annualLeave(List.of(new Ledger(1L, null, 2L, 1L)), PayCalcEngine.DailyWage.AVERAGE,
                new PayCalcEngine.AverageDaily(new BigDecimal("100000.5"), "테스트", null), RATES);
        assertThat(line(r, "AL").amount()).isEqualTo(200_001);
    }

    @Test
    void 연차_미사용_수당_평균임금이_통상임금보다_적으면_통상임금_제2조_제2항() {
        Result r = annualLeave(List.of(new Ledger(1L, null, 2L, 1L)), PayCalcEngine.DailyWage.AVERAGE,
                new PayCalcEngine.AverageDaily(new BigDecimal("70000"), "테스트", null), RATES);
        assertThat(line(r, "AL").amount()).isEqualTo(160_000);
        assertThat(line(r, "AL").basis()).contains("제2조 제2항");
    }

    @Test
    void 연차_미사용_수당은_설정_평균임금_기준시간이_없으면_0_대신_보류() {
        List<Ledger> rows = List.of(new Ledger(1L, null, 1L, 1L));
        assertThat(annualLeave(rows, null, null, RATES).warnings())
                .anyMatch(w -> "AL".equals(w.itemCode()) && "SETTING_MISSING".equals(w.code()));
        Result avg = annualLeave(rows, PayCalcEngine.DailyWage.AVERAGE,
                new PayCalcEngine.AverageDaily(null, null, "상여 지급대상기간 확인 필요"), RATES);
        assertThat(avg.warnings()).anyMatch(w -> "AVERAGE_WAGE_UNAVAILABLE".equals(w.code())
                && w.message().contains("상여"));
        assertThat(avg.lines()).noneMatch(l -> l.code().equals("AL"));
        EmpInput noDaily = new EmpInput(1L, 2_090_000L, "월급", Map.of(), Map.of("ANNUAL_LEAVE_UNUSED_DAY", rows),
                Proration.full(30), 12_540L, null, PayCalcEngine.DailyWage.ORDINARY, null);
        assertThat(PayCalcEngine.calculate(List.of(wage(false), premium("AL", Premium.ANNUAL_LEAVE_UNUSED)), noDaily,
                RATES, Map.of()).warnings()).anyMatch(w -> "STD_HOURS_MISSING".equals(w.code()));
    }

    @Test
    void 통상임금_포함_원장에서도_소급분만_제외하고_지급액은_유지한다() {
        Item item = new Item("TEAM", "직책수당", CalcMethod.INPUT, null, null, true, "TAXABLE", null, false);
        EmpInput in = emp(1_881_000L, Map.of("TEAM", List.of(new Ledger(1, 209_000L, null),
                new Ledger(2, 418_000L, null, 1, false, true)),
                "OVERTIME_MIN", List.of(new Ledger(3, null, 60L))), Proration.full(30), 12_540L);
        Result r = PayCalcEngine.calculate(List.of(wage(true), item, premium("OT", Premium.OVERTIME)), in, RATES,
                Map.of());
        assertThat(line(r, "TEAM").amount()).isEqualTo(627_000L);
        assertThat(line(r, "OT").amount()).isEqualTo(15_000L);
    }

    @Test
    void 통상임금은_일할_전_월_금액과_통상임금_포함_항목만_합산() {
        Item meal = new Item("MEAL", "식대", CalcMethod.FIXED, null, null, false, "NONTAX", "MEAL", false);
        Item team = new Item("TEAM", "직책수당", CalcMethod.FIXED, null, null, true, "TAXABLE", null, true);
        Map<String, List<Ledger>> ledger = Map.of("OVERTIME_MIN", List.of(new Ledger(1L, null, 60L)));
        EmpInput in = new EmpInput(1L, 1_881_000L, "월급", Map.of("MEAL", 200_000L, "TEAM", 209_000L), ledger,
                Proration.calendarDays(YearMonth.of(2026, 6), LocalDate.of(2026, 6, 16), null, 0), 12_540L);
        Result r = PayCalcEngine.calculate(List.of(wage(true), meal, team, premium("OT", Premium.OVERTIME)), in, RATES,
                Map.of("MEAL", new NontaxLimit(200_000L, false, 0)));
        // 통상임금 = 1,881,000 + 209,000 = 2,090,000 (식대 제외, 일할 전) → 시급 10,000
        assertThat(line(r, "OT").amount()).isEqualTo(15_000);
        assertThat(line(r, "BASE").amount()).isEqualTo(940_500);
    }

    @Test
    void 식_항목은_원장과_앞_항목을_읽고_근거에_쓴_값을_남김() {
        Item f = new Item("DUTY", "당직수당", CalcMethod.FORMULA, "INPUT_DUTY_CNT * 30000 + ITEM_BASE * 0", null,
                false, "TAXABLE", null, false);
        Map<String, List<Ledger>> ledger = Map.of("DUTY_CNT", List.of(new Ledger(7L, null, 3L)));
        Result r = PayCalcEngine.calculate(List.of(f, wage(false)), emp(1_000_000L, ledger, Proration.full(30), null),
                RATES, Map.of());
        assertThat(line(r, "DUTY").amount()).isEqualTo(90_000);
        assertThat(line(r, "DUTY").basis()).contains("INPUT_DUTY_CNT=3");
        assertThat(line(r, "DUTY").inputIds()).containsExactly(7L);
    }

    // --- 출처 없음 경고 ---

    @Test
    void 원장_입력이_없는_입력_가산_항목은_0으로_보고_확인_사항만_남기고_식_변수는_출처_없음() {
        Item f = new Item("NIGHTX", "야간 식", CalcMethod.FORMULA, "round(INPUT_NIGHT_MIN / 60 * ORDINARY_HOURLY_WAGE, 0)",
                null, false, "TAXABLE", null, false);
        Item input = new Item("BONUS_X", "성과금", CalcMethod.INPUT, null, null, false, "TAXABLE", null, false);
        Result r = PayCalcEngine.calculate(List.of(wage(false), premium("OT", Premium.OVERTIME), f, input),
                emp(2_090_000L, Map.of(), Proration.full(30), 12_540L), RATES, Map.of());
        assertThat(r.lines()).extracting(Line::code).containsExactly("BASE");
        assertThat(r.warnings()).filteredOn(PayCalcEngine.Warning::note)
                .extracting(PayCalcEngine.Warning::itemCode).containsExactlyInAnyOrder("OT", "BONUS_X");
        assertThat(r.warnings()).filteredOn(PayCalcEngine.Warning::note)
                .allSatisfy(w -> assertThat(w.code()).isEqualTo("INPUT_EMPTY"));
        // 식의 INPUT_ 변수는 식을 만든 사람이 정한 값이라 그대로 출처 없음 경고
        assertThat(r.warnings()).filteredOn(w -> !w.note()).singleElement().satisfies(w -> {
            assertThat(w.itemCode()).isEqualTo("NIGHTX");
            assertThat(w.code()).isEqualTo("SOURCE_MISSING");
        });
    }

    @Test
    void 입력이_없는_항목을_참조하는_식은_0으로_계산하고_통상임금_합계도_막지_않는다() {
        Item input = new Item("SHIFT", "교대수당", CalcMethod.INPUT, null, null, true, "TAXABLE", null, false);
        Item f = new Item("SHIFT2", "교대수당 가산", CalcMethod.FORMULA, "ITEM_SHIFT * 2", null, false, "TAXABLE", null,
                false);
        Map<String, List<Ledger>> ledger = Map.of("OVERTIME_MIN", List.of(new Ledger(1L, null, 60L)));
        Result r = PayCalcEngine.calculate(List.of(wage(true), input, f, premium("OT", Premium.OVERTIME)),
                emp(2_090_000L, ledger, Proration.full(30), 12_540L), RATES, Map.of());
        assertThat(line(r, "SHIFT2").amount()).isZero();
        // 통상임금 = 기본급 2,090,000(교대수당 0) ÷ 209시간 = 10,000 × 150%
        assertThat(line(r, "OT").amount()).isEqualTo(15_000);
        assertThat(r.warnings()).allMatch(PayCalcEngine.Warning::note);
    }

    @Test
    void 상여_규칙은_원장_입력이_없을_때만_월_임금_곱하기_지급률() {
        Item bonus = new Item("BONUS", "상여", CalcMethod.INPUT, null, null, false, "TAXABLE", null, false);
        var rules = Map.of("BONUS", new PayCalcEngine.Bonus("정기상여", new BigDecimal("33.3333")));
        Result r = PayCalcEngine.calculate(List.of(wage(false), bonus),
                emp(3_000_001L, Map.of(), Proration.full(30), 12_540L), RATES, Map.of(), false, rules);
        // 3,000,001 × 33.3333% = 999,999.33 → 원 미만 절사
        assertThat(line(r, "BONUS").amount()).isEqualTo(999_999L);
        assertThat(line(r, "BONUS").basis()).contains("정기상여", "33.3333%");
        assertThat(r.warnings()).isEmpty();
        Map<String, List<Ledger>> uploaded = Map.of("BONUS", List.of(new Ledger(5L, 500_000L, null)));
        Result manual = PayCalcEngine.calculate(List.of(wage(false), bonus),
                emp(3_000_001L, uploaded, Proration.full(30), 12_540L), RATES, Map.of(), false, rules);
        assertThat(line(manual, "BONUS").amount()).isEqualTo(500_000L);
        Result noWage = PayCalcEngine.calculate(List.of(bonus), emp(null, Map.of(), Proration.full(30), 12_540L), RATES,
                Map.of(), false, rules);
        assertThat(noWage.warnings()).singleElement().satisfies(w -> assertThat(w.code()).isEqualTo("SOURCE_MISSING"));
    }

    @Test
    void 월_기준시간이_없으면_가산수당_경고() {
        Map<String, List<Ledger>> ledger = Map.of("OVERTIME_MIN", List.of(new Ledger(1L, null, 60L)));
        Result r = PayCalcEngine.calculate(List.of(wage(false), premium("OT", Premium.OVERTIME)),
                emp(2_090_000L, ledger, Proration.full(30), null), RATES, Map.of());
        assertThat(r.warnings()).extracting(PayCalcEngine.Warning::code).containsExactly("STD_HOURS_MISSING");
    }

    // --- 비과세 한도 경계(정답: payroll-nontax-limit.csv) ---

    static Stream<Arguments> monthlyLimits() throws IOException {
        Path p = Path.of("../tests/legal-fixtures/payroll-nontax-limit.csv");
        if (!Files.isRegularFile(p)) {
            p = Path.of("tests/legal-fixtures/payroll-nontax-limit.csv");
        }
        List<String> rows = Files.readAllLines(p, StandardCharsets.UTF_8);
        List<Arguments> out = new ArrayList<>();
        for (String row : rows.subList(1, rows.size())) {
            String[] c = row.split(",", 5);
            if (c.length >= 4 && "MONTH".equals(c[2]) && !c[3].isBlank()) {
                out.add(Arguments.of(c[0], c[1], Long.parseLong(c[3])));
            }
        }
        assertThat(out).isNotEmpty();
        return out.stream();
    }

    @ParameterizedTest(name = "{0} {1} 한도 {2}")
    @MethodSource("monthlyLimits")
    void 비과세_한도_경계_한도까지_비과세_초과분_과세(String kind, String asOf, long limit) {
        Item a = new Item("NT1", "비과세1", CalcMethod.FIXED, null, null, false, "NONTAX", kind, false);
        Item b = new Item("NT2", "비과세2", CalcMethod.FIXED, null, null, false, "NONTAX", kind, false);
        Map<String, NontaxLimit> limits = Map.of(kind, new NontaxLimit(limit, false, 0));

        Result exact = PayCalcEngine.calculate(List.of(a), new EmpInput(1L, null, null, Map.of("NT1", limit), Map.of(),
                Proration.full(30), null), RATES, limits);
        assertThat(exact.nontax()).isEqualTo(limit);
        assertThat(exact.taxable()).isZero();

        // 같은 종류 두 항목 합계가 한도 + 1원 → 1원 과세
        Result over = PayCalcEngine.calculate(List.of(a, b), new EmpInput(1L, null, null,
                Map.of("NT1", limit, "NT2", 1L), Map.of(), Proration.full(30), null), RATES, limits);
        assertThat(over.nontax()).isEqualTo(limit);
        assertThat(over.taxable()).isEqualTo(1);
        assertThat(line(over, "NT2").taxable()).isEqualTo(1);
    }

    @Test
    void 소급_비과세가_먼저_계산돼도_당월_한도를_쓰지_않는다() {
        Item retro = new Item("NT1", "소급", CalcMethod.INPUT, null, null, false, "NONTAX", "K", false);
        Item monthly = new Item("NT2", "당월", CalcMethod.INPUT, null, null, false, "NONTAX", "K", false);
        EmpInput in = emp(null, Map.of("NT1", List.of(new Ledger(1, 30L, null, 1, false, true)),
                "NT2", List.of(new Ledger(2, 110L, null))), Proration.full(30), null);
        Result result = PayCalcEngine.calculate(List.of(retro, monthly), in, RATES,
                Map.of("K", new NontaxLimit(100L, false, 0)));
        assertThat(line(result, "NT2").nontax()).isEqualTo(100L);
        Result out = PayCalcService.retroLines(result, "NT1", 30L);
        assertThat(out.nontax()).isEqualTo(130L);
        assertThat(out.taxable()).isEqualTo(10L);

        EmpInput mixed = emp(null, Map.of("NT1", List.of(new Ledger(1, 30L, null, 1, false, true),
                new Ledger(3, 120L, null))), Proration.full(30), null);
        Result combined = PayCalcEngine.calculate(List.of(retro), mixed, RATES,
                Map.of("K", new NontaxLimit(100L, false, 0)));
        assertThat(PayCalcService.retroLines(combined, "NT1", 30L).taxable()).isEqualTo(20L);
    }

    @Test
    void 이미_쓴_한도와_한도값_없음() {
        Item a = new Item("NT1", "비과세1", CalcMethod.FIXED, null, null, false, "NONTAX", "K", false);
        EmpInput in = new EmpInput(1L, null, null, Map.of("NT1", 100L), Map.of(), Proration.full(30), null);
        Result used = PayCalcEngine.calculate(List.of(a), in, RATES, Map.of("K", new NontaxLimit(150L, false, 80L)));
        assertThat(used.nontax()).isEqualTo(70);
        assertThat(used.taxable()).isEqualTo(30);

        Result missing = PayCalcEngine.calculate(List.of(a), in, RATES, Map.of("K", new NontaxLimit(null, true, 0)));
        assertThat(missing.taxable()).isEqualTo(100);
        assertThat(missing.warnings()).extracting(PayCalcEngine.Warning::code).containsExactly("NONTAX_LIMIT_MISSING");

        Result unlimited = PayCalcEngine.calculate(List.of(a), in, RATES, Map.of("K", new NontaxLimit(null, false, 0)));
        assertThat(unlimited.nontax()).isEqualTo(100);
    }
}
