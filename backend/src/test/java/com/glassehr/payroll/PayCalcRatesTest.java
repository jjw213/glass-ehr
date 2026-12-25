package com.glassehr.payroll;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 가산수당 fixture(tests/legal-fixtures/payroll-overtime-premium.csv)의 지급배율이 현행 legal_rate 시드
 * (seed/legal_rate_hr_current.sql, 근로기준법 제56조)와 규모 시드(seed/legal_rate_scope.sql OVERTIME_PREMIUM, 제11조·시행령 제7조
 * 별표 1)로 {@link PayCalcService#rates} 가 만드는 배율과 같은지 본다. 시드가 없는 날짜(2018-03-19, 법률 제15513호 시행 전)는
 * 값을 지어내지 않고 계산에서 경고로 남기므로, 그 날짜에 시드 행이 없다는 것만 확인한다.
 */
class PayCalcRatesTest {

    private static final Path SEED_DIR = Path.of("src", "main", "resources", "db", "oracle", "seed");
    private static final Path FIXTURE = Path.of("..", "tests", "legal-fixtures", "payroll-overtime-premium.csv");
    private static final Pattern RATE = Pattern.compile(
            "insert_period\\('(\\w+)', DATE '(\\d{4}-\\d{2}-\\d{2})', (NULL|DATE '\\d{4}-\\d{2}-\\d{2}'), ([0-9.]+),");
    private static final Pattern SCOPE = Pattern.compile(
            "VALUES \\('OVERTIME_PREMIUM', DATE '(\\d{4}-\\d{2}-\\d{2})', NULL, (\\d+),");

    private record Period(LocalDate from, BigDecimal value) {
    }

    @Test
    void fixture_배율은_시드_가산율과_규모로_만든_배율과_같다() throws IOException {
        Map<String, Period> seed = seedRates();
        String scopeSql = Files.readString(SEED_DIR.resolve("legal_rate_scope.sql"), StandardCharsets.UTF_8);
        Matcher sm = SCOPE.matcher(scopeSql);
        assertThat(sm.find()).as("OVERTIME_PREMIUM 규모 시드").isTrue();
        LocalDate scopeFrom = LocalDate.parse(sm.group(1));
        int minHeadcount = Integer.parseInt(sm.group(2));

        List<String> lines = Files.readAllLines(FIXTURE, StandardCharsets.UTF_8);
        int checked = 0;
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            String[] c = line.split(",", 16);
            LocalDate day = LocalDate.parse(c[1]);
            boolean covered = seed.values().stream().allMatch(p -> !day.isBefore(p.from()));
            if (!covered) {
                // 시행 전 날짜: 시드 행이 없어 계산은 RATE_MISSING 경고로 남는다(값을 지어내지 않음).
                assertThat(day).isBefore(LocalDate.of(2018, 3, 20));
                continue;
            }
            boolean applies = !day.isBefore(scopeFrom) && Integer.parseInt(c[2]) >= minHeadcount;
            PayCalcEngine.Rates r = PayCalcService.rates(seed.get("OVERTIME_PREMIUM_RATE").value(),
                    seed.get("NIGHT_PREMIUM_RATE").value(), seed.get("HOLIDAY_PREMIUM_RATE").value(),
                    seed.get("HOLIDAY_EXCESS_PREMIUM_RATE").value(), applies);
            String expected = pct(100, r.pct(PayCalcEngine.Premium.OVERTIME)) + "|"
                    + pct(0, r.pct(PayCalcEngine.Premium.NIGHT)) + "|"
                    + pct(100, r.pct(PayCalcEngine.Premium.HOLIDAY)) + "|"
                    + pct(100, r.pct(PayCalcEngine.Premium.HOLIDAY_EXCESS));
            assertThat(expected).as(c[0]).isEqualTo(c[13]);
            checked++;
        }
        assertThat(checked).isGreaterThanOrEqualTo(8);
    }

    private static String pct(int base, BigDecimal add) {
        return BigDecimal.valueOf(base).add(add).stripTrailingZeros().toPlainString();
    }

    private static Map<String, Period> seedRates() throws IOException {
        String sql = Files.readString(SEED_DIR.resolve("legal_rate_hr_current.sql"), StandardCharsets.UTF_8);
        Matcher m = RATE.matcher(sql);
        Map<String, Period> out = new java.util.HashMap<>();
        while (m.find()) {
            String key = m.group(1);
            if (key.endsWith("_PREMIUM_RATE") && "NULL".equals(m.group(3))) {
                out.put(key, new Period(LocalDate.parse(m.group(2)), new BigDecimal(m.group(4))));
            }
        }
        assertThat(out).containsOnlyKeys("OVERTIME_PREMIUM_RATE", "NIGHT_PREMIUM_RATE", "HOLIDAY_PREMIUM_RATE",
                "HOLIDAY_EXCESS_PREMIUM_RATE");
        return out;
    }
}
