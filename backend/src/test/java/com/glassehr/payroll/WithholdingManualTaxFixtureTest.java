package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.legalrate.LegalRateMapper;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * #561 수기 지급 원장 세액을 사람이 승인한 정답(tests/legal-fixtures/withholding-manual-income.csv)과
 * 시드(legal_rate_withholding_manual_income.sql) 값으로 검증한다.
 */
class WithholdingManualTaxFixtureTest {

    static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_withholding_manual_income.sql";
    private static final Pattern SEED_ROW = Pattern.compile(
            "insert_period\\(\\s*'([A-Z_]+)',\\s*DATE '(\\d{4}-\\d{2}-\\d{2})',\\s*(NULL|DATE '\\d{4}-\\d{2}-\\d{2}'),"
                    + "\\s*([\\d.]+),\\s*'([A-Z]+)'");

    static Path repoFile(String relative) {
        for (Path base : List.of(Path.of("../.."), Path.of(".."), Path.of("."))) {
            Path p = base.resolve(relative).normalize();
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("파일을 찾을 수 없어요: " + relative);
    }

    /** 시드 SQL 의 insert_period 행으로 조회하는 실제 LegalRateService. */
    static LegalRateService seededRates() throws IOException {
        Matcher m = SEED_ROW.matcher(Files.readString(repoFile(SEED), StandardCharsets.UTF_8));
        List<LegalRateRow> rows = new ArrayList<>();
        while (m.find()) {
            LocalDate to = m.group(3).equals("NULL") ? null : LocalDate.parse(m.group(3).substring(6, 16));
            rows.add(new LegalRateRow(m.group(1), LocalDate.parse(m.group(2)), to, new BigDecimal(m.group(4)),
                    m.group(5), "seed", null));
        }
        LegalRateMapper mapper = mock(LegalRateMapper.class);
        when(mapper.findEffective(anyString(), any())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            LocalDate asOf = inv.getArgument(1);
            return rows.stream().filter(r -> r.itemCode().equals(code) && r.isEffectiveOn(asOf)).toList();
        });
        return new LegalRateService(mapper);
    }

    /** 다른 테스트용: 시드 값으로 계산하는 실제 계산기. */
    static WithholdingManualTax seededTax() {
        try {
            return new WithholdingManualTax(seededRates());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Test
    void 정답_fixture_와_같다() throws IOException {
        WithholdingManualTax tax = new WithholdingManualTax(seededRates());
        List<String> lines = Files.readAllLines(repoFile("tests/legal-fixtures/withholding-manual-income.csv"),
                StandardCharsets.UTF_8);
        List<String> head = List.of(lines.get(0).split(","));
        assertThat(head.subList(0, 11)).containsExactly("case_id", "income_kind", "income_detail", "pay_date", "days",
                "gross", "nontax", "necessary_expense", "expected_income_tax", "expected_local_tax", "rounding_note");
        int n = 0;
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            String[] c = line.split(",", -1);
            String kind = c[1];
            long taxable = Long.parseLong(c[5]) - Long.parseLong(c[6]);
            long expense = Long.parseLong(c[7]);
            Integer days = c[4].isBlank() ? null : Integer.valueOf(c[4]);
            // fixture 의 necessary_expense 는 실제로 뺀 필요경비다. 의제 대상(일시 강연료)에 실제 경비로 같은 금액을 넣어도
            // 의제액과 큰 쪽이 같은 값이 나와야 한다.
            WithholdingManualTax.Out out = tax.compute(new WithholdingManualTax.In(kind, LocalDate.parse(c[3]),
                    taxable, days, expense, "OTHER".equals(kind)));
            assertThat(out.incomeTax()).as(c[0] + " 소득세").isEqualTo(Long.parseLong(c[8]));
            assertThat(out.localTax()).as(c[0] + " 지방소득세").isEqualTo(Long.parseLong(c[9]));
            if ("OTHER".equals(kind)) {
                assertThat(out.necessaryExpense()).as(c[0] + " 필요경비").isEqualTo(expense);
            }
            n++;
        }
        assertThat(n).isGreaterThanOrEqualTo(18);
    }

    @Test
    void 기타소득_의제_대상이면_실제_경비가_적어도_의제액을_뺀다() throws IOException {
        WithholdingManualTax tax = new WithholdingManualTax(seededRates());
        // O08 과 같은 지급: 의제 60% = 75,003원 → 기타소득금액 50,002원 × 20% → 10,000원
        var out = tax.compute(new WithholdingManualTax.In("OTHER", LocalDate.of(2026, 7, 31), 125_005, null, 0, true));
        assertThat(out).isEqualTo(new WithholdingManualTax.Out(10_000, 1_000, 75_003));
        // 의제 대상이 아니면 실제 경비(0)만 뺀다: 125,005 × 20% = 25,001 → 25,000
        var plain = tax.compute(new WithholdingManualTax.In("OTHER", LocalDate.of(2026, 7, 31), 125_005, null, 0, false));
        assertThat(plain).isEqualTo(new WithholdingManualTax.Out(25_000, 2_500, 0));
    }

    @Test
    void 사업소득_소액부징수_제외_대상_미확인이면_막는다() throws IOException {
        WithholdingManualTax tax = new WithholdingManualTax(seededRates());
        assertThatThrownBy(() -> tax.compute(new WithholdingManualTax.In("BUSINESS", LocalDate.of(2027, 3, 31),
                30_000, null, 0, false))).hasMessageContaining("소액부징수");
        assertThat(tax.compute(new WithholdingManualTax.In("BUSINESS", LocalDate.of(2027, 3, 31), 0, null, 0, false))
                .incomeTax()).isZero();
    }

    @Test
    void 기준값이_없는_지급일은_막는다() throws IOException {
        WithholdingManualTax tax = new WithholdingManualTax(seededRates());
        assertThatThrownBy(() -> tax.compute(new WithholdingManualTax.In("BUSINESS", LocalDate.of(2017, 12, 31),
                1_000_000, null, 0, false))).hasMessageContaining("법정 기준값");
    }
}
