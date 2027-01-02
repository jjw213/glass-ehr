package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * 원천세 신고 기한·반기 자격·간이지급명세서 제출 기한(#553)을 tests/legal-fixtures/payroll 정답으로 검증한다.
 * 기준값은 seed/legal_rate_withholding_filing.sql 을 읽어 {@link LegalRateService} 조회 결과로 넣는다.
 */
class WithholdingFilingRulesFixtureTest {

    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_withholding_filing.sql";
    private static final String FILING = "tests/legal-fixtures/payroll/withholding_filing_deadline.csv";
    private static final String ELIGIBILITY = "tests/legal-fixtures/payroll/withholding_semiannual_eligibility.csv";
    private static final String STATEMENT = "tests/legal-fixtures/payroll/simplified_payment_statement_deadline.csv";

    private static List<LegalRateRow> seedRows() throws IOException {
        return InsuranceLeaveReportDeadlineFixtureTest.seedRows(SocialInsuranceFixtureTest.repoFile(SEED));
    }

    /** 시드 legal_rate 로 만든 부품. 간이지급명세서 마감 테스트(#556)도 같은 기준값을 쓴다. */
    static WithholdingFilingRules rules() throws IOException {
        List<LegalRateRow> rows = seedRows();
        LegalRateService rates = mock(LegalRateService.class);
        when(rates.findEffective(anyString(), any())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            LocalDate asOf = inv.getArgument(1);
            return rows.stream().filter(r -> r.itemCode().equals(code) && r.isEffectiveOn(asOf)).findFirst();
        });
        return new WithholdingFilingRules(rates);
    }

    /** 따옴표로 감싼 CSV 행(머리글 검사·출처·검증일 필수). */
    private static Stream<String[]> rows(String fixture, String... header) throws IOException {
        List<String> lines = Files.readAllLines(SocialInsuranceFixtureTest.repoFile(fixture), StandardCharsets.UTF_8);
        assertThat(lines.get(0).replace("﻿", "").split(",")).containsExactly(header);
        return lines.stream().skip(1).filter(l -> !l.isBlank()).map(l -> {
            String[] c = l.substring(1, l.length() - 1).split("\",\"", -1);
            assertThat(c).hasSize(header.length);
            assertThat(c[header.length - 2]).as("출처").isNotBlank();
            assertThat(c[header.length - 1]).as("검증일").isNotBlank();
            return c;
        });
    }

    static Stream<Arguments> filingRows() throws IOException {
        return rows(FILING, "신고구분", "징수일", "신고납부기한", "비고", "출처", "검증일")
                .map(c -> Arguments.of(WithholdingFilingRules.Cycle.valueOf(c[0]), LocalDate.parse(c[1]),
                        LocalDate.parse(c[2])));
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @MethodSource("filingRows")
    void 원천세_신고납부_기한이_fixture_정답과_같다(WithholdingFilingRules.Cycle cycle, LocalDate collected,
            LocalDate expected) throws IOException {
        assertThat(rules().filingDeadline(cycle, collected)).contains(expected);
    }

    static Stream<Arguments> eligibilityRows() throws IOException {
        return rows(ELIGIBILITY, "직전연도월말평균상시고용인원", "금융보험업여부", "승인지정여부", "반기가능", "출처", "검증일")
                .map(c -> Arguments.of(Integer.parseInt(c[0]), yn(c[1]), yn(c[2]), yn(c[3])));
    }

    private static boolean yn(String v) {
        return switch (v) {
            case "Y" -> true;
            case "N" -> false;
            default -> throw new IllegalArgumentException("Y/N 이 아니에요: " + v);
        };
    }

    @ParameterizedTest(name = "인원 {0} 금융보험 {1} 승인 {2} → {3}")
    @MethodSource("eligibilityRows")
    void 반기_납부_자격이_fixture_정답과_같다(int headcount, boolean finance, boolean approved, boolean expected)
            throws IOException {
        // fixture 는 2026년 이후 판정 연도 사례다(docs/legal-rate-seed-sources.md #553). 2026·2027 판정 모두 같은 답.
        for (LocalDate asOf : List.of(LocalDate.of(2026, 1, 1), LocalDate.of(2027, 7, 1))) {
            assertThat(rules().semiannualEligible(asOf, headcount, finance, approved)).as(asOf.toString())
                    .contains(expected);
        }
    }

    static Stream<Arguments> statementRows() throws IOException {
        return rows(STATEMENT, "사례", "귀속연도", "실제지급일", "간이지급명세서상지급월", "제출기한", "출처", "검증일")
                .map(c -> Arguments.of(c[0], Integer.parseInt(c[1]), c[2].isEmpty() ? null : LocalDate.parse(c[2]),
                        YearMonth.parse(c[3]), LocalDate.parse(c[4])));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("statementRows")
    void 간이지급명세서_지급월과_제출기한이_fixture_정답과_같다(String caseName, int year, LocalDate paid,
            YearMonth expectedPayMonth, LocalDate expectedDeadline) throws IOException {
        // UNPAID_NOV: 귀속연도 11월분을 연말까지 미지급(fixture 사례 이름·sources 문서). 그 밖에는 실제 지급월이 귀속월.
        YearMonth earned = "UNPAID_NOV".equals(caseName) ? YearMonth.of(year, 11) : YearMonth.from(paid);
        YearMonth payMonth = WithholdingFilingRules.statementPayMonth(earned, paid);
        assertThat(payMonth).isEqualTo(expectedPayMonth);

        WithholdingFilingRules rules = rules();
        assertThat(rules.statementDeadline(payMonth)).contains(expectedDeadline);
        int sep = caseName.indexOf('_');
        if (caseName.matches("(SUSPEND|CLOSE|DISSOLVE)_\\d{4}-\\d{2}-\\d{2}")) {
            LocalDate closedOn = LocalDate.parse(caseName.substring(sep + 1));
            assertThat(rules.statementDeadlineOnClosure(payMonth, closedOn)).contains(expectedDeadline);
        }
    }

    @Test
    void 시드에_네_기준값_항목이_있다() throws IOException {
        assertThat(seedRows()).extracting(LegalRateRow::itemCode).contains(WithholdingFilingRules.MONTHLY_DAY_ITEM,
                WithholdingFilingRules.SEMIANNUAL_DAY_ITEM, WithholdingFilingRules.SEMIANNUAL_MAX_HEADCOUNT_ITEM,
                WithholdingFilingRules.STMT_PERIOD_MONTHS_ITEM);
    }

    @Test
    void 수록_시작일_전은_기한과_자격을_정하지_않는다() throws IOException {
        // 시드 수록 시작일(2026-01-01) 전은 법령 데이터가 없어 정하지 않는다. 소급하지 않는다.
        WithholdingFilingRules rules = rules();
        LocalDate before = LocalDate.of(2025, 12, 31);
        assertThat(rules.filingDeadline(WithholdingFilingRules.Cycle.MONTHLY, before)).isEmpty();
        assertThat(rules.filingDeadline(WithholdingFilingRules.Cycle.SEMIANNUAL, before)).isEmpty();
        assertThat(rules.semiannualEligible(before, 1, false, true)).isEmpty();
        assertThat(rules.statementDeadline(YearMonth.from(before))).isEmpty();
    }

    @Test
    void 반기_제출_기간의_휴폐업_기한과_12월분_미지급_의제는_미확인이라_정하지_않는다() throws IOException {
        // docs/legal-rate-seed-sources.md #553 미확인: 2026년 휴업·폐업·해산, 제135조제2항(12월분 미지급).
        assertThat(rules().statementDeadlineOnClosure(YearMonth.of(2026, 3), LocalDate.of(2026, 3, 15))).isEmpty();
        assertThatThrownBy(() -> WithholdingFilingRules.statementPayMonth(YearMonth.of(2026, 12), null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
