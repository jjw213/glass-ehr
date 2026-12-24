package com.glassehr.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.document.DocTemplateEngine.ImageMark;
import com.glassehr.document.DocTemplateEngine.TemplateException;
import com.glassehr.document.DocumentDtos.IssueRequest;
import com.glassehr.document.DocumentDtos.SelfIssueRequest;
import com.glassehr.tenant.EnterImageService;
import com.glassehr.tenant.EnterImageStore;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.form.PDFormXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 증명서·인사기록카드의 법인 로고·직인(#371). 법인·사원·이미지는 가짜 값. */
class DocCompanyImageTest {

    private static final String A = "AAA";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 10, 10, 0);

    private final DocumentStore store = mock(DocumentStore.class);
    private final AtomicReference<Map<String, ImageMark>> current = new AtomicReference<>(Map.of());
    private final DocumentService service = new DocumentService(store, new DocPdfRenderer(""),
            (enterCd, kind, selfIssued, date) -> current.get(), CLOCK);

    // ---------------------------------------------------------------- 준비

    private static byte[] png(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static ImageMark mark(int w, int h) throws Exception {
        return new ImageMark("image/png", Base64.getEncoder().encodeToString(png(w, h)));
    }

    private void certTemplate(DocKind kind) {
        when(store.template(A, 20L)).thenReturn(Optional.of(new DocumentStore.Template(20L, kind.name(), "기본", true, AT)));
        when(store.versionAt(A, 20L, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(30L, 20L, 1,
                kind.defaultBody(), DocumentService.DEFAULT_FROM, "u1", AT)));
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(new DocumentStore.EmployeeFacts(5L, "E005",
                "예시사원", "개발팀", LocalDate.of(2020, 3, 2), null, "예시회사", "대리", "시험 업무")));
        when(store.insertIssue(eq(A), anyString(), eq(20L), eq(30L), eq(kind.name()), eq(5L), any(), any(),
                anyString(), eq("u1"), eq(AT))).thenReturn(99L);
        when(store.issue(A, 99L)).thenReturn(Optional.of(new DocumentStore.Issue(99L, "DOC-20261210-X", 20L, 30L,
                kind.name(), 5L, "E005", "예시사원", null, "0".repeat(64), "u1", AT)));
    }

    private List<byte[]> issuedPdfs(int times) {
        ArgumentCaptor<byte[]> pdf = ArgumentCaptor.forClass(byte[].class);
        verify(store, org.mockito.Mockito.times(times)).insertIssue(eq(A), anyString(), anyLong(), anyLong(),
                anyString(), eq(5L), any(), pdf.capture(), anyString(), any(), any());
        return pdf.getAllValues();
    }

    /** PDF 에 그려진 이미지의 가로×세로 목록. */
    private static List<String> images(byte[] pdf) throws Exception {
        List<String> out = new ArrayList<>();
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            for (PDPage page : doc.getPages()) {
                collect(page.getResources(), out);
            }
        }
        return out;
    }

    private static void collect(PDResources res, List<String> out) throws Exception {
        if (res == null) {
            return;
        }
        for (COSName name : res.getXObjectNames()) {
            PDXObject x = res.getXObject(name);
            if (x instanceof PDImageXObject img) {
                out.add(img.getWidth() + "x" + img.getHeight());
            } else if (x instanceof PDFormXObject form) {
                collect(form.getResources(), out);
            }
        }
    }

    private static String text(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc).replaceAll("[ \\t]+", " ");
        }
    }

    // ---------------------------------------------------------------- 엔진

    @Test
    void 이미지_칸은_검증한_data_URI_img_로만_그리고_없으면_빈_자리다() throws Exception {
        String body = "<div>{{company.logo}}</div><p>{{enter.name}} {{company.seal}}</p>";
        DocTemplateEngine.validate(body, new DocTemplateEngine.FieldSpec(Set.of("enter.name"), Map.of(), Set.of(),
                Set.of(), Set.of("logo", "seal")));
        ImageMark logo = mark(4, 2);

        String out = DocTemplateEngine.render(body, Map.of("enter.name", "예시회사"), Map.of(), Map.of("logo", logo));

        assertThat(out).contains("<img class=\"doc-image doc-image--logo\" alt=\"회사 로고\" src=\"data:image/png;base64,"
                + logo.base64() + "\"/>");
        assertThat(out).contains("<span class=\"doc-image doc-image--seal doc-image--empty\"></span>");
        DocTemplateEngine.checkXhtml(out);
    }

    @Test
    void 형식이_다르거나_base64_가_아닌_이미지는_거부한다() {
        String body = "<p>{{company.logo}}</p>";
        assertThatThrownBy(() -> DocTemplateEngine.render(body, Map.of(), Map.of(),
                Map.of("logo", new ImageMark("image/svg+xml", "AAAA")))).isInstanceOf(TemplateException.class);
        assertThatThrownBy(() -> DocTemplateEngine.render(body, Map.of(), Map.of(),
                Map.of("logo", new ImageMark("image/png", "AA\" onload=\"x")))).isInstanceOf(TemplateException.class);
    }

    @Test
    void 이미지_칸이_없는_문서_종류의_양식에는_법인_이미지_변수를_쓸_수_없다() {
        String body = DocKind.LEAVE_PROMO_SECOND.defaultBody() + "<p>{{company.seal}}</p>";
        assertThatThrownBy(() -> DocTemplateEngine.validate(body, DocKind.LEAVE_PROMO_SECOND.spec()))
                .isInstanceOf(TemplateException.class).hasMessageContaining("{{company.seal}}");
    }

    @Test
    void 증명서와_인사기록카드_기본_양식에_로고와_직인_자리가_있다() {
        for (DocKind k : List.of(DocKind.EMPLOYMENT_CERT, DocKind.CAREER_CERT, DocKind.USE_CERT, DocKind.HR_CARD)) {
            assertThat(k.defaultBody()).as(k.name()).contains("{{company.logo}}").contains("{{company.seal}}");
            assertThat(k.logoSetting()).as(k.name()).isNotNull();
            assertThat(k.sealSetting()).as(k.name()).isNotNull();
        }
    }

    @Test
    void 변수_목록에_법인_이미지_변수가_보인다() {
        var kinds = service.kinds();
        assertThat(kinds.stream().filter(k -> k.kind().equals("EMPLOYMENT_CERT")).findFirst().orElseThrow()
                .imageFields()).containsExactly("company.logo", "company.seal");
        assertThat(kinds.stream().filter(k -> k.kind().equals("LABOR_CONTRACT")).findFirst().orElseThrow()
                .imageFields()).isEmpty();
    }

    // ---------------------------------------------------------------- PDF

    @Test
    void 로고와_직인이_있는_법인의_재직증명서_PDF_에_두_이미지가_들어간다() throws Exception {
        certTemplate(DocKind.EMPLOYMENT_CERT);
        current.set(Map.of("logo", mark(40, 20), "seal", mark(30, 30)));

        service.issue(A, 20L, new IssueRequest(5L, "은행 제출"), "u1");

        byte[] pdf = issuedPdfs(1).get(0);
        assertThat(images(pdf)).containsExactlyInAnyOrder("40x20", "30x30");
        assertThat(text(pdf)).contains("재 직 증 명 서").contains("예시회사");
    }

    @Test
    void 이미지가_없는_법인의_PDF_도_빈_자리로_정상_출력된다() throws Exception {
        certTemplate(DocKind.CAREER_CERT);

        service.issue(A, 20L, new IssueRequest(5L, null), "u1");

        byte[] pdf = issuedPdfs(1).get(0);
        assertThat(images(pdf)).isEmpty();
        assertThat(text(pdf)).contains("경 력 증 명 서").contains("예시사원").contains("예시회사");
    }

    @Test
    void 로고를_바꿔도_이전_발급본은_발급_당시_로고_그대로다() throws Exception {
        certTemplate(DocKind.EMPLOYMENT_CERT);
        current.set(Map.of("logo", mark(40, 20)));
        service.issue(A, 20L, new IssueRequest(5L, null), "u1");

        current.set(Map.of("logo", mark(25, 25))); // 로고 바꾸기
        service.issue(A, 20L, new IssueRequest(5L, null), "u1");

        List<byte[]> pdfs = issuedPdfs(2);
        assertThat(images(pdfs.get(0))).containsExactly("40x20");
        assertThat(images(pdfs.get(1))).containsExactly("25x25");
        // 내려받기는 다시 그리지 않고 보관한 발급본을 그대로 준다
        when(store.issuePdf(A, 99L)).thenReturn(Optional.of(pdfs.get(0)));
        assertThat(images(service.download(A, 99L).pdf())).containsExactly("40x20");
    }

    @Test
    void 셀프_발급이면_셀프_발급_여부를_넘긴다() throws Exception {
        List<Boolean> selfFlags = new ArrayList<>();
        DocumentService s = new DocumentService(store, new DocPdfRenderer(""), (e, k, self, d) -> {
            selfFlags.add(self);
            return Map.of();
        }, CLOCK);
        when(store.activeTemplateId(A, "EMPLOYMENT_CERT")).thenReturn(Optional.of(20L));
        certTemplate(DocKind.EMPLOYMENT_CERT);

        s.selfIssue(A, 5L, new SelfIssueRequest("EMPLOYMENT_CERT", null), "u1");
        s.issue(A, 20L, new IssueRequest(5L, null), "u1");

        assertThat(selfFlags).containsExactly(true, false);
    }

    @Test
    void 인사기록카드_출력에도_로고가_들어간다() throws Exception {
        current.set(Map.of("logo", mark(40, 20)));
        when(store.activeTemplateId(A, "HR_CARD")).thenReturn(Optional.of(20L));
        when(store.template(A, 20L)).thenReturn(Optional.of(new DocumentStore.Template(20L, "HR_CARD", "기본", true, AT)));
        when(store.versionAt(A, 20L, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(30L, 20L, 1,
                DocKind.HR_CARD.defaultBody(), DocumentService.DEFAULT_FROM, "u1", AT)));
        Map<String, Object> card = new HashMap<>(Map.of("employee.name", "예시사원", "employee.empNo", "E005",
                "enter.name", "예시회사"));

        byte[] pdf = service.renderUnstored(A, DocKind.HR_CARD, List.of(card), "인사기록카드", "u1");

        assertThat(images(pdf)).containsExactly("40x20");
        assertThat(text(pdf)).contains("인 사 기 록 카 드");
    }

    // ---------------------------------------------------------------- 이전 기본 양식

    /** #371 이전 재직증명서 기본 양식 본문(그때 코드 그대로). */
    private static final String OLD_EMPLOYMENT_CERT =
            "<h1 style=\"text-align: center; letter-spacing: 8pt;\">재 직 증 명 서</h1>"
            + "<table border=\"1\" cellpadding=\"6\">"
            + "<tr><th>성명</th><td>{{employee.name}}</td></tr>"
            + "<tr><th>사원번호</th><td>{{employee.empNo}}</td></tr>"
            + "{{#if employee.deptName}}<tr><th>소속</th><td>{{employee.deptName}}</td></tr>{{/if}}"
            + "{{#if employee.position}}<tr><th>직위</th><td>{{employee.position}}</td></tr>{{/if}}"
            + "<tr><th>입사일</th><td>{{employee.hireDate}}</td></tr>"
            + "{{#if document.purpose}}<tr><th>용도</th><td>{{document.purpose}}</td></tr>{{/if}}"
            + "</table>"
            + "<p>위 사람은 현재 당사에 재직하고 있음을 증명합니다.</p>"
            + "<p style=\"text-align: center;\">{{document.issueDate}}</p>"
            + "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}}</p>"
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}}</p>";

    @Test
    void 이전_기본_양식_본문은_이미지_칸을_넣기_전_본문과_같다() {
        assertThat(DocKind.EMPLOYMENT_CERT.legacyDefaultBody()).isEqualTo(OLD_EMPLOYMENT_CERT);
        assertThat(DocKind.HR_CARD.legacyDefaultBody()).doesNotContain("company.")
                .endsWith("<p style=\"font-size: 8pt;\">{{enter.name}} · 출력일 {{document.issueDate}}"
                        + " · 출력자 {{document.printedBy}}</p>");
        assertThat(DocKind.LABOR_CONTRACT.legacyDefaultBody()).isNull();
    }

    private static DocumentStore.Version ver(long id, String body, LocalDate from) {
        return new DocumentStore.Version(id, 20L, (int) id, body, from, "u1", AT);
    }

    @Test
    void 이전_기본_양식을_그대로_쓰는_법인은_오늘부터_이미지_칸이_든_새_버전으로_발급한다() throws Exception {
        certTemplate(DocKind.EMPLOYMENT_CERT);
        DocumentStore.Version old = ver(30L, OLD_EMPLOYMENT_CERT, DocumentService.DEFAULT_FROM);
        when(store.versionAt(A, 20L, TODAY)).thenReturn(Optional.of(old), Optional.of(old),
                Optional.of(ver(30L, DocKind.EMPLOYMENT_CERT.defaultBody(), TODAY)));
        current.set(Map.of("logo", mark(40, 20)));

        service.issue(A, 20L, new IssueRequest(5L, null), "u1");

        verify(store).insertVersion(A, 20L, DocKind.EMPLOYMENT_CERT.defaultBody(), TODAY, "u1", AT);
        assertThat(images(issuedPdfs(1).get(0))).containsExactly("40x20");
    }

    @Test
    void 고객사가_고친_양식에는_새_버전을_넣지_않는다() {
        certTemplate(DocKind.EMPLOYMENT_CERT);
        when(store.versionAt(A, 20L, TODAY)).thenReturn(Optional.of(ver(30L,
                OLD_EMPLOYMENT_CERT.replace("재 직 증 명 서", "재직증명서"), DocumentService.DEFAULT_FROM)));

        service.issue(A, 20L, new IssueRequest(5L, null), "u1");

        verify(store, never()).insertVersion(anyString(), anyLong(), anyString(), any(), anyString(), any());
    }

    @Test
    void 인사기록카드도_이전_기본_양식이면_새_버전을_넣는다() {
        when(store.activeTemplateId(A, "HR_CARD")).thenReturn(Optional.of(20L));
        when(store.template(A, 20L)).thenReturn(Optional.of(new DocumentStore.Template(20L, "HR_CARD", "기본", true, AT)));
        DocumentStore.Version old = ver(30L, DocKind.HR_CARD.legacyDefaultBody(), DocumentService.DEFAULT_FROM);
        when(store.versionAt(A, 20L, TODAY)).thenReturn(Optional.of(old), Optional.of(old),
                Optional.of(ver(31L, DocKind.HR_CARD.defaultBody(), TODAY)));

        service.renderUnstored(A, DocKind.HR_CARD, List.of(new HashMap<>(Map.of("employee.name", "예시사원",
                "employee.empNo", "E005", "enter.name", "예시회사"))), "인사기록카드", "u1");

        verify(store).insertVersion(A, 20L, DocKind.HR_CARD.defaultBody(), TODAY, "u1", AT);
    }

    // ---------------------------------------------------------------- 법인 설정

    private final EnterImageService imageService = mock(EnterImageService.class);
    private final EnterSettingService settings = mock(EnterSettingService.class);
    private final DocCompanyImages resolver = new DocCompanyImages(imageService, settings);

    private void setting(EnterSettingKey key, int value) {
        when(settings.value(A, key, TODAY)).thenReturn(value);
    }

    private void bothImages() throws Exception {
        when(imageService.find(A, EnterImageService.Kind.LOGO))
                .thenReturn(Optional.of(new EnterImageStore.Content("image/png", png(4, 2))));
        when(imageService.find(A, EnterImageService.Kind.SEAL))
                .thenReturn(Optional.of(new EnterImageStore.Content("image/jpeg", png(3, 3))));
    }

    @Test
    void 설정이_켜진_칸에만_등록된_이미지를_넣는다() throws Exception {
        bothImages();
        setting(EnterSettingKey.DOC_LOGO_EMPLOYMENT_CERT, 1);
        setting(EnterSettingKey.DOC_SEAL_EMPLOYMENT_CERT, 1);
        setting(EnterSettingKey.DOC_LOGO_HR_CARD, 1);
        setting(EnterSettingKey.DOC_SEAL_HR_CARD, 0);

        assertThat(resolver.of(A, DocKind.EMPLOYMENT_CERT, false, TODAY)).containsOnlyKeys("logo", "seal");
        assertThat(resolver.of(A, DocKind.EMPLOYMENT_CERT, false, TODAY).get("seal").mimeType()).isEqualTo("image/jpeg");
        assertThat(resolver.of(A, DocKind.HR_CARD, false, TODAY)).containsOnlyKeys("logo");
        assertThat(resolver.of(A, DocKind.LABOR_CONTRACT, false, TODAY)).isEmpty();
    }

    @Test
    void 셀프_발급_직인_포함을_끄면_셀프_발급에만_직인을_뺀다() throws Exception {
        bothImages();
        setting(EnterSettingKey.DOC_LOGO_CAREER_CERT, 1);
        setting(EnterSettingKey.DOC_SEAL_CAREER_CERT, 1);
        setting(EnterSettingKey.DOC_SEAL_SELF_ISSUE, 0);

        assertThat(resolver.of(A, DocKind.CAREER_CERT, true, TODAY)).containsOnlyKeys("logo");
        assertThat(resolver.of(A, DocKind.CAREER_CERT, false, TODAY)).containsOnlyKeys("logo", "seal");
    }

    @Test
    void 직인_켬인데_직인_이미지가_없으면_직인만_뺀다() throws Exception {
        when(imageService.find(A, EnterImageService.Kind.LOGO))
                .thenReturn(Optional.of(new EnterImageStore.Content("image/png", png(4, 2))));
        when(imageService.find(A, EnterImageService.Kind.SEAL)).thenReturn(Optional.empty());
        setting(EnterSettingKey.DOC_LOGO_USE_CERT, 1);
        setting(EnterSettingKey.DOC_SEAL_USE_CERT, 1);

        assertThat(resolver.of(A, DocKind.USE_CERT, false, TODAY)).containsOnlyKeys("logo");
    }

    @Test
    void 로고_표시를_끄면_이미지를_읽지_않는다() {
        setting(EnterSettingKey.DOC_LOGO_EMPLOYMENT_CERT, 0);
        setting(EnterSettingKey.DOC_SEAL_EMPLOYMENT_CERT, 0);

        assertThat(resolver.of(A, DocKind.EMPLOYMENT_CERT, false, TODAY)).isEmpty();
        verify(imageService, never()).find(any(), any());
    }
}
