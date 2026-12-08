package com.glassehr.headcount;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.headcount.RegularHeadcountCalculator.Basis;
import com.glassehr.headcount.RegularHeadcountCalculator.Judgement;
import com.glassehr.headcount.RegularHeadcountCalculator.Period;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 상시근로자 수 산정(근로기준법 제11조 제3항, 시행령 제7조의2)을 tests/legal-fixtures/regular-headcount-calc.csv
 * 정답(Codex 법령 데이터 PR #194, 사람 승인)으로 검증한다. 산정 기간 개월 수·미달 일수 비율은 seed/legal_rate_scope.sql 값을 쓴다.
 * 제2항 예외는 "법 적용 기준"(근로기준법 제11조의 적용 하한 = legal_scope 의 근로기준법 조항 하한 중 가장 작은 값)에만 쓴다.
 */
class RegularHeadcountCalculatorFixtureTest {

    private static final String FIXTURE = "tests/legal-fixtures/regular-headcount-calc.csv";
    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_scope.sql";
    private static final Pattern RATE = Pattern.compile(
            "insert_period\\('([A-Z_]+)', DATE '\\d{4}-\\d{2}-\\d{2}', NULL, ([0-9.]+), '([A-Z]+)'");
    private static final Pattern SCOPE = Pattern.compile(
            "VALUES \\('[A-Z_]+', DATE '\\d{4}-\\d{2}-\\d{2}', (?:NULL|DATE '\\d{4}-\\d{2}-\\d{2}'), (\\d+), '([^']+)'");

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

    private static BigDecimal seedRate(String item) throws IOException {
        Matcher m = RATE.matcher(seed());
        while (m.find()) {
            if (m.group(1).equals(item)) {
                return new BigDecimal(m.group(2));
            }
        }
        throw new IllegalStateException("시드에 없는 항목: " + item);
    }

    /** 근로기준법 제11조 적용 하한(제2항의 "법 적용 기준"): 시드의 근로기준법 조항 하한 중 가장 작은 값. */
    private static int lawBaseline() throws IOException {
        Matcher m = SCOPE.matcher(seed());
        int min = Integer.MAX_VALUE;
        while (m.find()) {
            if (m.group(2).equals("근로기준법")) {
                min = Math.min(min, Integer.parseInt(m.group(1)));
            }
        }
        return min;
    }

    private static List<String> parseCsvLine(String line) {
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

    static Stream<Arguments> cases() throws IOException {
        List<String> lines = Files.readAllLines(repoFile(FIXTURE), StandardCharsets.UTF_8);
        List<Arguments> out = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            if (!line.isBlank()) {
                List<String> c = parseCsvLine(line);
                out.add(Arguments.of(c.get(0), c));
            }
        }
        assertThat(out).hasSizeGreaterThanOrEqualTo(24);
        return out.stream();
    }

    private static Basis basisOf(String s) {
        return switch (s) {
            case "본문식" -> Basis.BODY;
            case "예외-미달일수1/2미만" -> Basis.EXCEPTION_UNDER_HALF;
            case "예외-미달일수1/2이상" -> Basis.EXCEPTION_HALF_OR_MORE;
            default -> throw new IllegalArgumentException(s);
        };
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    void 정답과_같다(String id, List<String> c) throws IOException {
        int months = seedRate("REGULAR_HEADCOUNT_CALC_PERIOD_MONTHS").intValueExact();
        BigDecimal ratio = seedRate("REGULAR_HEADCOUNT_UNDER_DAYS_RATIO");
        Period p = RegularHeadcountCalculator.period(LocalDate.parse(c.get(1)), months);
        assertThat(p.start()).isEqualTo(LocalDate.parse(c.get(2)));
        assertThat(p.end()).isEqualTo(LocalDate.parse(c.get(3)));

        int operatingDays = Integer.parseInt(c.get(4));
        long personDays = Long.parseLong(c.get(5));
        int threshold = Integer.parseInt(c.get(7));
        int underDays = Integer.parseInt(c.get(9));
        boolean rule = threshold == lawBaseline();

        Judgement j;
        if (c.get(6).isBlank()) {
            j = RegularHeadcountCalculator.judge(operatingDays, personDays, underDays, threshold, rule, ratio);
        } else {
            Map<LocalDate, Integer> daily = new LinkedHashMap<>();
            for (String d : c.get(6).split(";")) {
                String[] kv = d.split(":");
                daily.put(LocalDate.parse(kv[0]), Integer.parseInt(kv[1]));
            }
            assertThat(daily.keySet()).allMatch(d -> !d.isBefore(p.start()) && !d.isAfter(p.end()));
            j = RegularHeadcountCalculator.judgeDaily(daily, threshold, rule, ratio);
        }
        assertThat(j.operatingDays()).isEqualTo(operatingDays);
        assertThat(j.personDays()).isEqualTo(personDays);
        assertThat(j.underDays()).isEqualTo(underDays);
        BigDecimal expectedAvg = new BigDecimal(c.get(8).substring(0, c.get(8).indexOf('명')));
        assertThat(j.average()).isEqualByComparingTo(expectedAvg);
        assertThat(j.applies()).isEqualTo(c.get(10).equals("Y"));
        assertThat(j.basis()).isEqualTo(basisOf(c.get(11)));
    }

    @Test
    void 제2항_예외로_뒤집힌_결과는_제안값에도_반영된다() {
        BigDecimal half = new BigDecimal("0.5");
        // 평균 4.9명이지만 미달 1일 → 적용: 제안값 5
        Judgement up = RegularHeadcountCalculator.judge(10, 49, 1, 5, true, half);
        assertThat(RegularHeadcountCalculator.suggestedValue(49, 10, up)).isEqualTo(5);
        // 평균 5.2명이지만 미달 6일 → 미적용: 제안값 4
        Judgement down = RegularHeadcountCalculator.judge(10, 52, 6, 5, true, half);
        assertThat(RegularHeadcountCalculator.suggestedValue(52, 10, down)).isEqualTo(4);
        // 본문식 29.9명 → 29 (30명 기준 미적용과 같은 결과)
        Judgement body = RegularHeadcountCalculator.judge(10, 299, 0, 5, true, half);
        assertThat(RegularHeadcountCalculator.suggestedValue(299, 10, body)).isEqualTo(29);
    }

    @Test
    void 가동_일수가_없으면_산정하지_않는다() {
        assertThatThrownBy(() -> RegularHeadcountCalculator.judgeDaily(Map.of(), 5, true, BigDecimal.ONE))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
