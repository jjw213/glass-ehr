package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.document.DocKind;
import com.glassehr.document.DocTemplateEngine;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PaySlipService.Check;
import com.glassehr.payroll.PaySlipService.Slip;
import com.glassehr.payroll.PaySlipService.SlipLine;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 임금명세서 기재사항 점검과 PDF 양식 값(#421). 금액은 시험용 가짜 값. */
class PaySlipServiceTest {

    private static Emp emp(long id, String no, Integer workDays, Long workMin) {
        return new Emp(id, no, "예시사원" + id, LocalDate.of(1880, 1, 1), LocalDate.of(1903, 1, 1), null, "S01",
                "IT 본사(예시)", 1L, "IT 부서", "시험", workDays, workMin, workMin == null ? null : 90L, 0L, 0L,
                1_000, 1_000, 0, 100, 900, 50);
    }

    @Test
    void 빠진_기재사항이_있는_사원_수를_알린다() {
        List<Emp> emps = List.of(emp(1, "E1", 20, 9_600L), emp(2, "E2", null, null), emp(3, "", 20, 9_600L));
        List<Line> lines = List.of(new Line(1, "PAY", "BASE", "기본급", 1_000, null, "월 기본급"),
                new Line(2, "PAY", "BASE", "기본급", 1_000, null, " "),
                new Line(2, "DEDUCT", "INCOME_TAX", "소득세", 100, null, null),
                new Line(3, "EMPLOYER", "NP", "국민연금 회사 부담", 50, null, "근거"));
        assertThat(PaySlipService.checks(emps, lines)).extracting(Check::code, Check::count).containsExactly(
                org.assertj.core.groups.Tuple.tuple("EMP_ID_MISSING", 1),
                org.assertj.core.groups.Tuple.tuple("PAY_ITEMS_MISSING", 1),
                org.assertj.core.groups.Tuple.tuple("BASIS_MISSING", 1),
                org.assertj.core.groups.Tuple.tuple("WORK_TIME_MISSING", 1));
    }

    @Test
    void 기재사항이_모두_있으면_점검이_비어_있다() {
        assertThat(PaySlipService.checks(List.of(emp(1, "E1", 20, 9_600L)),
                List.of(new Line(1, "PAY", "BASE", "기본급", 1_000, null, "월 기본급"),
                        new Line(1, "PAY", "ZERO", "0원 항목", 0, null, null)))).isEmpty();
    }

    @Test
    void 명세서_양식에_항목별_금액_계산방법_공제_실지급액이_들어간다() {
        Slip s = new Slip(7, "2099-03", "REGULAR", "IT 3월 정기", LocalDate.of(2099, 3, 25), "E1", "예시사원1",
                "IT 부서", 20, 9_630L, 90L, 0L, null,
                List.of(new SlipLine("기본급", 1_000, null, "월 기본급"), new SlipLine("연장근로수당", 1_234_567, 90L,
                        "통상시급 × 가산율 × 90분")),
                List.of(new SlipLine("소득세", 100, null, null)), 1_235_567, 100, 1_235_467);
        Map<String, Object> d = PaySlipService.docData(s, emp(1, "E1", 20, 9_630L), "예시 법인",
                LocalDate.of(2099, 3, 26));
        String html = DocTemplateEngine.render(DocKind.PAYSLIP.defaultBody(), d, Map.of());
        assertThat(html).contains("예시사원1", "E1", "1880-01-01", "2099-03-25", "기본급", "1,000원", "월 기본급",
                "연장근로수당", "1,234,567원", "통상시급 × 가산율 × 90분", "소득세", "100원", "1,235,567원",
                "실지급액 1,235,467원", "160시간 30분", "1시간 30분", "예시 법인");
    }

    @Test
    void 시간은_분에서_시간과_분으로() {
        assertThat(PaySlipService.hours(null)).isNull();
        assertThat(PaySlipService.hours(0L)).isEqualTo("0시간");
        assertThat(PaySlipService.hours(125L)).isEqualTo("2시간 5분");
        assertThat(PaySlipService.won(-1_000L)).isEqualTo("-1,000원");
    }
}
