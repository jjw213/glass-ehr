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
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** 연차 사용 촉진 1차·2차 통지문 양식(#303). 사원·법인·날짜는 가짜 값(2099년). */
class LeavePromoNoticeTemplateTest {

    private static final String A = "AAA";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2099-07-05T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDate TODAY = LocalDate.of(2099, 7, 5);
    private static final LocalDateTime AT = LocalDateTime.of(2099, 7, 5, 10, 0);

    private final DocumentStore store = mock(DocumentStore.class);
    private final DocumentService service = new DocumentService(store, new DocPdfRenderer(""), CLOCK);

    private void template(long id, DocKind kind, boolean use, String body) {
        when(store.template(A, id)).thenReturn(Optional.of(new DocumentStore.Template(id, kind.name(), "양식" + id, use,
                AT)));
        when(store.versionAt(A, id, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(id + 100, id, 1, body,
                DocumentService.DEFAULT_FROM, "u1", AT)));
    }

    private void stubIssue() {
        when(store.employeeFacts(A, 5L, TODAY)).thenReturn(Optional.of(new DocumentStore.EmployeeFacts(5L, "E005",
                "예시사원", "개발팀", LocalDate.of(2090, 1, 1), null, "예시회사", null, null)));
        when(store.insertIssue(eq(A), anyString(), anyLong(), anyLong(), anyString(), anyLong(), any(), any(),
                anyString(), anyString(), any())).thenReturn(900L);
        when(store.issue(A, 900L)).thenReturn(Optional.of(new DocumentStore.Issue(900L, "DOC-1", 20L, 120L,
                "LEAVE_PROMO_FIRST", 5L, "E005", "예시사원", null, "0".repeat(64), "hr1", AT)));
    }

    private static Map<String, Object> first() {
        Map<String, Object> m = new HashMap<>();
        m.put("promo.useEndDate", LocalDate.of(2099, 12, 31));
        m.put("promo.unusedDays", "12");
        m.put("promo.replyDays", 10);
        m.put("promo.secondDeadline", LocalDate.of(2099, 10, 31));
        m.put("promo.noticeFrom", LocalDate.of(2099, 7, 1));
        m.put("promo.noticeTo", LocalDate.of(2099, 7, 10));
        return m;
    }

    private static String text(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc).replaceAll("\\s+", " ");
        }
    }

    @Test
    void 법인_양식이_없으면_기본_1차_양식을_만들어_미사용_일수와_기한을_적은_PDF를_보관한다() throws Exception {
        DocKind k = DocKind.LEAVE_PROMO_FIRST;
        when(store.activeTemplateId(A, k.name())).thenReturn(Optional.empty());
        when(store.templateOfKindExists(A, k.name())).thenReturn(false);
        when(store.insertTemplate(A, k.name(), "기본 " + k.label(), "hr1", AT)).thenReturn(20L);
        template(20L, k, true, k.defaultBody());
        stubIssue();

        assertThat(service.issueLeavePromoNotice(A, k, null, 5L, first(), "hr1").issueId()).isEqualTo(900L);

        verify(store).insertVersion(A, 20L, k.defaultBody(), DocumentService.DEFAULT_FROM, "hr1", AT);
        ArgumentCaptor<byte[]> pdf = ArgumentCaptor.forClass(byte[].class);
        verify(store).insertIssue(eq(A), anyString(), eq(20L), eq(120L), eq("LEAVE_PROMO_FIRST"), eq(5L), any(),
                pdf.capture(), anyString(), eq("hr1"), eq(AT));
        assertThat(text(pdf.getValue())).contains("예시사원").contains("12일").contains("2099-12-31")
                .contains("10일").contains("2099-10-31").contains("예시회사").contains("근로기준법 제61조");
    }

    @Test
    void 기본_2차_양식은_지정한_사용_시기를_적는다() throws Exception {
        DocKind k = DocKind.LEAVE_PROMO_SECOND;
        template(21L, k, true, k.defaultBody());
        stubIssue();
        Map<String, Object> m = new HashMap<>();
        m.put("promo.useEndDate", LocalDate.of(2099, 12, 31));
        m.put("promo.unusedDays", "2");
        m.put("promo.useDates", "2099-09-01, 2099-09-02");
        service.issueLeavePromoNotice(A, k, 21L, 5L, m, "hr1");
        ArgumentCaptor<byte[]> pdf = ArgumentCaptor.forClass(byte[].class);
        verify(store).insertIssue(eq(A), anyString(), eq(21L), anyLong(), eq("LEAVE_PROMO_SECOND"), eq(5L), any(),
                pdf.capture(), anyString(), anyString(), any());
        assertThat(text(pdf.getValue())).contains("2099-09-01, 2099-09-02").contains("2일").contains("사용 시기 지정");
    }

    @Test
    void 설정에서_고른_양식이_다른_종류이거나_사용_안_함이면_409_다른_법인_양식은_404() {
        template(30L, DocKind.LEAVE_PROMO_SECOND, true, DocKind.LEAVE_PROMO_SECOND.defaultBody());
        template(31L, DocKind.LEAVE_PROMO_FIRST, false, DocKind.LEAVE_PROMO_FIRST.defaultBody());
        when(store.template(A, 32L)).thenReturn(Optional.empty());
        for (long id : new long[] {30L, 31L}) {
            assertThatThrownBy(() -> service.issueLeavePromoNotice(A, DocKind.LEAVE_PROMO_FIRST, id, 5L, first(), "hr1"))
                    .isInstanceOfSatisfying(DocumentException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        }
        assertThatThrownBy(() -> service.issueLeavePromoNotice(A, DocKind.LEAVE_PROMO_FIRST, 32L, 5L, first(), "hr1"))
                .isInstanceOfSatisfying(DocumentException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).insertIssue(any(), any(), anyLong(), anyLong(), any(), anyLong(), any(), any(), any(),
                any(), any());
    }

    @Test
    void 통지문은_일반_증명서_발급으로_만들지_않는다() {
        template(20L, DocKind.LEAVE_PROMO_FIRST, true, DocKind.LEAVE_PROMO_FIRST.defaultBody());
        assertThatThrownBy(() -> service.issue(A, 20L, new IssueRequest(5L, null), "u1"))
                .isInstanceOfSatisfying(DocumentException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 필수_항목을_뺀_양식은_저장할_수_없다() {
        // 근로기준법 제61조: 미사용 일수·사용기간 끝·회신 기한(1차), 지정한 사용 시기(2차)는 통지문에서 뺄 수 없다
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}} {{enter.name}} {{document.no}}</p>",
                DocKind.LEAVE_PROMO_FIRST.spec())).isInstanceOf(Exception.class);
        assertThatThrownBy(() -> DocTemplateEngine.validate("<p>{{employee.name}} {{enter.name}} {{document.no}}"
                + " {{promo.useEndDate}} {{promo.unusedDays}}</p>", DocKind.LEAVE_PROMO_SECOND.spec()))
                .isInstanceOf(Exception.class);
    }
}
