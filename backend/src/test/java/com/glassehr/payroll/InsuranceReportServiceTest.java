package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.InsuranceReportService.Item;
import com.glassehr.payroll.InsuranceReportService.Key;
import com.glassehr.payroll.InsuranceReportService.Review;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class InsuranceReportServiceTest {
    private final Key key = new Key(1, "RETURN", 2, "HEALTH");
    private final LocalDate day = LocalDate.of(2026, 12, 30);

    @Test
    void 검토_상태와_완료일_검증() {
        for (String status : List.of("PENDING", "MISSING", "EXCLUDED")) {
            InsuranceReportService.validate(new Review(key, status, null, null));
        }
        for (Review r : List.of(new Review(key, "DONE", null, null), new Review(key, "OTHER", day, null),
                new Review(key, "DONE", day, "가".repeat(201)),
                new Review(new Key(1, "UNKNOWN", 2, "HEALTH"), "DONE", day, null))) {
            assertThatThrownBy(() -> InsuranceReportService.validate(r)).isInstanceOf(PayrollInputException.class);
        }
    }

    @Test
    void 내부_파일은_접수결과_수식을_차단하고_확인되지_않은_기한을_비운다() {
        var row = new Item(key, "가상01", "예시", "S01", "사업장", day, null, null, null, "보험 자격 이력",
                null, "DONE", day, "=1,2");
        assertThat(InsuranceReportService.csv(List.of(row))).contains("복직", "보험 자격 이력,,완료,2026-12-30,\"'=1,2\"");
    }
}
