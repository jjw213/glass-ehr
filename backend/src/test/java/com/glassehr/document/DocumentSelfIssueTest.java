package com.glassehr.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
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
import com.glassehr.document.DocumentDtos.SelfIssueRequest;
import com.glassehr.document.DocumentService.CertRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** 재직·경력증명서 셀프 발급·기본 양식·사용증명서 발급(#222). 사원·법인은 가짜 값. */
class DocumentSelfIssueTest {

    private static final String A = "AAA";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 10, 10, 0);

    private final DocumentStore store = mock(DocumentStore.class);
    private final DocumentService service = new DocumentService(store, new DocPdfRenderer(""), CLOCK);

    private static DocumentStore.EmployeeFacts emp(LocalDate retire) {
        return new DocumentStore.EmployeeFacts(5L, "E005", "예시사원", "개발팀", LocalDate.of(2020, 3, 2), retire,
                "예시회사", "대리 / 팀장", "시험 업무");
    }

    /** 템플릿 20 이 없다가 기본 양식으로 생기는 흐름을 준비한다. */
    private void noTemplateYet(DocKind kind) {
        when(store.activeTemplateId(A, kind.name())).thenReturn(Optional.empty());
        when(store.templateOfKindExists(A, kind.name())).thenReturn(false);
        when(store.insertTemplate(A, kind.name(), "기본 " + kind.label(), "u1", AT)).thenReturn(20L);
        when(store.template(A, 20L)).thenReturn(Optional.of(new DocumentStore.Template(20L, kind.name(),
                "기본 " + kind.label(), true, AT)));
        when(store.versionAt(A, 20L, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(30L, 20L, 1,
                kind.defaultBody(), DocumentService.DEFAULT_FROM, "u1", AT)));
        when(store.insertIssue(eq(A), anyString(), eq(20L), eq(30L), eq(kind.name()), eq(5L), any(), any(),
                anyString(), eq("u1"), eq(AT))).thenReturn(99L);
        when(store.issue(A, 99L)).thenReturn(Optional.of(new DocumentStore.Issue(99L, "DOC-20261210-X", 20L, 30L,
                kind.name(), 5L, "E005", "예시사원", "은행 제출", "0".repeat(64), "u1", AT)));
    }

    private String issuedText() throws Exception {
        ArgumentCaptor<byte[]> pdf = ArgumentCaptor.forClass(byte[].class);
        verify(store).insertIssue(eq(A), anyString(), anyLong(), anyLong(), anyString(), eq(5L), any(), pdf.capture(),
                anyString(), any(), any());
        try (PDDocument doc = Loader.loadPDF(pdf.getValue())) {
            // 제목의 letter-spacing 때문에 글꼴 폭에 따라 추출 공백 수가 달라져 연속 공백을 하나로 맞춘다
            return new PDFTextStripper().getText(doc).replaceAll("[ \\t]+", " ");
        }
    }

    @Test
    void 기본_양식은_모두_양식_검사를_통과한다() {
        for (DocKind k : DocKind.values()) {
            assertThatCode(() -> DocTemplateEngine.validate(k.defaultBody(), k.spec())).as(k.name())
                    .doesNotThrowAnyException();
        }
    }

    @Test
    void 양식이_없으면_기본_양식을_만들어_재직증명서를_발급한다() throws Exception {
        noTemplateYet(DocKind.EMPLOYMENT_CERT);
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(emp(null)));

        var v = service.selfIssue(A, 5L, new SelfIssueRequest("EMPLOYMENT_CERT", " 은행 제출 "), "u1");

        assertThat(v.docNo()).isEqualTo("DOC-20261210-X");
        verify(store).lockEnter(A);
        verify(store).insertVersion(A, 20L, DocKind.EMPLOYMENT_CERT.defaultBody(), DocumentService.DEFAULT_FROM, "u1", AT);
        verify(store).insertIssue(eq(A), anyString(), eq(20L), eq(30L), eq("EMPLOYMENT_CERT"), eq(5L), eq("은행 제출"),
                any(), anyString(), eq("u1"), eq(AT));
        assertThat(issuedText()).contains("재 직 증 명 서").contains("예시사원").contains("개발팀").contains("대리 / 팀장")
                .contains("은행 제출").contains("예시회사");
    }

    @Test
    void 경력증명서는_퇴직자도_발급하고_재직_중이면_근무_기간_끝을_현재로_적는다() throws Exception {
        noTemplateYet(DocKind.CAREER_CERT);
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(emp(LocalDate.of(2026, 12, 31))));
        service.selfIssue(A, 5L, new SelfIssueRequest("CAREER_CERT", "이직"), "u1");
        assertThat(issuedText()).contains("2020-03-02 ~ 현재").contains("시험 업무");
    }

    @Test
    void 일반_발급으로_사용증명서를_발급할_수_없다() {
        when(store.template(A, 20L)).thenReturn(Optional.of(
                new DocumentStore.Template(20L, "USE_CERT", "사용증명서", true, AT)));
        assertThatThrownBy(() -> service.issue(A, 20L, new IssueRequest(5L, "은행"), "u1"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(store, never()).versionAt(any(), anyLong(), any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"EMPLOYMENT_CERT", "CAREER_CERT"})
    void 셀프_발급은_입사_전에는_거부하고_입사_당일부터_허용한다(String kind) {
        var req = new SelfIssueRequest(kind, "은행");
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(
                new DocumentStore.EmployeeFacts(5L, "E005", "예시사원", "개발팀", TODAY.plusDays(1), null, "예시회사")));
        assertThatThrownBy(() -> service.selfIssue(A, 5L, req, "u1"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).activeTemplateId(any(), any());

        noTemplateYet(DocKind.valueOf(kind));
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(
                new DocumentStore.EmployeeFacts(5L, "E005", "예시사원", "개발팀", TODAY, null, "예시회사")));
        assertThat(service.selfIssue(A, 5L, req, "u1").docNo()).isEqualTo("DOC-20261210-X");
    }

    @Test
    void 퇴직자는_재직증명서를_발급할_수_없고_셀프_발급_종류가_아니면_400이다() {
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(emp(LocalDate.of(2026, 12, 9))));
        assertThatThrownBy(() -> service.selfIssue(A, 5L, new SelfIssueRequest("EMPLOYMENT_CERT", "은행"), "u1"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.selfIssue(A, 5L, new SelfIssueRequest("USE_CERT", "은행"), "u1"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.selfIssue(A, 5L, new SelfIssueRequest("PAYSLIP", "은행"), "u1"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(store, never()).insertIssue(any(), any(), anyLong(), anyLong(), any(), anyLong(), any(), any(), any(),
                any(), any());
    }

    @Test
    void 양식을_모두_사용_안_함으로_바꿨으면_기본_양식을_되살리지_않고_409다() {
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(emp(null)));
        when(store.activeTemplateId(A, "EMPLOYMENT_CERT")).thenReturn(Optional.empty());
        when(store.templateOfKindExists(A, "EMPLOYMENT_CERT")).thenReturn(true);
        assertThatThrownBy(() -> service.selfIssue(A, 5L, new SelfIssueRequest("EMPLOYMENT_CERT", "은행"), "u1"))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).insertTemplate(any(), any(), any(), any(), any());
    }

    @Test
    void 법인에_양식이_있으면_그_양식으로_발급한다() {
        when(store.activeTemplateId(A, "EMPLOYMENT_CERT")).thenReturn(Optional.of(10L));
        when(store.template(A, 10L)).thenReturn(Optional.of(new DocumentStore.Template(10L, "EMPLOYMENT_CERT", "우리 양식",
                true, AT)));
        when(store.versionAt(A, 10L, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(7L, 10L, 3,
                "<p>{{employee.name}} {{enter.name}} {{document.no}}</p>", TODAY, "admin", AT)));
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(emp(null)));
        when(store.insertIssue(eq(A), anyString(), eq(10L), eq(7L), any(), eq(5L), any(), any(), anyString(), any(),
                any())).thenReturn(98L);
        when(store.issue(A, 98L)).thenReturn(Optional.of(new DocumentStore.Issue(98L, "DOC-1", 10L, 7L,
                "EMPLOYMENT_CERT", 5L, "E005", "예시사원", "은행", "0".repeat(64), "u1", AT)));
        service.selfIssue(A, 5L, new SelfIssueRequest("EMPLOYMENT_CERT", "은행"), "u1");
        verify(store, never()).lockEnter(any());
        verify(store, never()).insertTemplate(any(), any(), any(), any(), any());
    }

    @Test
    void 근로계약서는_내_발급_기록에서_제외하고_직접_내려받기도_차단한다() {
        var contract = new DocumentStore.Issue(98L, "DOC-1", 20L, 30L, "LABOR_CONTRACT", 5L,
                "E005", "예시사원", null, "0".repeat(64), "u1", AT);
        var cert = new DocumentStore.Issue(99L, "DOC-2", 21L, 31L, "EMPLOYMENT_CERT", 5L,
                "E005", "예시사원", null, "0".repeat(64), "u1", AT);
        when(store.issues(A, 5L)).thenReturn(List.of(contract, cert));
        when(store.issue(A, 98L)).thenReturn(Optional.of(contract));

        assertThat(service.myIssues(A, 5L)).extracting(DocumentDtos.IssueView::issueId).containsExactly(99L);
        assertThatThrownBy(() -> service.myDownload(A, 5L, 98L))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).issuePdf(A, 98L);
    }

    @Test
    void 내_문서_내려받기는_본인_문서만이고_다른_사원_문서는_404다() {
        when(store.issue(A, 99L)).thenReturn(Optional.of(new DocumentStore.Issue(99L, "DOC-1", 20L, 30L,
                "EMPLOYMENT_CERT", 5L, "E005", "예시사원", null, "0".repeat(64), "u1", AT)));
        when(store.issuePdf(A, 99L)).thenReturn(Optional.of(new byte[] {1}));
        assertThat(service.myDownload(A, 5L, 99L).pdf()).containsExactly(1);
        assertThatThrownBy(() -> service.myDownload(A, 6L, 99L))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        when(store.issue(A, 100L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.myDownload(A, 5L, 100L))
                .isInstanceOfSatisfying(DocumentException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 사용증명서는_넘겨받은_기재_항목만_적는다() throws Exception {
        noTemplateYet(DocKind.USE_CERT);
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(emp(LocalDate.of(2026, 11, 30))));
        service.issueUseCertificate(A, 5L, LocalDate.of(2026, 12, 1),
                List.of(new CertRow("사용 기간", "2020-03-02 ~ 2026-11-30"), new CertRow("업무 종류", "시험 업무")), null, "u1");
        assertThat(issuedText()).contains("사 용 증 명 서").contains("사용 기간").contains("2020-03-02 ~ 2026-11-30")
                .contains("업무 종류").contains("2026-12-01").doesNotContain("지위").doesNotContain("임금")
                .doesNotContain("대리");
    }

    @Test
    void 사용증명서_양식은_기재_항목_표를_뺄_수_없다() {
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}} {{enter.name}} {{document.no}}</p>",
                DocKind.USE_CERT.spec()))
                .isInstanceOf(DocTemplateEngine.TemplateException.class).hasMessageContaining("cert.rows");
    }
}
