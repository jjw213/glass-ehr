package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalRateMapper;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalRateUnit;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 2026 귀속 연말정산 기준판 조회(#562)를 사람이 승인한 정답(PR #578)
 * tests/legal-fixtures/payroll/year_end_2026_rates.csv·year_end_2026_cases.csv 로 검증한다.
 * 기준값은 seed/legal_rate_year_end_2026.sql 을 읽어 실제 {@link LegalRateService} 조회 경로로 넣는다.
 * 2026년에는 윤일이 없어 윤년 경계는 fixture 의 2028-02-29 행(2026 판을 쓰지 않음)으로 본다.
 */
class YearEndSettlementRatesFixtureTest {

    private static final String RATES = "tests/legal-fixtures/payroll/year_end_2026_rates.csv";
    private static final String CASES = "tests/legal-fixtures/payroll/year_end_2026_cases.csv";
    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_year_end_2026.sql";
    private static final Pattern SEED_ROW = Pattern.compile(
            "insert_period\\(\\s*'([A-Z0-9_]+)',\\s*DATE '(\\d{4}-\\d{2}-\\d{2})',\\s*(NULL|DATE '\\d{4}-\\d{2}-\\d{2}'),"
                    + "\\s*(-?[\\d.]+),\\s*'([A-Z]+)'");

    private static List<LegalRateRow> seed;
    private static LegalRateService legalRates;
    private static YearEndSettlementRates rates;

    @BeforeAll
    static void load() throws IOException {
        String sql = Files.readString(repoFile(SEED), StandardCharsets.UTF_8);
        seed = new ArrayList<>();
        Matcher m = SEED_ROW.matcher(sql);
        while (m.find()) {
            LocalDate to = m.group(3).equals("NULL") ? null : LocalDate.parse(m.group(3).substring(6, 16));
            seed.add(new LegalRateRow(m.group(1), LocalDate.parse(m.group(2)), to, new BigDecimal(m.group(4)),
                    m.group(5), "seed", null));
        }
        // 정규식이 놓친 행이 있으면 조회 테스트가 거짓 통과하므로 insert_period 호출 수와 맞춘다.
        assertThat(seed).hasSize(Pattern.compile("legal_rate_api\\.insert_period\\(").matcher(sql).results().toList().size());

        LegalRateMapper mapper = mock(LegalRateMapper.class);
        when(mapper.findEffective(anyString(), any())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            LocalDate asOf = inv.getArgument(1);
            return seed.stream().filter(r -> r.itemCode().equals(code) && r.isEffectiveOn(asOf)).toList();
        });
        legalRates = new LegalRateService(mapper);
        rates = new YearEndSettlementRates(legalRates);
    }

    static Stream<Arguments> rateRows() throws IOException {
        List<List<String>> rows = readCsv(RATES);
        assertThat(rows.get(0)).containsExactly("항목코드", "기준일", "기대값", "단위", "출처", "검증일");
        return rows.stream().skip(1).map(c -> Arguments.of(c.get(0) + "@" + c.get(1), c));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rateRows")
    void 기준일_조회값이_fixture와_같다(String name, List<String> c) {
        String code = c.get(0);
        LocalDate asOf = LocalDate.parse(c.get(1));
        assertThat(c.get(4)).as(name + " 출처").isNotBlank();
        assertThat(c.get(5)).as(name + " 검증일").matches("\\d{4}-\\d{2}-\\d{2}");

        Optional<LegalRateRow> row = legalRates.findEffective(code, asOf);
        if (c.get(2).isEmpty()) {
            // 기간 밖(2027-01-01 이후, 2028-02-29 윤일 포함)에는 2026 판을 쓰지 않는다.
            assertThat(row).as(name).isEmpty();
            return;
        }
        assertThat(row).as(name).isPresent();
        assertThat(row.get().rateValue()).as(name).isEqualByComparingTo(new BigDecimal(c.get(2)));
        assertThat(row.get().unit()).as(name).isEqualTo(c.get(3));

        // 귀속연도 기준판 조회(과세기간 종료일)도 같은 값을 준다.
        int year = asOf.getYear();
        BigDecimal expected = new BigDecimal(c.get(2));
        switch (c.get(3)) {
            case LegalRateUnit.WON -> assertThat(rates.won(code, year)).as(name).isEqualTo(expected.longValueExact());
            case LegalRateUnit.PERCENT -> assertThat(rates.percent(code, year)).as(name).isEqualByComparingTo(expected);
            case LegalRateUnit.COUNT -> assertThat(rates.count(code, year)).as(name).isEqualTo(expected.intValueExact());
            default -> assertThat(rates.row(code, year).rateValue()).as(name).isEqualByComparingTo(expected);
        }
    }

    @Test
    void fixture가_시드의_모든_항목을_다룬다() throws IOException {
        Set<String> fixtureCodes = readCsv(RATES).stream().skip(1).map(c -> c.get(0)).collect(Collectors.toCollection(TreeSet::new));
        Set<String> seedCodes = seed.stream().map(LegalRateRow::itemCode).collect(Collectors.toCollection(TreeSet::new));
        assertThat(fixtureCodes).isEqualTo(seedCodes);
    }

    static Stream<Arguments> installmentRows() throws IOException {
        List<List<String>> rows = readCsv(CASES);
        List<String> head = rows.get(0);
        assertThat(head.subList(head.size() - 2, head.size())).containsExactly("출처", "검증일");
        int year = head.indexOf("귀속연도");
        int due = head.indexOf("차감징수세액");
        int target = head.indexOf("분납대상여부");
        assertThat(List.of(year, due, target)).doesNotContain(-1);
        // 절사 규칙 미확인으로 공란인 사례(2027-01-01 사람 답변: 확인된 단계까지만)는 판정하지 않는다.
        return rows.stream().skip(1)
                .filter(c -> !c.get(due).isEmpty() && !c.get(target).isEmpty())
                .map(c -> Arguments.of(c.get(0), Integer.parseInt(c.get(year)), Long.parseLong(c.get(due)),
                        switch (c.get(target)) {
                            case "Y" -> true;
                            case "N" -> false;
                            default -> throw new IllegalArgumentException("분납대상여부: " + c.get(target));
                        }));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("installmentRows")
    void 분납_대상_판정이_fixture와_같다(String name, int year, long additionalTax, boolean expected) {
        assertThat(rates.installmentEligible(year, additionalTax)).as(name).isEqualTo(expected);
    }

    @Test
    void 분납_사례에_대상과_비대상_경계가_모두_있다() throws IOException {
        List<Arguments> rows = installmentRows().toList();
        assertThat(rows).anyMatch(a -> (boolean) a.get()[3]).anyMatch(a -> !(boolean) a.get()[3]);
        assertThat(rates.installmentMaxMonths(2026)).isPositive();
    }

    @Test
    void 기준판이_없는_귀속연도는_다른_해_값을_쓰지_않고_예외() {
        assertThatThrownBy(() -> rates.won("YE_INSTALLMENT_MIN_ADDITIONAL_TAX_WON", 2027))
                .isInstanceOf(LegalRateException.class)
                .extracting(e -> ((LegalRateException) e).reason()).isEqualTo(LegalRateException.Reason.NOT_FOUND);
        assertThatThrownBy(() -> rates.count("YE_INSTALLMENT_MAX_MONTHS", 2025)).isInstanceOf(LegalRateException.class);
    }

    @Test
    void 단위가_다른_접근은_예외() {
        assertThatThrownBy(() -> rates.won("YE_INSTALLMENT_MAX_MONTHS", 2026)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> rates.count("YE_INSTALLMENT_MIN_ADDITIONAL_TAX_WON", 2026))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 기준판_조회일은_과세기간_종료일() {
        assertThat(YearEndSettlementRates.basisDate(2026)).isEqualTo(LocalDate.of(2026, 12, 31));
    }

    private static Path repoFile(String relative) {
        for (Path base : List.of(Path.of(".."), Path.of("."))) {
            Path p = base.resolve(relative).normalize();
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("파일을 찾을 수 없어요: " + relative);
    }

    /** 머리글 포함 모든 행. 따옴표 안 쉼표·겹따옴표를 허용한다. */
    private static List<List<String>> readCsv(String relative) throws IOException {
        List<List<String>> rows = new ArrayList<>();
        for (String line : Files.readAllLines(repoFile(relative), StandardCharsets.UTF_8)) {
            if (line.isBlank()) {
                continue;
            }
            String s = rows.isEmpty() && line.startsWith("﻿") ? line.substring(1) : line;
            List<String> out = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            boolean quoted = false;
            for (int i = 0; i < s.length(); i++) {
                char ch = s.charAt(i);
                if (ch == '"') {
                    if (quoted && i + 1 < s.length() && s.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        quoted = !quoted;
                    }
                } else if (ch == ',' && !quoted) {
                    out.add(cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append(ch);
                }
            }
            out.add(cur.toString());
            rows.add(out);
        }
        return rows;
    }
}
