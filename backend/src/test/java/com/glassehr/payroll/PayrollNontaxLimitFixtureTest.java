package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayItemService.NontaxLimit;
import com.glassehr.payroll.PayItemStore.NontaxKind;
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
 * 근로소득 비과세 한도 조회(#297)를 tests/legal-fixtures/payroll-nontax-limit.csv 정답(Codex 법령 데이터 PR #409, 사람
 * 승인)으로 검증한다. 근거: 소득세법 제12조 제3호(자목 자가운전보조금·아목 학자금·더목 생산직 연장근로수당·러목 식사대·
 * 머목 출산·보육수당), 같은 법 시행령 제11조·제12조·제17조, 각 개정 부칙(fixture 출처 열).
 *
 * <p>비과세 종류 사전(payroll_nontax_kind)과 한도 legal_rate 는 seed/legal_rate_payroll_nontax.sql 을 읽어
 * {@link PayItemStore}·{@link LegalRateService} 조회 결과로 넣고, 실제 {@link PayItemService#nontaxLimit} 로 조회한다.
 * 시드 값이 바뀌면 이 테스트도 그 값으로 돈다(기간은 시작일 포함·종료일 제외).
 */
class PayrollNontaxLimitFixtureTest {

    private static final String FIXTURE = "tests/legal-fixtures/payroll-nontax-limit.csv";
    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_payroll_nontax.sql";
    private static final List<String> HEADER =
            List.of("kind_code", "as_of", "limit_period", "expected_limit_won", "출처", "검증일");
    private static final Pattern KIND_ROW = Pattern.compile(
            "INSERT INTO payroll_nontax_kind \\(kind_code, kind_name, legal_basis, limit_item_code, limit_period, sort_order\\)"
                    + "\\s*VALUES \\('([A-Z_]+)',\\s*'([^']*)',\\s*'([^']*)',\\s*(NULL|'[A-Z_]+'),\\s*(NULL|'[A-Z]+'),\\s*(\\d+)\\)");
    private static final Pattern RATE_ROW = Pattern.compile(
            "insert_period\\(\\s*'([A-Z_]+)',\\s*DATE '(\\d{4}-\\d{2}-\\d{2})',\\s*(NULL|DATE '\\d{4}-\\d{2}-\\d{2}'),"
                    + "\\s*(\\d+),\\s*'([A-Z]+)'");

    /** Maven은 backend/에서, IDE는 저장소 루트에서 돌 수 있어 둘 다 찾는다. */
    private static Path repoFile(String relative) {
        for (Path base : List.of(Path.of(".."), Path.of("."))) {
            Path p = base.resolve(relative).normalize();
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("파일을 찾을 수 없어요: " + relative);
    }

    private static String seed() throws IOException {
        return Files.readString(repoFile(SEED), StandardCharsets.UTF_8);
    }

    private static String unquote(String sqlValue) {
        return sqlValue.equals("NULL") ? null : sqlValue.substring(1, sqlValue.length() - 1);
    }

    private static List<NontaxKind> seedKinds() throws IOException {
        Matcher m = KIND_ROW.matcher(seed());
        List<NontaxKind> kinds = new ArrayList<>();
        while (m.find()) {
            kinds.add(new NontaxKind(m.group(1), m.group(2), m.group(3), unquote(m.group(4)), unquote(m.group(5))));
        }
        return kinds;
    }

    private static List<LegalRateRow> seedRates() throws IOException {
        Matcher m = RATE_ROW.matcher(seed());
        List<LegalRateRow> rows = new ArrayList<>();
        while (m.find()) {
            LocalDate to = m.group(3).equals("NULL") ? null : LocalDate.parse(m.group(3).substring(6, 16));
            rows.add(new LegalRateRow(m.group(1), LocalDate.parse(m.group(2)), to, new BigDecimal(m.group(4)),
                    m.group(5), "seed", null));
        }
        return rows;
    }

    /** 시드로 채운 종류 사전·legal_rate(effective_from ≤ 기준일 < effective_to, 정확히 한 행)를 쓰는 실제 서비스. */
    private static PayItemService seededService() throws IOException {
        List<NontaxKind> kinds = seedKinds();
        List<LegalRateRow> rates = seedRates();
        PayItemStore store = mock(PayItemStore.class);
        when(store.nontaxKinds()).thenReturn(kinds);
        when(store.nontaxKind(anyString())).thenAnswer(inv -> kinds.stream()
                .filter(k -> k.kindCode().equals(inv.getArgument(0))).findFirst());
        LegalRateService legalRates = mock(LegalRateService.class);
        when(legalRates.getEffective(anyString(), any(LocalDate.class))).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            LocalDate asOf = inv.getArgument(1);
            List<LegalRateRow> hits = rates.stream()
                    .filter(r -> r.itemCode().equals(code) && !r.effectiveFrom().isAfter(asOf)
                            && (r.effectiveTo() == null || asOf.isBefore(r.effectiveTo())))
                    .toList();
            assertThat(hits).as("%s %s 의 legal_rate 행", code, asOf).hasSize(1);
            return hits.get(0);
        });
        return new PayItemService(store, legalRates);
    }

    /** 따옴표 안 쉼표를 지키는 CSV 한 줄 분리. */
    private static List<String> splitCsv(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    quoted = !quoted;
                }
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

    private static List<List<String>> fixtureRows() throws IOException {
        List<String> lines = Files.readAllLines(repoFile(FIXTURE), StandardCharsets.UTF_8).stream()
                .filter(l -> !l.isBlank()).toList();
        assertThat(splitCsv(lines.get(0).replace("﻿", ""))).containsExactlyElementsOf(HEADER);
        return lines.subList(1, lines.size()).stream().map(PayrollNontaxLimitFixtureTest::splitCsv).toList();
    }

    static Stream<Arguments> cases() throws IOException {
        return fixtureRows().stream().map(c -> Arguments.of(c.get(0), LocalDate.parse(c.get(1)),
                c.get(2).isBlank() ? null : c.get(2), c.get(3).isBlank() ? null : Long.valueOf(c.get(3)), c.get(4)));
    }

    @ParameterizedTest(name = "{0} {1} → {3}")
    @MethodSource("cases")
    void 비과세_한도_조회는_fixture_정답과_같다(String kindCode, LocalDate asOf, String limitPeriod, Long expectedWon,
            String source) throws IOException {
        assertThat(source).as("출처").isNotBlank();
        NontaxLimit limit = seededService().nontaxLimit(kindCode, asOf);
        assertThat(limit.kindCode()).isEqualTo(kindCode);
        assertThat(limit.limitPeriod()).isEqualTo(limitPeriod);
        assertThat(limit.limitWon()).isEqualTo(expectedWon);
        assertThat(limit.limitMissing()).isFalse();
    }

    @Test
    void fixture_는_시행일_전날_당일_윤년_2월_29일_월말_한도없는_종류를_담는다() throws IOException {
        List<List<String>> rows = fixtureRows();
        // 식사대 한도 개정(법률 제18975호, 2023-01-01 시행) 전날·당일
        assertThat(rows).anyMatch(r -> r.get(0).equals("MEAL") && r.get(1).equals("2022-12-31"));
        assertThat(rows).anyMatch(r -> r.get(0).equals("MEAL") && r.get(1).equals("2023-01-01"));
        assertThat(rows).anyMatch(r -> r.get(1).equals("2024-02-29"));
        assertThat(rows).anyMatch(r -> r.get(1).endsWith("-11-30"));
        assertThat(rows).anyMatch(r -> r.get(3).isBlank());
    }

    @Test
    void 시드의_모든_비과세_종류가_조회되고_한도_행은_원_단위다() throws IOException {
        List<NontaxKind> kinds = seedKinds();
        assertThat(kinds).extracting(NontaxKind::kindCode)
                .contains("MEAL", "CAR_ALLOWANCE", "CHILDCARE", "PRODUCTION_OVERTIME", "SELF_TUITION");
        assertThat(seedRates()).isNotEmpty().allMatch(r -> r.unit().equals("WON"));
        // 한도 항목이 있는 종류는 기간(MONTH/YEAR)도 있고, 없는 종류는 둘 다 없다.
        assertThat(kinds).allMatch(k -> (k.limitItemCode() == null) == (k.limitPeriod() == null));
        List<NontaxLimit> today = seededService().nontaxKinds(LocalDate.of(2026, 11, 30));
        assertThat(today).hasSize(kinds.size()).noneMatch(NontaxLimit::limitMissing);
        Optional<NontaxLimit> tuition = today.stream().filter(l -> l.kindCode().equals("SELF_TUITION")).findFirst();
        assertThat(tuition).get().extracting(NontaxLimit::limitWon).isNull();
    }
}
