package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * 4대보험 월 보험료(#418)를 tests/legal-fixtures/social-insurance-premium.csv 정답(Codex 법령 데이터 PR #456, 사람 승인)으로
 * 검증한다. 기준값은 seed/legal_rate_social_insurance.sql 의 insert_period 를 읽어 귀속월 말일 기준으로 고른다
 * (시작일 포함·종료일 제외). 근거 조문은 fixture 출처 열과 docs/legal-rate-seed-sources.md '#418 직장 사회보험'.
 * fixture 는 상시 30명(고용안정 150명 미만 구간) 사업장이다.
 */
class SocialInsuranceFixtureTest {

    private static final String FIXTURE = "tests/legal-fixtures/social-insurance-premium.csv";
    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_social_insurance.sql";
    /** 고용·산재 끝수와 고용보험 상실월(2026-12-28, 먼저 적용된 시드에 없던 항목이라 따로 둔 파일). */
    private static final String SEED_EMPLOYMENT =
            "backend/src/main/resources/db/oracle/seed/legal_rate_social_insurance_employment.sql";
    private static final String STABILITY_30 = "EMPLOYMENT_STABILITY_EMPLOYER_RATE_LT150";
    private static final Pattern RATE_ROW = Pattern.compile(
            "insert_period\\('([A-Z0-9_]+)', DATE '(\\d{4}-\\d{2}-\\d{2})', (NULL|DATE '\\d{4}-\\d{2}-\\d{2}'),"
                    + " ([0-9.]+), '([A-Z]+)'");

    record Rate(String key, LocalDate from, LocalDate to, BigDecimal value) {
        boolean covers(LocalDate d) {
            return !d.isBefore(from) && (to == null || d.isBefore(to));
        }
    }

    static Path repoFile(String relative) {
        for (Path base : List.of(Path.of(".."), Path.of("."))) {
            Path p = base.resolve(relative).normalize();
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("파일을 찾을 수 없어요: " + relative);
    }

    static List<Rate> seedRates() throws IOException {
        List<Rate> all = new ArrayList<>(seedRates(SEED));
        all.addAll(seedRates(SEED_EMPLOYMENT));
        return all;
    }

    /** legal_rate 시드 SQL 의 insert_period 행을 읽는다(급여대장 최저임금 점검 #420 도 같이 씀). */
    static List<Rate> seedRates(String seedPath) throws IOException {
        Matcher m = RATE_ROW.matcher(Files.readString(repoFile(seedPath), StandardCharsets.UTF_8));
        List<Rate> rates = new ArrayList<>();
        while (m.find()) {
            LocalDate to = m.group(3).equals("NULL") ? null : LocalDate.parse(m.group(3).substring(6, 16));
            rates.add(new Rate(m.group(1), LocalDate.parse(m.group(2)), to, new BigDecimal(m.group(4))));
        }
        return rates;
    }

    static Function<String, Optional<BigDecimal>> lookup(List<Rate> rates, LocalDate day) {
        return key -> {
            List<Rate> hit = rates.stream().filter(r -> r.key().equals(key) && r.covers(day)).toList();
            assertThat(hit).as("겹치는 기간 " + key + " " + day).hasSizeLessThanOrEqualTo(1);
            return hit.stream().findFirst().map(Rate::value);
        };
    }

    // 시드에 고용보험 끝수 단위가 없을 때만 쓰는 임의의 테스트 단위(2026-12-28 시드 추가 뒤에는 시드 값 10원을 쓴다).
    static Function<String, Optional<BigDecimal>> withTestUnit(List<Rate> rates, LocalDate day) {
        var seeded = lookup(rates, day);
        return key -> "EMPLOYMENT_PREMIUM_TRUNC_UNIT".equals(key)
                ? seeded.apply(key).or(() -> Optional.of(BigDecimal.valueOf(5))) : seeded.apply(key);
    }

    private static LocalDate date(String s) {
        return s.isBlank() ? null : LocalDate.parse(s);
    }

    @Test
    void fixture_정답과_같다() throws IOException {
        List<Rate> rates = seedRates();
        assertThat(rates).hasSizeGreaterThan(40);
        List<String> lines = Files.readAllLines(repoFile(FIXTURE), StandardCharsets.UTF_8);
        assertThat(lines.get(0)).startsWith("insurance,pay_month,base_amount,acquire_date,loss_date,birth_date,"
                + "monthly_contract_minutes,expected_base_applied,expected_employee_won,expected_employer_won,exempt,")
                .endsWith(",출처,검증일");
        int checked = 0;
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) {
                continue;
            }
            String[] c = line.split(",", -1);
            assertThat(c[c.length - 1]).as("검증일").matches("\\d{4}-\\d{2}-\\d{2}");
            var kind = SocialInsuranceCalculator.Kind.valueOf(c[0]);
            YearMonth month = YearMonth.parse(c[1]);
            var person = new SocialInsuranceCalculator.Person(Long.parseLong(c[2]), date(c[3]), date(c[4]),
                    date(c[5]), Integer.valueOf(c[6]), null);
            var p = SocialInsuranceCalculator.calculate(kind, month, person,
                    withTestUnit(rates, month.atEndOfMonth()), STABILITY_30);
            String at = String.join(",", List.of(c).subList(0, 11));
            assertThat(p.baseApplied()).as("적용 기준 금액 " + at).isEqualTo(Long.parseLong(c[7]));
            assertThat(p.employee()).as("근로자 " + at).isEqualTo(Long.parseLong(c[8]));
            assertThat(p.employer()).as("사업주 " + at).isEqualTo(Long.parseLong(c[9]));
            assertThat(p.exempt()).as("적용 제외 " + at).isEqualTo(Boolean.parseBoolean(c[10]));
            checked++;
        }
        assertThat(checked).isGreaterThanOrEqualTo(40);
    }

    @Test
    void 그_달_기준값이_없으면_지난_값으로_대신하지_않고_멈춘다() throws IOException {
        List<Rate> rates = seedRates();
        // 국민연금 기준소득월액 상하한은 2027-07-01 이후 고시가 시드에 없다.
        YearMonth month = YearMonth.of(2027, 7);
        var person = new SocialInsuranceCalculator.Person(2_000_000, LocalDate.of(2023, 1, 1), null,
                LocalDate.of(1990, 1, 1), 9600, null);
        assertThatThrownBy(() -> SocialInsuranceCalculator.calculate(SocialInsuranceCalculator.Kind.NATIONAL_PENSION,
                month, person, lookup(rates, month.atEndOfMonth()), STABILITY_30))
                .isInstanceOf(SocialInsuranceCalculator.MissingRateException.class)
                .hasMessageContaining("NATIONAL_PENSION_BASE");
    }

    @Test
    void 고용안정_규모_설정이_없으면_사업주_고용안정분만_빼고_계산한다() throws IOException {
        YearMonth month = YearMonth.of(2026, 1);
        var person = new SocialInsuranceCalculator.Person(2_000_000, LocalDate.of(2023, 1, 1), null,
                LocalDate.of(1990, 1, 1), 9600, null);
        var p = SocialInsuranceCalculator.calculate(SocialInsuranceCalculator.Kind.EMPLOYMENT, month, person,
                lookup(seedRates(), month.atEndOfMonth()), null);
        // 실업급여 근로자·사업주 각 0.9%, 고용안정·직업능력개발(사업주만)은 구간이 없어 0
        assertThat(p.employee()).isEqualTo(18_000L);
        assertThat(p.employer()).isEqualTo(18_000L);
        assertThat(p.basis()).contains("고용안정·직업능력개발 미포함");
    }

    @Test
    void 고용보험은_근로자_사업주_실업급여_고용안정분을_각각_10원_미만_버린다() throws IOException {
        YearMonth month = YearMonth.of(2026, 1);
        var person = new SocialInsuranceCalculator.Person(2_345_500, LocalDate.of(2023, 1, 1), null,
                LocalDate.of(1990, 1, 1), 9600, null);
        var p = SocialInsuranceCalculator.calculate(SocialInsuranceCalculator.Kind.EMPLOYMENT, month, person,
                lookup(seedRates(), month.atEndOfMonth()), STABILITY_30);
        // 2,345,500 × 0.9% = 21,109.5 → 21,100 / 사업주 21,100 + 2,345,500 × 0.25% = 5,863.75 → 5,860 (합쳐 버리면 26,970)
        assertThat(p.employee()).isEqualTo(21_100L);
        assertThat(p.employer()).isEqualTo(26_960L);
    }

    @Test
    void 주_소정근로시간_미만이고_3개월_미만이면_고용보험_제외() throws IOException {
        YearMonth month = YearMonth.of(2026, 1);
        // 주 15시간(900분) 미만, 2개월 계약. 고용보험법 시행령 제3조제1항·제2항제1호.
        var person = new SocialInsuranceCalculator.Person(500_000, LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 3, 1), LocalDate.of(1990, 1, 1), null, 899);
        var p = SocialInsuranceCalculator.calculate(SocialInsuranceCalculator.Kind.EMPLOYMENT, month, person,
                lookup(seedRates(), month.atEndOfMonth()), STABILITY_30);
        assertThat(p.exempt()).isTrue();
        assertThat(p.employee() + p.employer()).isZero();
    }
}
