package com.glassehr.payroll;

import com.glassehr.payroll.PayCalcEngine.CalcMethod;
import com.glassehr.payroll.PayCalcEngine.EmpInput;
import com.glassehr.payroll.PayCalcEngine.Item;
import com.glassehr.payroll.PayCalcEngine.Ledger;
import com.glassehr.payroll.PayCalcEngine.Premium;
import com.glassehr.payroll.PayCalcEngine.Proration;
import com.glassehr.payroll.PayCalcEngine.Rates;
import com.glassehr.payroll.PayCalcEngine.Result;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 가산수당 금액 정답(#417): tests/legal-fixtures/payroll-overtime-premium.csv.
 * 근로기준법 제56조 제1항(연장)·제2항 제1호·제2호(휴일 8시간 이내·초과)·제3항(야간), 제11조·시행령 제7조 별표 1(규모),
 * 시행령 제6조 제2항 제4호(월급 → 시간급 = 월 통상임금 ÷ 월 기준시간).
 * 가산율은 fixture 의 지급배율 열을 입력으로 쓰고(규모 미적용이면 야간 배율 0 → 가산 미적용), 그 배율이 현행 legal_rate 시드·
 * 규모 판정과 같은지는 {@link PayCalcRatesTest} 가 따로 본다.
 */
class PayPremiumFixtureTest {

    private static final Path FIXTURE = Path.of("..", "tests", "legal-fixtures", "payroll-overtime-premium.csv");

    static Stream<Arguments> cases() throws IOException {
        List<Arguments> out = new ArrayList<>();
        List<String> lines = Files.readAllLines(FIXTURE, StandardCharsets.UTF_8);
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            // 출처 열은 따옴표 안에 쉼표가 없지만 앞 15열만 쓰므로 단순 분리로 충분하다.
            String[] c = line.split(",", 16);
            out.add(Arguments.of(c[0], c));
        }
        return out.stream();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void 가산수당_fixture(String caseId, String[] c) {
        long monthly = Long.parseLong(c[3]);
        long stdMinutes = Long.parseLong(c[4]);
        String[] pct = c[13].split("\\|");
        BigDecimal ot = new BigDecimal(pct[0]);
        BigDecimal night = new BigDecimal(pct[1]);
        BigDecimal hol = new BigDecimal(pct[2]);
        BigDecimal holEx = new BigDecimal(pct[3]);
        boolean applies = night.signum() > 0;
        Rates rates = new Rates(ot.subtract(BigDecimal.valueOf(100)), night, hol.subtract(BigDecimal.valueOf(100)),
                holEx.subtract(BigDecimal.valueOf(100)), applies);

        List<Item> items = List.of(
                new Item("BASE", "기본급", CalcMethod.WAGE, null, null, true, "TAXABLE", null, true),
                premium("OT", Premium.OVERTIME),
                premium("NIGHT", Premium.NIGHT),
                premium("HOL", Premium.HOLIDAY),
                premium("HOL_EX", Premium.HOLIDAY_EXCESS));
        Map<String, List<Ledger>> ledger = Map.of(
                PayrollInputItem.OVERTIME_MIN.name(), List.of(new Ledger(1, null, Long.parseLong(c[5]))),
                PayrollInputItem.NIGHT_MIN.name(), List.of(new Ledger(2, null, Long.parseLong(c[6]))),
                PayrollInputItem.HOLIDAY_MIN.name(), List.of(new Ledger(3, null, Long.parseLong(c[7]))),
                PayrollInputItem.HOLIDAY_EXCESS_MIN.name(), List.of(new Ledger(4, null, Long.parseLong(c[8]))));
        EmpInput emp = new EmpInput(1L, monthly, "월급", Map.of(), ledger, Proration.full(30), stdMinutes);

        Result r = PayCalcEngine.calculate(items, emp, rates, Map.of());

        assertThat(r.warnings()).isEmpty();
        assertThat(amount(r, "OT")).as("연장").isEqualTo(Long.parseLong(c[9]));
        assertThat(amount(r, "NIGHT")).as("야간").isEqualTo(Long.parseLong(c[10]));
        assertThat(amount(r, "HOL")).as("휴일").isEqualTo(Long.parseLong(c[11]));
        assertThat(amount(r, "HOL_EX")).as("휴일초과").isEqualTo(Long.parseLong(c[12]));
    }

    private static Item premium(String code, Premium p) {
        return new Item(code, code, CalcMethod.PREMIUM, null, p, false, "TAXABLE", null, false);
    }

    private static long amount(Result r, String code) {
        return r.lines().stream().filter(l -> l.code().equals(code)).findFirst().orElseThrow().amount();
    }
}
