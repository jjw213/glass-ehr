package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.AverageWageCalculator.Bonus;
import com.glassehr.payroll.AverageWageCalculator.Exclusion;
import com.glassehr.payroll.AverageWageCalculator.ExclusionReason;
import com.glassehr.payroll.AverageWageCalculator.Input;
import com.glassehr.payroll.AverageWageCalculator.LeavePay;
import com.glassehr.payroll.AverageWageCalculator.Result;
import com.glassehr.payroll.AverageWageCalculator.Source;
import com.glassehr.payroll.AverageWageCalculator.WageSegment;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** tests/legal-fixtures/average-wage.csv 정답(README '평균임금 CSV 비교 계약')과 평균임금 부품 비교(#463). */
class AverageWageFixtureTest {

    private static final Path FIXTURE = Path.of("..", "tests", "legal-fixtures", "average-wage.csv");
    private static final Path SEED = Path.of("src", "main", "resources", "db", "oracle", "seed",
            "legal_rate_average_wage.sql");
    private static final String HEADER = "case_id,산정사유발생일,입사일,기간별임금,기간밖상여금,기간밖연차수당,제외기간,통상임금일급,"
            + "기대_산정시작일,기대_산정종료일,기대_총일수,기대_기간임금총액,기대_상여금가산액,기대_연차수당가산액,기대_임금총액,"
            + "기대_평균임금일액,기대_통상임금적용여부,기대_최종1일평균임금,원미만처리,출처,검증일";

    static Stream<String[]> rows() throws IOException {
        List<String> lines = Files.readAllLines(FIXTURE, StandardCharsets.UTF_8).stream()
                .filter(l -> !l.isBlank()).toList();
        assertThat(lines.get(0).replace("﻿", "")).isEqualTo(HEADER);
        return lines.stream().skip(1).map(l -> l.split(",", -1));
    }

    /** 산정 기간 개월 수는 legal_rate 시드(AVG_WAGE_PERIOD_MONTHS) 값을 읽는다. */
    static int periodMonths() throws IOException {
        Matcher m = Pattern.compile("insert_period\\('AVG_WAGE_PERIOD_MONTHS', DATE '[0-9-]+', NULL, (\\d+),")
                .matcher(Files.readString(SEED, StandardCharsets.UTF_8));
        assertThat(m.find()).isTrue();
        return Integer.parseInt(m.group(1));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("rows")
    void matchesFixture(String caseId, String occ, String hire, String wages, String bonuses, String leaves,
            String exclusions, String ordinary, String expFrom, String expTo, String expDays, String expPeriodWage,
            String expBonus, String expLeave, String expTotal, String expAvg, String expApplied, String expFinal,
            String rounding, String source, String verified) throws IOException {
        assertThat(source).isNotBlank();
        assertThat(verified).isNotBlank();
        Input in = new Input(LocalDate.parse(occ), LocalDate.parse(hire), periodMonths(),
                list(wages, AverageWageFixtureTest::wage), list(bonuses, AverageWageFixtureTest::bonus),
                list(leaves, AverageWageFixtureTest::leave), list(exclusions, AverageWageFixtureTest::exclusion),
                new BigDecimal(ordinary));

        Result r = AverageWageCalculator.calculate(in);

        assertThat(r.issues()).as(caseId).isEmpty();
        assertThat(r.needsReview()).isFalse();
        assertThat(r.period().from()).as(caseId).isEqualTo(LocalDate.parse(expFrom));
        assertThat(r.period().to()).as(caseId).isEqualTo(LocalDate.parse(expTo));
        assertThat(r.totalDays()).as(caseId).isEqualTo(Long.parseLong(expDays));
        assertThat(r.periodWage()).as(caseId).isEqualTo(Long.parseLong(expPeriodWage));
        assertThat(r.bonusAddition()).as(caseId).isEqualByComparingTo(expBonus);
        assertThat(r.leaveAddition()).as(caseId).isEqualByComparingTo(expLeave);
        assertThat(r.wageTotal()).as(caseId).isEqualByComparingTo(expTotal);
        assertThat(r.averageDaily()).as(caseId).isEqualByComparingTo(expAvg);
        assertThat(r.ordinaryApplied()).as(caseId).isEqualTo("Y".equals(expApplied));
        assertThat(r.finalDaily()).as(caseId).isEqualByComparingTo(expFinal);
    }

    private static <T> List<T> list(String cell, Function<String, T> parse) {
        if (cell.isBlank()) {
            return List.of();
        }
        return new ArrayList<>(Arrays.stream(cell.split("\\|")).map(String::trim).map(parse).toList());
    }

    private static WageSegment wage(String s) {
        String[] range = s.split(":")[0].split("~");
        return new WageSegment(LocalDate.parse(range[0]), LocalDate.parse(range[1]), Long.parseLong(s.split(":")[1]),
                Source.MANUAL, null);
    }

    private static Bonus bonus(String s) {
        String[] f = s.split(":");
        String[] range = f[2].split("~");
        return new Bonus(LocalDate.parse(f[0]), Long.parseLong(f[1]), LocalDate.parse(range[0]),
                LocalDate.parse(range[1]));
    }

    /** 발생기준에 '퇴직'이 있으면 퇴직으로 지급사유가 처음 생긴 수당(README 2024출근_2025퇴직). */
    private static LeavePay leave(String s) {
        String[] f = s.split(":");
        return new LeavePay(LocalDate.parse(f[0]), Long.parseLong(f[1]), f[2].contains("퇴직"));
    }

    private static Exclusion exclusion(String s) {
        String[] f = s.split(":");
        String[] range = f[0].split("~");
        return new Exclusion(LocalDate.parse(range[0]), LocalDate.parse(range[1]), ExclusionReason.valueOf(f[1]));
    }
}
