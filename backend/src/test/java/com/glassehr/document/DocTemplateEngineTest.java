package com.glassehr.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.document.DocTemplateEngine.FieldSpec;
import com.glassehr.document.DocTemplateEngine.SignMark;
import com.glassehr.document.DocTemplateEngine.TemplateException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

class DocTemplateEngineTest {

    /** 반복 표·서명 칸이 있는 시험용 종류(실제 종류의 법정 필드는 각 종류 이슈에서 정한다). */
    private static final FieldSpec SPEC = new FieldSpec(
            Set.of("employee.name", "employee.empNo", "enter.name", "employee.retireDate"),
            Map.of("payslip.items", Set.of("name", "amount")),
            Set.of("employee.name", "enter.name"),
            Set.of("employee", "employer"));

    private static Map<String, Object> data() {
        Map<String, Object> d = new HashMap<>();
        d.put("employee.name", "Hong <b>&</b>");
        d.put("employee.empNo", "E001");
        d.put("enter.name", "Demo Co");
        d.put("payslip.items", List.of(Map.of("name", "Base", "amount", 3_000_000L),
                Map.of("name", "Meal", "amount", 200_000L)));
        return d;
    }

    @Test
    void 근로계약서_기본_양식은_문서_발급일을_교부일로_표시하지_않는다() {
        assertThat(DocKind.LABOR_CONTRACT.defaultBody())
                .contains("발급일 {{document.issueDate}}")
                .doesNotContain("교부일");
    }

    @Test
    void 필드를_치환하고_값은_HTML_이스케이프한다() {
        String out = DocTemplateEngine.render("<p>{{employee.name}} / {{ enter.name }}</p>", data(), Map.of());
        assertThat(out).isEqualTo("<p>Hong &lt;b&gt;&amp;&lt;/b&gt; / Demo Co</p>");
    }

    @Test
    void 반복_표와_있을_때만_보이기() {
        String body = "{{#each payslip.items}}<tr><td>{{item.name}}</td><td>{{item.amount}}</td></tr>{{/each}}"
                + "{{#if employee.retireDate}}<p>RETIRED {{employee.retireDate}}</p>{{/if}}";
        assertThat(DocTemplateEngine.render(body, data(), Map.of()))
                .isEqualTo("<tr><td>Base</td><td>3000000</td></tr><tr><td>Meal</td><td>200000</td></tr>");
        Map<String, Object> retired = data();
        retired.put("employee.retireDate", LocalDate.of(2024, 2, 29));
        assertThat(DocTemplateEngine.render(body, retired, Map.of())).endsWith("<p>RETIRED 2024-02-29</p>");
    }

    @Test
    void 서명_칸은_서명_전_빈_칸이고_서명_후_이미지와_일시_방식이_들어간다() {
        String body = "<p>{{sign.employee}}</p>";
        assertThat(DocTemplateEngine.render(body, data(), Map.of())).contains("doc-sign--empty").doesNotContain("<img");
        String signed = DocTemplateEngine.render(body, data(), Map.of("employee",
                new SignMark("iVBORw0KGgo=", LocalDateTime.of(2026, 12, 10, 9, 30), "LOGIN")));
        assertThat(signed).contains("src=\"data:image/png;base64,iVBORw0KGgo=\"").contains("2026-12-10 09:30 LOGIN");
        assertThatThrownBy(() -> DocTemplateEngine.render(body, data(), Map.of("employee",
                new SignMark("\" onerror=\"x", LocalDateTime.now(), "LOGIN")))).isInstanceOf(TemplateException.class);
    }

