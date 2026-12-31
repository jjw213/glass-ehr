package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.HolidayService;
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
 * 4대보험 휴직 신청·신고 기한(#493)을 tests/legal-fixtures/payroll/insurance_leave_report_deadline.csv 정답으로 검증한다.
 * 기준값은 seed/legal_rate_insurance_leave.sql 을 읽어 {@link LegalRateService} 조회 결과로 넣는다.
 */
class InsuranceLeaveReportDeadlineFixtureTest {

    private static final String FIXTURE = "tests/legal-fixtures/payroll/insurance_leave_report_deadline.csv";
    private static final String SEED = "backend/src/main/resources/db/oracle/seed/legal_rate_insurance_leave.sql";
    private static final Pattern SEED_ROW = Pattern.compile(
            "insert_period\\(\\s*'([A-Z_]+)',\\s*DATE '(\\d{4}-\\d{2}-\\d{2})',\\s*(NULL|DATE '\\d{4}-\\d{2}-\\d{2}'),"
                    + "\\s*(\\d+),\\s*'([A-Z]+)'");
    /**
     * fixture 출처 열이 든 공휴일(관공서의 공휴일에 관한 규정 제2조제2호, 2024-08-15 광복절). 법인 휴일 달력이 주는 값의 대역.
     * 토·일요일은 계산이 직접 본다(fixture 2024-06-15 토요일·06-16 일요일).
     */
    private static final Set<LocalDate> FIXTURE_PUBLIC_HOLIDAYS = Set.of(LocalDate.of(2024, 8, 15));

    private static Path repoFile(String relative) {
        for (Path base : List.of(Path.of(".."), Path.of("."))) {
            Path p = base.resolve(relative).normalize();
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        throw new IllegalStateException("파일을 찾을 수 없어요: " + relative);
    }

    private static List<LegalRateRow> seedRows() throws IOException {
        return seedRows(repoFile(SEED));
    }

    static List<LegalRateRow> seedRows(Path seed) throws IOException {
        Matcher m = SEED_ROW.matcher(Files.readString(seed, StandardCharsets.UTF_8));
        List<LegalRateRow> rows = new ArrayList<>();
        while (m.find()) {
            LocalDate to = m.group(3).equals("NULL") ? null : LocalDate.parse(m.group(3).substring(6, 16));
            rows.add(new LegalRateRow(m.group(1), LocalDate.parse(m.group(2)), to, new BigDecimal(m.group(4)),
                    m.group(5), "seed", null));
        }
        return rows;
    }

    private static InsuranceLeaveReportDeadline calculator() throws IOException {
        List<LegalRateRow> rows = seedRows();
        LegalRateService rates = mock(LegalRateService.class);
        when(rates.findEffective(anyString(), any())).thenAnswer(inv -> {
            String code = inv.getArgument(0);
            LocalDate asOf = inv.getArgument(1);
            return rows.stream().filter(r -> r.itemCode().equals(code) && r.isEffectiveOn(asOf)).findFirst();
        });
        HolidayService holidays = mock(HolidayService.class);
        when(holidays.statutoryHolidayDates(anyString(), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(1);
            LocalDate to = inv.getArgument(2);
            return FIXTURE_PUBLIC_HOLIDAYS.stream().filter(d -> !d.isBefore(from) && d.isBefore(to))
                    .collect(Collectors.toSet());
        });
        return new InsuranceLeaveReportDeadline(rates, holidays);
    }

    /** fixture 보험 열 → 이 저장소의 보험 코드. 고용·산재는 두 보험 모두 같은 기한. */
    private static List<String> insurances(String label) {
        return switch (label) {
            case "국민연금" -> List.of("NATIONAL_PENSION");
            case "건강보험" -> List.of("HEALTH");
            case "고용·산재" -> List.of("EMPLOYMENT", "INDUSTRIAL_ACCIDENT");
            default -> throw new IllegalArgumentException("fixture 보험 열을 알 수 없어요: " + label);
        };
    }

    static Stream<Arguments> fixtureRows() throws IOException {
        List<String> lines = Files.readAllLines(repoFile(FIXTURE), StandardCharsets.UTF_8);
        assertThat(lines.get(0).replace("﻿", "").split(",")).containsExactly("보험", "사유발생일", "신고기한", "출처", "검증일");
        return lines.stream().skip(1).filter(l -> !l.isBlank()).flatMap(l -> {
            String[] c = l.substring(1, l.length() - 1).split("\",\"", -1);
            assertThat(c[3]).as("출처").isNotBlank();
            assertThat(c[4]).as("검증일").isNotBlank();
            return insurances(c[0]).stream()
                    .map(ins -> Arguments.of(ins, LocalDate.parse(c[1]), LocalDate.parse(c[2])));
        });
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @MethodSource("fixtureRows")
    void 신고_기한이_fixture_정답과_같다(String insurance, LocalDate occurred, LocalDate expected) throws IOException {
        assertThat(calculator().deadline("E01", insurance, occurred)).contains(expected);
    }

    @Test
    void 시드에_세_기한_항목이_있다() throws IOException {
        assertThat(seedRows()).extracting(LegalRateRow::itemCode).contains(InsuranceLeaveReportDeadline.NPS_ITEM,
                InsuranceLeaveReportDeadline.NHI_ITEM, InsuranceLeaveReportDeadline.EI_IA_ITEM);
    }

    @Test
    void 수록_시작일_전_발생은_기한을_정하지_않는다() throws IOException {
        // 시드 effective_from 전날은 법령 데이터가 없어 기한(기한 지남 표시)을 붙이지 않는다. 소급하지 않는다.
        InsuranceLeaveReportDeadline calc = calculator();
        for (LegalRateRow r : seedRows()) {
            String insurance = switch (r.itemCode()) {
                case InsuranceLeaveReportDeadline.NPS_ITEM -> "NATIONAL_PENSION";
                case InsuranceLeaveReportDeadline.NHI_ITEM -> "HEALTH";
                default -> "EMPLOYMENT";
            };
            assertThat(calc.deadline("E01", insurance, r.effectiveFrom().minusDays(1))).as(r.itemCode()).isEmpty();
            assertThat(calc.deadline("E01", insurance, r.effectiveFrom())).as(r.itemCode()).isPresent();
        }
    }
}
