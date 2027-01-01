package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.IncomeTaxCalculator.FlatRule;
import com.glassehr.payroll.IncomeTaxCalculator.Tax;
import com.glassehr.payroll.IncomeTaxCalculator.TaxInputException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 외국인근로자 단일세율 정답 검증(#570). 정답은 tests/legal-fixtures/payroll-income-tax-foreign-flat.csv 만 쓴다.
 * 단일세율 기준값은 seed/legal_rate_income_tax_foreign_flat.sql, 끝수·지방소득세·간이세액표는 #419 시드(IncomeTaxFixtureTest)에서
 * 읽는다. CSV 는 지급일과 소득 귀속일이 같은 법령 구간이라는 전제라 기준일을 지급일로 둔다(docs/legal-rate-seed-sources.md #570 절).
 * 2024-03-01 전 행은 #419 공통 시드(끝수·요율·간이세액표) 범위 밖이라 특례 적용 여부만 검증한다.
 */
class ForeignFlatTaxFixtureTest {

    private static final Path FIXTURE = Path.of("..", "tests", "legal-fixtures", "payroll-income-tax-foreign-flat.csv");
    private static final String HEADER = "pay_date,pay_kind,first_work_date_kr,apply_requested_yn,taxable_pay_won,"
            + "nontax_pay_won,expected_applicable_yn,expected_income_tax_won,expected_local_tax_won,사례설명,출처,검증일";
    private static final LocalDate COMMON_SEED_FROM = LocalDate.of(2024, 3, 1);

    /** 시드 INCOME_TAX_FOREIGN_FLAT_MAX_YEARS 의 가장 이른 적용시작일(법률 제12173호 시행일) — 아래 테스트가 시드와 맞는지 확인한다. */
    static final LocalDate PERIOD_FROM = LocalDate.of(2014, 1, 1);

    static FlatRule rule(LocalDate day) {
        return IncomeTaxCalculator.flatRule(key -> IncomeTaxFixtureTest.rate(key, day), PERIOD_FROM);
    }

    static Stream<Arguments> cases() throws IOException {
        List<String> lines = Files.readAllLines(FIXTURE, StandardCharsets.UTF_8).stream().filter(l -> !l.isBlank()).toList();
        assertThat(lines.get(0).replace("﻿", "")).isEqualTo(HEADER);
        return lines.stream().skip(1).map(l -> {
            List<String> c = Arrays.asList(l.split(",", -1));
            assertThat(c).hasSize(12);
            return Arguments.of(LocalDate.parse(c.get(0)), c.get(1), LocalDate.parse(c.get(2)), "Y".equals(c.get(3)),
                    Long.parseLong(c.get(4)), Long.parseLong(c.get(5)), "Y".equals(c.get(6)), Long.parseLong(c.get(7)),
                    Long.parseLong(c.get(8)), c.get(9));
        });
    }

    @ParameterizedTest(name = "{0} {1} 최초 근로 {2} 신청 {3} → 적용 {6} 소득세 {7} 지방 {8} ({9})")
    @MethodSource("cases")
    void 단일세율_적용_여부와_세액이_정답과_같다(LocalDate payDate, String payKind, LocalDate firstWork, boolean applied,
            long taxable, long nontax, boolean expectedApplicable, long expectedIncome, long expectedLocal, String memo) {
        if (applied) {
            // 정답 CSV 의 신청 행은 모두 정기 급여(상여 신청은 국세청 해석 확인 전 보류 — 구현도 정기만 받는다).
            assertThat(payKind).isEqualTo(PayRunService.REGULAR);
            assertThat(IncomeTaxCalculator.flatIneligible(rule(payDate), firstWork, null, payDate)).isNull();
            assertThat(expectedApplicable).isTrue();
            if (payDate.isBefore(COMMON_SEED_FROM)) {
                return;
            }
            // 조세특례제한법 제18조의2제3항: 비과세 배제. 시행령 제16조의2제5항의 적격 사택 이익만 비과세 유지(사례설명으로 구분).
            long base = taxable + (memo.contains("사택") ? 0 : nontax);
            Tax t = IncomeTaxCalculator.foreignFlat(IncomeTaxFixtureTest.params(payDate), rule(payDate), base);
            assertThat(t.incomeTax()).isEqualTo(expectedIncome);
            assertThat(t.localTax()).isEqualTo(expectedLocal);
            assertThat(t.basis()).contains("조세특례제한법 제18조의2제2항");
            return;
        }
        // 미신청: 간이세액표(본인 1명·자녀 없음·100%). 상여 미신청은 1개월분 기간 말 지급·기납부 0 원이라 같은 결과.
        assertThat(expectedApplicable).isFalse();
        if (payDate.isBefore(COMMON_SEED_FROM)) {
            return;
        }
        Tax t = IncomeTaxCalculator.monthly(IncomeTaxFixtureTest.table(payDate), IncomeTaxFixtureTest.params(payDate),
                BigDecimal.valueOf(taxable), 1, 0, null);
        assertThat(t.incomeTax()).isEqualTo(expectedIncome);
        assertThat(t.localTax()).isEqualTo(expectedLocal);
    }

    @Test
    void 적용_기간_만료와_개시_시한_다음날은_특례_요건을_벗어난다() {
        // 정답 CSV 의 만료·시한 다음 날 미신청 행과 같은 날짜: 신청했다면 구현은 간이세액표로 바꾸지 않고 보류한다.
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2022, 1, 1)), LocalDate.of(2017, 6, 15), null,
                LocalDate.of(2022, 1, 1))).contains("5년");
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2034, 1, 1)), LocalDate.of(2014, 6, 15), null,
                LocalDate.of(2034, 1, 1))).contains("20년");
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2030, 1, 1)), LocalDate.of(2030, 1, 1), null,
                LocalDate.of(2030, 1, 1))).contains("개시 시한(2029-12-31)");
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2026, 5, 31)), LocalDate.of(2026, 6, 1), null,
                LocalDate.of(2026, 5, 31))).contains("뒤예요");
    }

    @Test
    void 기간_요건_시행일_전_근무자는_경과조치_기산일부터_센다() {
        // PERIOD_FROM 이 시드의 적용 기간 첫 적용시작일과 같은지
        assertThat(IncomeTaxFixtureTest.rate(IncomeTaxCalculator.FLAT_MAX_YEARS_KEY, PERIOD_FROM)).isPresent();
        assertThat(IncomeTaxFixtureTest.rate(IncomeTaxCalculator.FLAT_MAX_YEARS_KEY, PERIOD_FROM.minusDays(1))).isEmpty();
        LocalDate since2000 = LocalDate.of(2000, 1, 1);
        // 법률 제12173호 부칙 제59조·국세청 문답 4·5: 2014-01-01 당시 계속 근무 중이면 그날이 기산일 → 20년째 과세기간 2033년까지
        assertThat(IncomeTaxCalculator.flatPeriodStart(rule(LocalDate.of(2026, 1, 31)), since2000, null)).isEqualTo(PERIOD_FROM);
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2026, 1, 31)), since2000, null,
                LocalDate.of(2026, 1, 31))).isNull();
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2033, 12, 31)), since2000, null,
                LocalDate.of(2033, 12, 31))).isNull();
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2034, 1, 31)), since2000, null,
                LocalDate.of(2034, 1, 31))).contains("기산일(2014-01-01)");
        // 구법 5년: 2014-01-01 기산이면 2018년까지, 2019년은 벗어난다
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2018, 12, 31)), since2000, null,
                LocalDate.of(2018, 12, 31))).isNull();
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2019, 1, 31)), since2000, null,
                LocalDate.of(2019, 1, 31))).contains("5년");
        // 2013년 이전 출국 후 재입국: 시행일 이후 최초 재입국 근무일이 기산일
        LocalDate reentry = LocalDate.of(2015, 3, 1);
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2034, 1, 31)), since2000, reentry,
                LocalDate.of(2034, 1, 31))).isNull();
        assertThat(IncomeTaxCalculator.flatIneligible(rule(LocalDate.of(2035, 1, 31)), since2000, reentry,
                LocalDate.of(2035, 1, 31))).contains("기산일(2015-03-01)");
        // 시행일 이후 최초 근로자는 재입국일과 관계없이 최초 근로일이 기산일
        assertThat(IncomeTaxCalculator.flatPeriodStart(rule(LocalDate.of(2026, 1, 31)), LocalDate.of(2014, 6, 15), reentry))
                .isEqualTo(LocalDate.of(2014, 6, 15));
    }

    @Test
    void 기준값이_없는_날은_특례를_계산하지_않는다() {
        // 개시 시한 항목은 2017-01-01 부터 수록 — 그 전 날짜는 근거가 확인되지 않아 막는다.
        assertThatThrownBy(() -> rule(LocalDate.of(2016, 12, 31)))
                .isInstanceOf(TaxInputException.class).extracting("code").isEqualTo("TAX_RATE_MISSING");
        assertThatThrownBy(() -> IncomeTaxCalculator.flatRule(k -> k.equals(IncomeTaxCalculator.FLAT_DEADLINE_KEY)
                ? Optional.of(new BigDecimal("20291331")) : Optional.of(BigDecimal.TEN), PERIOD_FROM))
                .isInstanceOf(TaxInputException.class).extracting("code").isEqualTo("TAX_RATE_INVALID");
    }
}
