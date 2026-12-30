package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.HolidayService;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.InsuranceReportService.Key;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class InsuranceReportRulesTest {
    private static final Path ROOT = Path.of(System.getProperty("reportFixtureRoot", ".."));
    private static InsuranceReportRules rules;

    @BeforeAll
    static void setup() throws IOException {
        var rows = InsuranceLeaveReportDeadlineFixtureTest.seedRows(ROOT.resolve(
                "backend/src/main/resources/db/oracle/seed/legal_rate_insurance_report.sql"));
        var rates = mock(LegalRateService.class);
        when(rates.findEffective(anyString(), any())).thenAnswer(inv -> rows.stream()
                .filter(r -> r.itemCode().equals(inv.getArgument(0)) && r.isEffectiveOn(inv.getArgument(1))).findFirst());
        when(rates.firstEffectiveFrom(anyString())).thenAnswer(inv -> rows.stream()
                .filter(r -> r.itemCode().equals(inv.getArgument(0))).map(LegalRateRow::effectiveFrom).min(LocalDate::compareTo));
        rules = new InsuranceReportRules(rates, new InsuranceLeaveReportDeadline(rates, mock(HolidayService.class)));
    }

    static Stream<String> cases() throws IOException {
        return Files.readAllLines(ROOT.resolve("tests/legal-fixtures/payroll/insurance_report_rules.csv")).stream()
                .skip(1).filter(line -> !line.isBlank());
    }

    @ParameterizedTest(name = "승인 사례 {index}")
    @MethodSource("cases")
    void 신고대상_필수항목_기한(String line) {
        String[] c = line.substring(1, line.length() - 1).split("\",\"", -1);
        String insurance = Map.of("국민연금", "NATIONAL_PENSION", "건강보험", "HEALTH", "고용보험", "EMPLOYMENT",
                "산재보험", "INDUSTRIAL_ACCIDENT").get(c[0]);
        Key key = new Key(1, Map.of("취득", "HIRE", "상실", "RETIREMENT", "복직", "RETURN", "보수 변경", "WAGE").get(c[1]), 1, insurance);
        String condition = c[4];
        String fact = "NORMAL";
        if (condition.contains("당연가입 제외") || condition.contains("일용근로자")) fact = "EXEMPT";
        if (condition.contains("월 40시간")) fact = insurance.equals("EMPLOYMENT") ? "EXEMPT" : "SHORT";
        if (condition.contains("같은 사항 신고 완료")) fact = "DUPLICATE";
        if (condition.contains("사망")) fact = "DEATH";
        if (condition.contains("계속 납부") || condition.contains("정상 고지") || condition.contains("종료일 변경 없이")) fact = "UNCHANGED";
        if (condition.endsWith("근로계약서 변경")) fact = "CONTRACT";
        assertThat(InsuranceReportRules.choices(key)).containsKey(fact);
        var head = Pattern.compile("상시 (\\d+)명").matcher(condition);
        var pay = Pattern.compile("기준소득월액 (\\d+)원·실제 소득 (\\d+)원").matcher(condition);
        boolean hasPay = pay.find();
        LocalDate day = LocalDate.parse(c[5]);
        var result = rules.assess("C001", key, day, fact, head.find() ? Integer.valueOf(head.group(1)) : null,
                hasPay ? Long.valueOf(pay.group(1)) : null, hasPay ? Long.valueOf(pay.group(2)) : null);
        assertThat(result.target()).isEqualTo(c[6]);
        assertThat(result.required()).isEqualTo(c[7].isEmpty() ? null : c[7]);
        assertThat(result.deadline()).isEqualTo(c[8].isEmpty() ? null : LocalDate.parse(c[8]));
    }

    @Test
    void 월말퇴직의_이직일과_상실일을_구분하고_미확인기한은_비운다() {
        LocalDate exit = LocalDate.of(2026, 12, 31);
        for (String ins : InsuranceLeaveService.INSURANCES) {
            var key = new Key(1, "RETIREMENT", 1, ins);
            var day = InsuranceReportRules.occurred(key, exit, "NORMAL");
            assertThat(day).isEqualTo(ins.equals("EMPLOYMENT") || ins.equals("HEALTH") ? exit : exit.plusDays(1));
            if (ins.equals("HEALTH") || ins.equals("INDUSTRIAL_ACCIDENT"))
                assertThat(rules.assess("C001", key, day, "NORMAL", null, null, null).deadline()).isNull();
        }
    }
}
