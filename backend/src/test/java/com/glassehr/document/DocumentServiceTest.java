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

import com.glassehr.document.DocumentDtos.IssueRequest;
import com.glassehr.document.DocumentDtos.VersionRequest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

class DocumentServiceTest {

    private static final String A = "AAA";
    // 2026-12-10 00:30 Asia/Seoul(UTC 로는 전날) — 발급일은 서울 날짜여야 한다.
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-09T15:30:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final String BODY = "<p>{{document.no}} {{employee.name}} {{employee.empNo}} {{enter.name}}"
            + "{{#if employee.retireDate}} RETIRED{{/if}}</p>";

    private final DocumentStore store = mock(DocumentStore.class);
    private final DocumentService service = new DocumentService(store, new DocPdfRenderer(""), CLOCK);

    private static DocumentStore.Template tpl(boolean use) {
        return new DocumentStore.Template(10L, "EMPLOYMENT_CERT", "cert", use, LocalDateTime.of(2026, 1, 1, 0, 0));
    }

    @Test
    void 발급하면_서울_날짜_버전으로_치환한_PDF_와_SHA256_를_보관한다() throws Exception {
        when(store.template(A, 10L)).thenReturn(Optional.of(tpl(true)));
        when(store.versionAt(A, 10L, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(7L, 10L, 2, BODY,
                LocalDate.of(2026, 12, 1), "admin", LocalDateTime.of(2026, 12, 1, 0, 0))));
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(new DocumentStore.EmployeeFacts(5L, "E005",
                "Kim", "Dev", LocalDate.of(2020, 3, 2), null, "Demo Co")));
        when(store.insertIssue(eq(A), anyString(), eq(10L), eq(7L), eq("EMPLOYMENT_CERT"), eq(5L), eq("bank"), any(),
                anyString(), eq("admin"), eq(LocalDateTime.of(2026, 12, 10, 0, 30)))).thenReturn(99L);
        when(store.issue(A, 99L)).thenReturn(Optional.of(new DocumentStore.Issue(99L, "DOC-20261210-X", 10L, 7L,
                "EMPLOYMENT_CERT", 5L, "E005", "Kim", "bank", "0".repeat(64), "admin",
                LocalDateTime.of(2026, 12, 10, 0, 30))));

        assertThat(service.issue(A, 10L, new IssueRequest(5L, " bank "), "admin").kindLabel()).isEqualTo("재직증명서");

        ArgumentCaptor<String> docNo = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<byte[]> pdf = ArgumentCaptor.forClass(byte[].class);
        ArgumentCaptor<String> sha = ArgumentCaptor.forClass(String.class);
        verify(store).insertIssue(eq(A), docNo.capture(), eq(10L), eq(7L), eq("EMPLOYMENT_CERT"), eq(5L), eq("bank"),
                pdf.capture(), sha.capture(), eq("admin"), any());
        assertThat(docNo.getValue()).matches("DOC-20261210-[A-Z2-9]{10}");
        assertThat(sha.getValue()).isEqualTo(DocumentService.sha256(pdf.getValue())).hasSize(64);
        try (PDDocument doc = Loader.loadPDF(pdf.getValue())) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains(docNo.getValue()).contains("Kim").contains("E005").contains("Demo Co")
                    .doesNotContain("RETIRED");
        }
    }

    @Test
    void 다른_법인_양식_사원은_404이고_사용_안_함_양식과_버전_없는_양식은_409다() {
        when(store.template(A, 10L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.issue(A, 10L, new IssueRequest(5L, null), "admin"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.versions(A, 10L)).isInstanceOf(DocumentException.class);

        when(store.template(A, 11L)).thenReturn(Optional.of(new DocumentStore.Template(11L, "EMPLOYMENT_CERT", "c",
                false, LocalDateTime.now())));
        assertThatThrownBy(() -> service.issue(A, 11L, new IssueRequest(5L, null), "admin"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));

        when(store.template(A, 12L)).thenReturn(Optional.of(new DocumentStore.Template(12L, "EMPLOYMENT_CERT", "c",
                true, LocalDateTime.now())));
        when(store.versionAt(A, 12L, TODAY)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.issue(A, 12L, new IssueRequest(5L, null), "admin"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));

        when(store.versionAt(A, 12L, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(7L, 12L, 1, BODY,
                TODAY, "admin", LocalDateTime.now())));
        when(store.employeeFacts(A, 6L, TODAY)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.issue(A, 12L, new IssueRequest(6L, null), "admin"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).insertIssue(any(), any(), anyLong(), anyLong(), any(), anyLong(), any(), any(), any(),
                any(), any());
    }

    @Test
    void 버전_저장은_양식_검사를_통과해야_하고_같은_적용시작일은_409다() {
        when(store.template(A, 10L)).thenReturn(Optional.of(tpl(true)));
        assertThatThrownBy(() -> service.createVersion(A, 10L, new VersionRequest(TODAY, "<p>{{employee.name}}</p>"), "admin"))
                .isInstanceOfSatisfying(DocumentException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("꼭 넣어야");
                });
        when(store.versionFromExists(A, 10L, TODAY)).thenReturn(true);
        assertThatThrownBy(() -> service.createVersion(A, 10L, new VersionRequest(TODAY, BODY), "admin"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).insertVersion(any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 진위_확인은_이_법인_발급_기록의_SHA256_와_비교한다() {
        byte[] file = "%PDF-fake".getBytes();
        String sha = DocumentService.sha256(file);
        when(store.issueBySha(A, sha)).thenReturn(Optional.empty());
        assertThat(service.verify(A, file).valid()).isFalse();
        when(store.issueBySha(A, sha)).thenReturn(Optional.of(new DocumentStore.Issue(1L, "DOC-1", 10L, 7L,
                "EMPLOYMENT_CERT", 5L, "E005", "Kim", null, sha, "admin", LocalDateTime.now())));
        assertThat(service.verify(A, file).issue().docNo()).isEqualTo("DOC-1");
        assertThatThrownBy(() -> service.verify(A, new byte[0])).isInstanceOf(DocumentException.class);
    }

    @Test
    void 등록되지_않은_문서_종류로_양식을_만들_수_없다() {
        assertThatThrownBy(() -> service.createTemplate(A, new DocumentDtos.TemplateCreateRequest("NO_SUCH_KIND", "x"), "admin"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
