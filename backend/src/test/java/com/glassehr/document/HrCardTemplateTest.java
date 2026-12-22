package com.glassehr.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 인사기록카드 기본 양식 렌더링(#295). 사원·법인은 가짜 값. */
class HrCardTemplateTest {

    private static final String A = "AAA";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-10T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 10);
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 10, 10, 0);

    private final DocumentStore store = mock(DocumentStore.class);
    private final DocumentService service = new DocumentService(store, new DocPdfRenderer(""), CLOCK);

    private void noTemplateYet() {
        DocKind k = DocKind.HR_CARD;
        when(store.activeTemplateId(A, k.name())).thenReturn(Optional.empty());
        when(store.templateOfKindExists(A, k.name())).thenReturn(false);
        when(store.insertTemplate(A, k.name(), "기본 인사기록카드", "u1", AT)).thenReturn(20L);
        when(store.template(A, 20L)).thenReturn(Optional.of(new DocumentStore.Template(20L, k.name(),
                "기본 인사기록카드", true, AT)));
        when(store.versionAt(A, 20L, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(30L, 20L, 1,
                k.defaultBody(), DocumentService.DEFAULT_FROM, "u1", AT)));
    }

    private static Map<String, Object> card(String name, String empNo, String rrn) {
        Map<String, Object> d = new HashMap<>();
        d.put("enter.name", "예시회사");
        d.put("document.issueDate", TODAY);
        d.put("document.printedBy", "u1");
        d.put("employee.name", name);
        d.put("employee.empNo", empNo);
        d.put("employee.rrn", rrn);
        d.put("employee.deptName", "개발팀");
        d.put("contract.period", "2020-03-02 ~ 기간의 정함 없음");
        d.put("hr.appointments", List.of(Map.of("date", LocalDate.of(2020, 3, 2), "type", "신규입사", "dept", "개발팀",
                "grade", "사원", "title", "", "reason", "")));
        d.put("hr.families", List.of(Map.of("relation", "배우자", "name", "가족예시", "birthDate", "", "live", "동거",
                "support", "")));
        d.put("hr.educations", List.of(Map.of("schoolType", "대학교", "schoolName", "예시대학교", "major", "전산",
                "period", "2012.03 ~ 2016.02", "graduate", "졸업")));
        d.put("hr.licenses", List.of(Map.of("type", "국가기술", "name", "정보처리기사", "issuer", "예시기관",
                "acquiredDate", "", "expiryDate", "", "licenseNo", "")));
        return d;
    }

    private static String text(byte[] pdf) throws Exception {
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            return new PDFTextStripper().getText(doc).replaceAll("[ \\t]+", " ");
        }
    }

    @Test
    void 기본_양식으로_기본정보_발령_가족_학력_자격_계약을_그리고_발급_기록은_남기지_않는다() throws Exception {
        noTemplateYet();
        byte[] pdf = service.renderUnstored(A, DocKind.HR_CARD,
                List.of(card("예시사원", "E005", "900101-*******")), "인사기록카드", "u1");
        String t = text(pdf);
        assertThat(t).contains("예시사원").contains("E005").contains("900101-*******").contains("개발팀")
                .contains("신규입사").contains("가족예시").contains("예시대학교").contains("정보처리기사")
                .contains("기간의 정함 없음").contains("예시회사");
        verify(store).insertVersion(A, 20L, DocKind.HR_CARD.defaultBody(), DocumentService.DEFAULT_FROM, "u1", AT);
        verify(store, never()).insertIssue(any(), any(), anyLong(), anyLong(), any(), anyLong(), any(), any(), any(),
                any(), any());
    }

    @Test
    void 여러_명은_한_PDF_에_사람마다_쪽을_나눈다() throws Exception {
        noTemplateYet();
        byte[] pdf = service.renderUnstored(A, DocKind.HR_CARD,
                List.of(card("예시일", "E001", "-"), card("예시이", "E002", "-")), "인사기록카드", "u1");
        try (PDDocument doc = Loader.loadPDF(pdf)) {
            assertThat(doc.getNumberOfPages()).isGreaterThanOrEqualTo(2);
            PDFTextStripper s = new PDFTextStripper();
            s.setStartPage(1);
            s.setEndPage(1);
            assertThat(s.getText(doc)).contains("E001").doesNotContain("E002");
        }
        assertThat(text(pdf)).contains("E002");
    }

    @Test
    void 고객사가_고친_양식_버전을_쓴다() throws Exception {
        when(store.activeTemplateId(A, "HR_CARD")).thenReturn(Optional.of(21L));
        when(store.template(A, 21L)).thenReturn(Optional.of(new DocumentStore.Template(21L, "HR_CARD", "우리 카드",
                true, AT)));
        when(store.versionAt(A, 21L, TODAY)).thenReturn(Optional.of(new DocumentStore.Version(31L, 21L, 2,
                "<p>CUSTOM {{employee.empNo}} {{employee.name}} {{enter.name}}</p>", TODAY, "u1", AT)));
        assertThat(text(service.renderUnstored(A, DocKind.HR_CARD, List.of(card("Kim", "E009", "-")), "x", "u1")))
                .contains("CUSTOM E009 Kim");
    }

    @Test
    void 인사기록카드는_증명서_발급으로_만들지_않고_빈_목록은_400이다() {
        when(store.template(A, 21L)).thenReturn(Optional.of(new DocumentStore.Template(21L, "HR_CARD", "c", true, AT)));
        assertThatThrownBy(() -> service.issue(A, 21L, new IssueRequest(5L, null), "u1"))
                .isInstanceOfSatisfying(DocumentException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.renderUnstored(A, DocKind.HR_CARD, List.of(), "x", "u1"))
                .isInstanceOfSatisfying(DocumentException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }
}
