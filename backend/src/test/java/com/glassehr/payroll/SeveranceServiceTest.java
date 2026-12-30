package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentService;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.AverageWageCalculator.Source;
import com.glassehr.payroll.AverageWageCalculator.WageSegment;
import com.glassehr.payroll.SeveranceService.ExcludedPrivateLeave;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class SeveranceServiceTest {
    private static final Path FIXTURES = Path.of("..", "tests", "legal-fixtures");
    private final LegalRateService rates = mock(LegalRateService.class);
    private final SeveranceService service = new SeveranceService(rates);

    private void seed(LocalDate day) throws IOException {
        String sql = Files.readString(Path.of("src/main/resources/db/oracle/seed/legal_rate_severance.sql"));
        var matcher = Pattern.compile("insert_period\\('([A-Z_]+)', DATE '([0-9-]+)', NULL, (\\d+), '([A-Z]+)'")
                .matcher(sql);
        while (matcher.find()) {
            var row = new LegalRateRow(matcher.group(1), LocalDate.parse(matcher.group(2)), null,
                    new BigDecimal(matcher.group(3)), matcher.group(4), null, null);
            if (row.isEffectiveOn(day)) {
                when(rates.findEffective(row.itemCode(), day)).thenReturn(Optional.of(row));
            }
        }
    }

    static List<String> pensions() throws IOException {
        return Files.readAllLines(FIXTURES.resolve("severance-pay.csv")).stream().skip(1).toList();
    }

    @ParameterizedTest(name = "퇴직금 {index}")
    @MethodSource("pensions")
    void pension(String line) throws IOException {
        String[] f = line.split(",", -1);
        LocalDate hire = LocalDate.parse(f[1]);
        LocalDate end = LocalDate.parse(f[2]);
        assertThat(f[3]).isEqualTo("다음날");
        seed(end);
        List<ExcludedPrivateLeave> leaves = f[4].isBlank() ? List.of() :
                Arrays.stream(f[4].split("\\|")).map(s -> {
                    String[] span = s.split(":")[0].split("~");
                    return new ExcludedPrivateLeave(LocalDate.parse(span[0]), LocalDate.parse(span[1]));
                }).toList();
        var period = service.servicePeriod(hire, end, new BigDecimal(f[5]), leaves);
        assertThat(period.days()).as(f[0]).isEqualTo(Long.parseLong(f[7]));
        assertThat(period.eligible()).as(f[0]).isEqualTo(f[8].equals("Y"));
        // 운영 시드와 정답 자료의 일할 분모가 일치해야 하며 시드 누락 시 지급액 산출 금지.
        BigDecimal daily = new BigDecimal(f[6]);
        String key = "SEVERANCE_PRORATION_DAYS";
        var divisor = rates.findEffective(key, end).orElseThrow();
        assertThat(divisor.rateValue()).isEqualByComparingTo(f[10].split("/")[1]);
        when(rates.findEffective(key, end)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.prorate(end, period.days(), daily, BigDecimal.ONE))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("SEVERANCE_PRORATION_DAYS");
        when(rates.findEffective(key, end)).thenReturn(Optional.of(divisor));
        // #425 최종 올림은 하한 이상인 가장 작은 정수 원이어야 한다. 중간 일액을 절사하지 않는다.
        BigDecimal numerator = daily.add(new BigDecimal("0.01"))
                .multiply(rates.findEffective("SEVERANCE_DAYS_PER_YEAR", end).orElseThrow().rateValue())
                .multiply(BigDecimal.valueOf(period.days()));
        BigDecimal rounded = BigDecimal.valueOf(service.prorate(end, period.days(),
                daily.add(new BigDecimal("0.01")), BigDecimal.ONE));
        assertThat(rounded.multiply(divisor.rateValue())).isGreaterThanOrEqualTo(numerator);
        assertThat(rounded.subtract(BigDecimal.ONE).multiply(divisor.rateValue())).isLessThan(numerator);
        long expected = Long.parseLong(f[9]);
        if (!period.eligible()) {
            assertThat(service.severance(end, period, null)).isEqualTo(expected);
        } else if (List.of("common_89", "leap_90", "below").contains(f[0])) {
            var wage = mixedWages(f[0], hire, end);
            assertThat(wage.issues()).isEmpty();
            assertThat(wage.finalDaily()).isEqualByComparingTo(daily);
            assertThat(service.severance(end, period, wage)).isEqualTo(expected);
        } else {
            assertThat(service.prorate(end, period.days(), daily, BigDecimal.ONE)).isEqualTo(expected);
        }
    }

    private AverageWageCalculator.Result mixedWages(String id, LocalDate hire, LocalDate end) throws IOException {
        String[] input = AverageWageFixtureTest.rows().filter(row -> row[0].equals(id)).findFirst().orElseThrow();
        assertThat(LocalDate.parse(input[1])).isEqualTo(end);
        var segments = Arrays.stream(input[3].split("\\|")).map(AverageWageFixtureTest::wage).toList();
        var first = segments.get(0);
        var last = segments.get(2);
        var employees = mock(PayEmpInfoStore.class);
        var opening = mock(PayOpeningStore.class);
        var results = mock(PayCalcStore.class);
        when(employees.employee("E", 1L)).thenReturn(Optional.of(
                new PayEmpInfoStore.Emp(1L, "A", "가상", hire, end.minusDays(1))));
        when(opening.wagesOverlapping("E", 1L, first.from(), last.to())).thenReturn(List.of(
                new PayOpeningStore.Wage(1L, first.from(), first.to(), first.from().lengthOfMonth(), first.amount())));
        var month = DateTimeFormatter.ofPattern("yyyyMM");
        when(results.wageResults("E", 1L, first.from().format(month), last.from().format(month)))
                .thenReturn(List.of(row(segments.get(1), "EXTERNAL"), row(last, "INTERNAL")));
        String key = AverageWageService.PERIOD_MONTHS_KEY;
        when(rates.findEffective(key, end)).thenReturn(Optional.of(new LegalRateRow(key, end, null,
                BigDecimal.valueOf(AverageWageFixtureTest.periodMonths()), "MONTHS", null, null)));
        var average = new AverageWageService(employees, results, opening, mock(AppointmentService.class),
                rates, mock(CommonCodeRepository.class));
        var wage = average.calculate("E", 1L, new AverageWageService.Request(end, List.of(), null,
                List.of(), List.of(), new BigDecimal(input[7])));
        assertThat(wage.wages()).extracting(w -> w.segment().source())
                .containsExactlyInAnyOrder(Source.OPENING, Source.EXTERNAL, Source.CALC);
        assertThat(wage.ordinaryApplied()).isEqualTo("Y".equals(input[16]));
        return wage;
    }

    private static PayCalcStore.WageResultRow row(WageSegment segment, String mode) {
        return new PayCalcStore.WageResultRow(segment.from().toEpochDay(),
                segment.from().format(DateTimeFormatter.ofPattern("yyyyMM")), "REGULAR", mode,
                segment.to(), segment.amount(), 0);
    }

    @Test
    void dc() throws IOException {
        for (String line : Files.readAllLines(FIXTURES.resolve("dc-contribution.csv")).stream().skip(1).toList()) {
            String[] f = line.split(",");
            LocalDate from = LocalDate.parse(f[1]);
            LocalDate to = LocalDate.parse(f[2]);
            seed(to);
            long wages = Long.parseLong(f[3]);
            assertThat(service.contribution(from, to, wages)).as(f[0]).isEqualTo(Long.parseLong(f[4]));
            if ("올림".equals(f[5])) {
                BigDecimal divisor = rates.findEffective("DC_CONTRIBUTION_DENOMINATOR", to).orElseThrow().rateValue();
                BigDecimal actual = BigDecimal.valueOf(service.contribution(from, to, wages));
                assertThat(actual.multiply(divisor)).isGreaterThanOrEqualTo(BigDecimal.valueOf(wages));
                assertThat(actual.subtract(BigDecimal.ONE).multiply(divisor)).isLessThan(BigDecimal.valueOf(wages));
            } else {
                // 퇴직 정산으로 확정하지 않은 중간 납입은 별도 확인한다.
                LocalDate partialStart = from.plusYears(1).equals(to.plusDays(1)) ? from.plusDays(1) : from;
                BigDecimal factor = rates.findEffective("DC_CONTRIBUTION_DENOMINATOR", to).orElseThrow().rateValue();
                BigDecimal settled = BigDecimal.valueOf(service.contribution(partialStart, to, wages + 1, true));
                assertThat(settled.multiply(factor)).isGreaterThanOrEqualTo(BigDecimal.valueOf(wages + 1));
                assertThat(settled.subtract(BigDecimal.ONE).multiply(factor)).isLessThan(BigDecimal.valueOf(wages + 1));
                assertThatThrownBy(() -> service.contribution(partialStart, to, wages + 1))
                        .isInstanceOf(PayrollInputException.class).hasMessageContaining("원 미만");
            }
        }
    }

    @Test
    void rejectsDuplicateServiceExclusion() {
        LocalDate hire = LocalDate.of(2025, 1, 1);
        var leave = new ExcludedPrivateLeave(hire, hire.plusDays(1));
        assertThatThrownBy(() -> service.servicePeriod(hire, hire.plusYears(1), BigDecimal.ONE,
                List.of(leave, leave))).isInstanceOf(PayrollInputException.class).hasMessageContaining("겹치");
    }
}
