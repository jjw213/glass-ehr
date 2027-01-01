package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.IncomeTaxCalculator.Params;
import com.glassehr.payroll.IncomeTaxCalculator.Table;
import com.glassehr.payroll.IncomeTaxCalculator.Tax;
import com.glassehr.payroll.IncomeTaxCalculator.TaxInputException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 근로소득세·지방소득세 정답 검증(#419). 정답은 tests/legal-fixtures/payroll-income-tax*.csv 만 쓴다.
 * 간이세액표·legal_rate 는 seed/legal_rate_income_tax_table.sql·legal_rate_income_tax.sql 텍스트를 읽어 만든다(DB 없이).
 * 표 버전·legal_rate 기간은 [시작일, 종료일) 이고 조회 기준일은 지급일(pay_date)이다 — 2024.2.29.·2026.2.27. 부칙
 * "시행 이후 원천징수하는 경우부터 적용"(docs/legal-rate-seed-sources.md #419 절).
 */
class IncomeTaxFixtureTest {

    private static final Path SEED_DIR = Path.of("src", "main", "resources", "db", "oracle", "seed");
    private static final Path FIXTURES = Path.of("..", "tests", "legal-fixtures");
    private static final Pattern BAND = Pattern.compile("add_band\\((\\d+), (\\d+), amounts\\(([\\d, ]+)\\)\\)");
    private static final Pattern VERSION = Pattern.compile(
            "VALUES \\(DATE '([\\d-]+)', (NULL|DATE '([\\d-]+)'),");
    private static final Pattern RATE = Pattern.compile(
            "insert_period\\('([A-Z0-9_]+)', DATE '([\\d-]+)', (NULL|DATE '([\\d-]+)'), ([\\d.]+),");

    record Band(long from, long to, long[] taxes) {
    }

    record Period(LocalDate from, LocalDate to) {
        boolean covers(LocalDate d) {
            return !d.isBefore(from) && (to == null || d.isBefore(to));
        }
    }

    record Rate(String key, Period period, BigDecimal value) {
    }

    private static final List<Band> BANDS = new ArrayList<>();
    private static final List<Period> VERSIONS = new ArrayList<>();
    private static final List<Rate> RATES = new ArrayList<>();

    static {
        try {
            String table = Files.readString(SEED_DIR.resolve("legal_rate_income_tax_table.sql"), StandardCharsets.UTF_8);
            Matcher b = BAND.matcher(table);
            while (b.find()) {
                String[] t = b.group(3).split(",\\s*");
                long[] taxes = new long[t.length];
                for (int i = 0; i < t.length; i++) {
                    taxes[i] = Long.parseLong(t[i].trim());
                }
                BANDS.add(new Band(Long.parseLong(b.group(1)), Long.parseLong(b.group(2)), taxes));
            }
            Matcher v = VERSION.matcher(table);
            while (v.find()) {
                VERSIONS.add(new Period(LocalDate.parse(v.group(1)), v.group(3) == null ? null : LocalDate.parse(v.group(3))));
            }
            // 외국인근로자 단일세율(#570) 기준값도 같은 조회로 쓴다.
            String rates = Files.readString(SEED_DIR.resolve("legal_rate_income_tax.sql"), StandardCharsets.UTF_8)
                    + Files.readString(SEED_DIR.resolve("legal_rate_income_tax_foreign_flat.sql"), StandardCharsets.UTF_8);
            Matcher r = RATE.matcher(rates);
            while (r.find()) {
                RATES.add(new Rate(r.group(1), new Period(LocalDate.parse(r.group(2)),
                        r.group(4) == null ? null : LocalDate.parse(r.group(4))), new BigDecimal(r.group(5))));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 지급일에 유효한 표 버전(정확히 하나). 시드의 두 버전은 같은 세액 행을 넣으므로 버전 확인 뒤 같은 BANDS 를 쓴다. */
    static Table table(LocalDate payDate) {
        assertThat(VERSIONS.stream().filter(p -> p.covers(payDate)).count()).as("표 버전 " + payDate).isEqualTo(1);
        return new Table() {
            @Override
            public Optional<Long> tax(BigDecimal income, int family) {
                return BANDS.stream().filter(x -> income.compareTo(BigDecimal.valueOf(x.from())) >= 0
                        && income.compareTo(BigDecimal.valueOf(x.to())) < 0).findFirst()
                        .map(x -> x.taxes()[family - 1]);
            }

            @Override
            public int maxFamily() {
                return BANDS.get(0).taxes().length;
            }
        };
    }

    static Params params(LocalDate payDate) {
        return IncomeTaxCalculator.params(key -> rate(key, payDate), ratioKeys());
    }

    /** 시드 legal_rate 값(기준일에 유효한 행, 겹치면 실패). 서비스 테스트의 LegalRateService 목도 이 값을 쓴다. */
    static Optional<BigDecimal> rate(String key, LocalDate asOf) {
        List<Rate> hit = RATES.stream().filter(x -> x.key().equals(key) && x.period().covers(asOf)).toList();
        assertThat(hit.size()).as(key + " @ " + asOf).isLessThanOrEqualTo(1);
        return hit.stream().findFirst().map(Rate::value);
    }

    static List<String> ratioKeys() {
        return RATES.stream().map(Rate::key).filter(k -> k.startsWith(IncomeTaxCalculator.RATIO_KEY_PREFIX))
                .distinct().toList();
    }

    static Stream<Arguments> monthlyCases() throws IOException {
        return rows("payroll-income-tax.csv",
                "pay_date,taxable_monthly_won,family_count,child_count,withholding_ratio_pct,"
                        + "expected_income_tax_won,expected_local_tax_won,출처,검증일")
                .map(c -> Arguments.of(LocalDate.parse(c.get(0)), Long.parseLong(c.get(1)), Integer.parseInt(c.get(2)),
                        Integer.parseInt(c.get(3)), Integer.parseInt(c.get(4)), Long.parseLong(c.get(5)),
                        Long.parseLong(c.get(6))));
    }

    @ParameterizedTest(name = "{0} 월 {1}원 가족 {2} 자녀 {3} 비율 {4}% → 소득세 {5}, 지방 {6}")
    @MethodSource("monthlyCases")
    void 매월분_소득세와_지방소득세가_정답과_같다(LocalDate payDate, long taxable, int family, int children, int ratio,
            long expectedIncome, long expectedLocal) {
        Tax t = IncomeTaxCalculator.monthly(table(payDate), params(payDate), BigDecimal.valueOf(taxable), family,
                children, ratio);
        assertThat(t.incomeTax()).isEqualTo(expectedIncome);
        assertThat(t.localTax()).isEqualTo(expectedLocal);
    }

    static Stream<Arguments> bonusCases() throws IOException {
        return rows("payroll-income-tax-bonus.csv",
                "pay_date,bonus_won,regular_taxable_monthly_won,bonus_period_months,family_count,"
                        + "expected_income_tax_won,출처,검증일")
                .map(c -> Arguments.of(LocalDate.parse(c.get(0)), Long.parseLong(c.get(1)), Long.parseLong(c.get(2)),
                        Integer.parseInt(c.get(3)), Integer.parseInt(c.get(4)), Long.parseLong(c.get(5)), c.get(6)));
    }

    /**
     * 출처 첫 구절로 방식을 고른다(docs/legal-rate-seed-sources.md '상여 fixture 해석'). 기간 말 지급 행은 매월 정기 급여
     * 세액만큼 기간 매월 기납부했다는 전제(같은 표로 구한 정기 급여 세액 × 기간 월수)다.
     */
    @ParameterizedTest(name = "{0} 상여 {1}원 정기 {2}원 기간 {3}개월 → {5}")
    @MethodSource("bonusCases")
    void 상여가_있는_달의_소득세가_정답과_같다(LocalDate payDate, long bonus, long regular, int months, int family,
            long expected, String source) {
        Table table = table(payDate);
        Params p = params(payDate);
        Tax t;
        if (source.startsWith("기간 말 지급")) {
            long monthlyRegular = IncomeTaxCalculator.monthly(table, p, BigDecimal.valueOf(regular), family, 0, null)
                    .incomeTax();
            t = IncomeTaxCalculator.bonusAtPeriodEnd(table, p, bonus, regular * months, months,
                    monthlyRegular * months, family, 0, null);
        } else {
            assertThat(source).startsWith("사전확정 월별 선택");
            t = IncomeTaxCalculator.bonusMonthlySpread(table, p, bonus, regular, months, family, 0, null);
        }
        assertThat(t.incomeTax()).isEqualTo(expected);
    }

    @Test
    void 가족_수가_표_열_밖이거나_선택지에_없는_비율이면_계산하지_않는다() {
        LocalDate d = LocalDate.parse("2026-03-31");
        assertThatThrownBy(() -> IncomeTaxCalculator.monthly(table(d), params(d), BigDecimal.valueOf(3_000_000), 0, 0,
                null)).isInstanceOf(TaxInputException.class).extracting("code").isEqualTo("TAX_FAMILY_OUT_OF_RANGE");
        int over = table(d).maxFamily() + 1;
        assertThatThrownBy(() -> IncomeTaxCalculator.monthly(table(d), params(d), BigDecimal.valueOf(3_000_000), over,
                0, null)).isInstanceOf(TaxInputException.class).extracting("code").isEqualTo("TAX_FAMILY_OUT_OF_RANGE");
        assertThatThrownBy(() -> IncomeTaxCalculator.monthly(table(d), params(d), BigDecimal.valueOf(3_000_000), 1, 0,
                90)).isInstanceOf(TaxInputException.class).extracting("code").isEqualTo("TAX_RATIO_INVALID");
        BigDecimal belowTable = BigDecimal.valueOf(BANDS.get(0).from() - 1);
        assertThatThrownBy(() -> IncomeTaxCalculator.monthly(table(d), params(d), belowTable, 1, 0, null))
                .isInstanceOf(TaxInputException.class).extracting("code").isEqualTo("TAX_TABLE_NO_ROW");
        // 별표 2 제3호: 공제 자녀는 공제대상가족 중 자녀 — 자녀 수가 가족 수보다 많으면 계산하지 않는다.
        assertThatThrownBy(() -> IncomeTaxCalculator.monthly(table(d), params(d), BigDecimal.valueOf(3_000_000), 1, 3,
                null)).isInstanceOf(TaxInputException.class).extracting("code").isEqualTo("TAX_CHILD_EXCEEDS_FAMILY");
    }

    @Test
    void 비율을_신청하지_않으면_간이세액표_세액에_비율을_곱하지_않는다() {
        // 시행령 제194조제1항 본문: 미신청이면 표 세액 그대로 — 선택지 100% 를 신청한 것과 결과가 같아야 한다.
        LocalDate d = LocalDate.parse("2026-03-31");
        Tax none = IncomeTaxCalculator.monthly(table(d), params(d), BigDecimal.valueOf(3_000_000), 1, 0, null);
        Tax hundred = IncomeTaxCalculator.monthly(table(d), params(d), BigDecimal.valueOf(3_000_000), 1, 0, 100);
        assertThat(none.incomeTax()).isEqualTo(hundred.incomeTax());
        assertThat(none.basis()).doesNotContain("×");
    }

    @Test
    void 기준값이_없는_날이면_계산하지_않는다() {
        LocalDate before = LocalDate.parse("2024-02-29");
        assertThatThrownBy(() -> params(before)).isInstanceOf(TaxInputException.class)
                .extracting("code").isEqualTo("TAX_RATE_MISSING");
    }

    // ---- CSV ----

    private static Stream<List<String>> rows(String file, String header) throws IOException {
        List<String> lines = Files.readAllLines(FIXTURES.resolve(file), StandardCharsets.UTF_8).stream()
                .filter(l -> !l.isBlank()).toList();
        assertThat(lines.get(0).replace("﻿", "")).isEqualTo(header);
        return lines.stream().skip(1).map(IncomeTaxFixtureTest::split);
    }

    private static List<String> split(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                quoted = !quoted;
            } else if (c == ',' && !quoted) {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }
}
