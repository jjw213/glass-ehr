package com.glassehr.legalrate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 규모별 법령 적용 판정(근로기준법 제11조·시행령 제7조 별표 1, 법률 제15513호·제12326호 부칙의 규모별 시행일)을
 * tests/legal-fixtures/legal-scope.csv 정답(Codex 법령 데이터 PR #188, 사람 승인)으로 검증한다.
 * 기준은 seed/legal_rate_scope.sql 의 INSERT 행을 읽어 적용일 조회를 흉내 낸다.
 */
class LegalScopeFixtureTest {

    private static final String FIXTURE = "tests/legal-fixtures/legal-scope.csv";
    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_scope.sql";
    private static final Pattern SEED_ROW = Pattern.compile(
            "VALUES \\('([A-Z_]+)', DATE '(\\d{4}-\\d{2}-\\d{2})', (NULL|DATE '(\\d{4}-\\d{2}-\\d{2})'), (\\d+), "
                    + "'([^']+)', '([^']+)'");
    private static final String ENTER = "C001";

    private static Path repoFile(String relative) {
        for (Path base : List.of(Path.of(".."), Path.of("."))) {
            Path p = base.resolve(relative).normalize();
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("파일을 찾을 수 없어요: " + relative);
    }

    private static List<LegalScopeRow> seedRows() throws IOException {
        List<LegalScopeRow> rows = new ArrayList<>();
        Matcher m = SEED_ROW.matcher(Files.readString(repoFile(SEED), StandardCharsets.UTF_8));
        while (m.find()) {
            rows.add(new LegalScopeRow(m.group(1), LocalDate.parse(m.group(2)),
                    m.group(4) == null ? null : LocalDate.parse(m.group(4)), Integer.parseInt(m.group(5)),
                    m.group(6), m.group(7), "seed", "seed"));
        }
        return rows;
    }

    /** 시드 행을 그대로 돌려주는 매퍼. 기간 판정은 서비스가 한다(LegalScope 는 반개구간을 다시 확인). */
    private static LegalScopeMapper seededMapper(List<LegalScopeRow> rows) {
        return new LegalScopeMapper() {
            @Override
            public List<LegalScopeRow> findEffective(String scopeKey, LocalDate asOfDate) {
                return rows.stream().filter(r -> r.scopeKey().equals(scopeKey) && r.isEffectiveOn(asOfDate)).toList();
            }

            @Override
            public LocalDate findFirstEffectiveFrom(String scopeKey) {
                return rows.stream().filter(r -> r.scopeKey().equals(scopeKey)).map(LegalScopeRow::effectiveFrom)
                        .min(LocalDate::compareTo).orElse(null);
            }
        };
    }

    private static List<String> parseCsvLine(String line) {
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
        List<String> lines = Files.readAllLines(repoFile(FIXTURE), StandardCharsets.UTF_8);
        List<String> header = parseCsvLine(lines.get(0).replace("﻿", ""));
        int key = header.indexOf("조항키");
        int date = header.indexOf("기준일");
        int count = header.indexOf("상시근로자수");
        int expected = header.indexOf("기대적용여부(Y/N)");
        assertThat(List.of(key, date, count, expected)).doesNotContain(-1);
        return lines.stream().skip(1).filter(l -> !l.isBlank()).map(LegalScopeFixtureTest::parseCsvLine)
                .map(v -> List.of(v.get(key), v.get(date), v.get(count), v.get(expected))).toList();
    }

    static Stream<Arguments> cases() throws IOException {
        return fixtureRows().stream().map(v -> Arguments.of(v.get(0), v.get(1), Integer.parseInt(v.get(2)), v.get(3)));
    }

    @ParameterizedTest(name = "{0} {1} {2}명 → {3}")
    @MethodSource("cases")
    void 정답과_같게_판정한다(String key, String date, int headcount, String expected) throws IOException {
        EnterSettingService settings = mock(EnterSettingService.class);
        when(settings.value(eq(ENTER), eq(EnterSettingKey.WORKPLACE_REGULAR_HEADCOUNT), any())).thenReturn(headcount);
        LegalScope scope = new LegalScope(seededMapper(seedRows()), settings);

        boolean applies = scope.applies(LegalScopeKey.valueOf(key), ENTER, LocalDate.parse(date));

        assertThat(applies).as("%s %s %d명", key, date, headcount).isEqualTo("Y".equals(expected));
    }

    @Test
    void 시드와_정답이_조항_키_7개를_모두_덮는다() throws IOException {
        Set<String> all = Arrays.stream(LegalScopeKey.values()).map(Enum::name).collect(Collectors.toSet());
        assertThat(seedRows().stream().map(LegalScopeRow::scopeKey).collect(Collectors.toSet())).isEqualTo(all);
        assertThat(fixtureRows().stream().map(v -> v.get(0)).collect(Collectors.toSet())).isEqualTo(all);
    }

    @Test
    void 시드는_키마다_기간이_겹치지_않고_빈_기간이_없다() throws IOException {
        List<LegalScopeRow> rows = seedRows();
        for (LegalScopeKey key : LegalScopeKey.values()) {
            List<LegalScopeRow> byKey = rows.stream().filter(r -> r.scopeKey().equals(key.name()))
                    .sorted((a, b) -> a.effectiveFrom().compareTo(b.effectiveFrom())).toList();
            for (int i = 0; i < byKey.size() - 1; i++) {
                assertThat(byKey.get(i).effectiveTo()).as(key.name()).isEqualTo(byKey.get(i + 1).effectiveFrom());
            }
            assertThat(byKey.get(byKey.size() - 1).effectiveTo()).as(key.name() + " 현행 행").isNull();
            assertThat(byKey).allSatisfy(r -> assertThat(r.minHeadcount()).isPositive());
        }
    }
}