    @Test
    void 등록되지_않은_필드와_항목_필드는_저장할_수_없다() {
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}{{enter.name}}{{employee.rrn}}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("employee.rrn");
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}{{enter.name}}{{item.name}}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("반복 표 밖");
        assertThatThrownBy(() -> DocTemplateEngine.validate(
                "<p>{{employee.name}}{{enter.name}}{{#each payslip.items}}{{item.rate}}{{/each}}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("item.rate");
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}{{enter.name}}{{sign.witness}}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("서명 칸");
    }

    @Test
    void 필수_필드가_없거나_조건_블록_안에만_있으면_거부한다() {
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("{{enter.name}}");
        assertThatThrownBy(() -> DocTemplateEngine.validate(
                "<p>{{employee.name}}{{#if employee.empNo}}{{enter.name}}{{/if}}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("{{enter.name}}");
        DocTemplateEngine.validate("<p>{{employee.name}} {{enter.name}}</p>", SPEC);
    }

    @Test
    void 문법_오류는_거부한다() {
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}{{enter.name}}</p>", SPEC))
                .isInstanceOf(TemplateException.class);
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}{{enter.name}}{{#if employee.empNo}}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("닫히지 않았어요");
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}{{enter.name}}{{/each}}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("짝");
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}{{enter.name}}{{ T(java.lang.Runtime) }}</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("이름이 올바르지");
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}{{enter.name}}<br></p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("XHTML");
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}}{{enter.name}}&nbsp;</p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("XHTML");
    }

    @Test
    void 조건이나_반복_블록과_XHTML_태그가_교차하면_거부한다() {
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{#if employee.retireDate}}<b>{{/if}}"
                + "{{employee.name}} {{enter.name}}</b></p>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("XHTML");
        assertThatThrownBy(() -> DocTemplateEngine.validate("<table>{{#each payslip.items}}<tr>"
                + "{{/each}}<td>{{employee.name}} {{enter.name}}</td></tr></table>", SPEC))
                .isInstanceOf(TemplateException.class).hasMessageContaining("XHTML");
        DocTemplateEngine.validate("<p>{{#if employee.retireDate}}<b>{{employee.retireDate}}</b>{{/if}}"
                + "{{employee.name}} {{enter.name}}</p>", SPEC);
    }

    @Test
    void 스크립트와_외부_자원은_거부하고_data_이미지는_받는다() {
        String ok = "{{employee.name}}{{enter.name}}";
        for (String bad : List.of("<script>alert(1)</script>", "<img src=\"http://evil/x.png\"/>",
                "<img src='file:///etc/passwd'/>", "<a href=\"https://x\">x</a>", "<p onclick=\"x()\">x</p>",
                "<style>@import 'http://x/a.css';</style>", "<p style=\"background:url(http://x/a.png)\">x</p>",
                "<link rel=\"stylesheet\" href=\"#\"/>")) {
            assertThatThrownBy(() -> DocTemplateEngine.validate("<div>" + ok + bad + "</div>", SPEC))
                    .as(bad).isInstanceOf(TemplateException.class);
        }
        DocTemplateEngine.validate("<div>" + ok + "<img src=\"data:image/png;base64,iVBORw0KGgo=\" alt=\"logo\"/></div>", SPEC);
    }

    @Test
    void 재직증명서_종류는_주민등록번호_필드가_없고_식별_필드가_필수다() {
        FieldSpec spec = DocKind.EMPLOYMENT_CERT.spec();
        assertThat(spec.fields()).noneMatch(f -> f.toLowerCase().contains("rrn"));
        assertThat(spec.fields()).containsAll(spec.required());
        DocTemplateEngine.validate("<h1>재직증명서</h1><p>{{document.no}} {{employee.name}} {{enter.name}}</p>", spec);
    }

    @Test
    void 치환한_본문으로_PDF_를_만든다() throws Exception {
        String body = DocTemplateEngine.render("<h1>Certificate</h1><p>{{employee.name}} {{employee.empNo}}</p>"
                + "<table>{{#each payslip.items}}<tr><td>{{item.name}}</td></tr>{{/each}}</table>"
                + "<p>{{sign.employer}}</p>", data(), Map.of());
        byte[] pdf = new DocPdfRenderer("").render("Doc <1>", body);
        assertThat(new String(pdf, 0, 5, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("Certificate").contains("Hong <b>&</b>").contains("E001").contains("Base")
                    .contains("Meal");
            assertThat(doc.getDocumentInformation().getTitle()).isEqualTo("Doc <1>");
        }
    }

    @Test
    void PDF_변환기는_외부_주소를_읽지_않는다() throws Exception {
        // 양식 검사를 거치지 않은 본문이라도 변환기에서 외부 이미지를 읽지 않고 PDF 를 만든다.
        byte[] pdf = new DocPdfRenderer("").render("t", "<p>A</p><img src=\"http://127.0.0.1:9/x.png\"/>");
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertThat(new PDFTextStripper().getText(doc)).contains("A");
        }
    }

    @Test
    void 한글_글꼴이_없으면_한글_PDF를_만들지_않는다() {
        assertThatThrownBy(() -> new DocPdfRenderer(List.of()).render("증명서", "<p>홍길동</p>"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("한글 글꼴");
    }

    @Test
    void 저장소_나눔고딕으로_한글_PDF를_만든다() throws Exception {
        DocPdfRenderer renderer = new DocPdfRenderer("");
        assertThat(renderer.hasFont()).isTrue();
        byte[] pdf = renderer.render("재직증명서", "<h1>재직증명서</h1><p>홍길동 <b>인사팀</b></p>");
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertThat(new PDFTextStripper().getText(doc)).contains("재직증명서").contains("홍길동").contains("인사팀");
        }
    }

    @Test
    void 글꼴_굵기는_파일_이름으로_정한다() {
        assertThat(DocPdfRenderer.weightOf("NanumGothic-Regular.ttf")).isEqualTo(400);
        assertThat(DocPdfRenderer.weightOf("NanumGothic-Bold.ttf")).isEqualTo(700);
        assertThat(DocPdfRenderer.weightOf("NanumGothic-ExtraBold.ttf")).isEqualTo(800);
        assertThat(DocPdfRenderer.weightOf("Foo_Light.ttf")).isEqualTo(300);
    }
}
