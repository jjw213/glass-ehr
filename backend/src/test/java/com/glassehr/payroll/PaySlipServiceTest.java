package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.document.DocKind;
import com.glassehr.document.DocPdfRenderer;
import com.glassehr.document.DocTemplateEngine;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PaySlipService.Check;
import com.glassehr.payroll.PaySlipService.Slip;
import com.glassehr.payroll.PaySlipService.SlipLine;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/** 임금명세서 기재사항 점검과 PDF 양식 값(#421). 금액은 시험용 가짜 값. */
class PaySlipServiceTest {

    private static Emp emp(long id, String no, Integer workDays, Long workMin) {
        return new Emp(id, no, "예시사원" + id, LocalDate.of(1880, 1, 1), LocalDate.of(1903, 1, 1), null, "S01",
                "IT 본사(예시)", 1L, "IT 부서", "시험", workDays, workMin, workMin == null ? null : 90L, 0L, 0L,
                1_000, 1_000, 0, id == 2 ? 100 : 0, id == 2 ? 900 : 1_000, 50);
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
    void 지급과_공제의_항목별_합계를_각각_확인하고_회사부담분은_빼고_본다() {
        Emp e = emp(2, "E2", 20, 9600L);
        Line pay = new Line(2, "PAY", "BASE", "기본급", e.gross(), null, "월 기본급");
        Line company = new Line(2, "EMPLOYER", "NP", "회사 부담", e.deductionTotal(), null, null);
        assertThat(PaySlipService.checks(List.of(e), List.of(pay, company))).extracting(Check::code)
                .containsExactly("DEDUCTION_DETAILS");
        Line deduct = new Line(2, "DEDUCT", "NP", "국민연금", e.deductionTotal(), null, null);
        assertThat(PaySlipService.checks(List.of(e), List.of(pay, company, deduct))).isEmpty();
        assertThat(PaySlipService.checks(List.of(e), List.of(pay, pay, deduct, deduct))).extracting(Check::code)
                .containsExactly("PAY_ITEMS_MISSING", "DEDUCTION_DETAILS");
    }

    @Test
    void 명세서_양식에서_지급과_공제_필수_열을_뺄_수_없다() {
        DocKind kind = DocKind.PAYSLIP;
        String body = kind.defaultBody();
        DocTemplateEngine.validate(body, kind.spec());
        for (String column : List.of("{{item.name}}", "{{item.amount}}", "{{item.basis}}")) {
            for (int pos : List.of(body.indexOf(column), body.lastIndexOf(column))) {
                String missing = body.substring(0, pos) + body.substring(pos + column.length());
                assertThatThrownBy(() -> DocTemplateEngine.validate(missing, kind.spec()))
                        .isInstanceOf(DocTemplateEngine.TemplateException.class).hasMessageContaining("필드");
            }
        }
    }

    @Test
    void 명세서_양식에_항목별_금액_계산방법_공제_실지급액이_들어간다() throws java.io.IOException {
        Slip s = new Slip(7, "2099-03", "REGULAR", "IT 3월 정기", LocalDate.of(2099, 3, 25), "E1", "예시사원1",
                "IT 부서", 20, 9_630L, 90L, 0L, null,
                List.of(new SlipLine("기본급", 1_000, null, "월 기본급"), new SlipLine("연장근로수당", 1_234_567, 90L,
                        "통상시급 × 가산율 × 90분")),
                List.of(new SlipLine("소득세", 100, null, null)), 1_235_567, 100, 1_235_467, List.of());
        Map<String, Object> d = PaySlipService.docData(s, emp(1, "E1", 20, 9_630L), "예시 법인",
                LocalDate.of(2099, 3, 26));
        String html = DocTemplateEngine.render(DocKind.PAYSLIP.defaultBody(), d, Map.of());
        try (var pdf = Loader.loadPDF(new DocPdfRenderer("").render("임금명세서", html))) {
            assertThat(new PDFTextStripper().getText(pdf)).contains("임 금 명 세 서");
        }
        assertThat(html).contains("예시사원1", "E1", "1880-01-01", "2099-03-25", "기본급", "1,000원", "월 기본급",
                "연장근로수당", "1,234,567원", "통상시급 × 가산율 × 90분", "소득세", "100원", "1,235,567원",
                "공제 합계", "실지급액 1,235,467원", "160시간 30분", "1시간 30분", "예시 법인");
    }

    @Test
    void 같은_지급월은_합산하고_최근_다섯_달만_남긴다() {
        var runs = java.util.stream.IntStream.of(6, 6, 5, 4, 3, 2, 1).mapToObj(month -> {
            LocalDate date = LocalDate.of(2099, month, 25);
            return new PaySlipStore.Visible(month, java.time.YearMonth.from(date), "REGULAR", "시험", date, 1, 10);
        }).toList();
        assertThat(PaySlipService.recent(runs).values()).extracting(PaySlipService.MonthNet::net)
                .containsExactly(20L, 10L, 10L, 10L, 10L);
    }

    @Test
    void 시간은_분에서_시간과_분으로() {
        assertThat(PaySlipService.hours(null)).isNull();
        assertThat(PaySlipService.hours(0L)).isEqualTo("0시간");
        assertThat(PaySlipService.hours(125L)).isEqualTo("2시간 5분");
        assertThat(PaySlipService.won(-1_000L)).isEqualTo("-1,000원");
    }
}
