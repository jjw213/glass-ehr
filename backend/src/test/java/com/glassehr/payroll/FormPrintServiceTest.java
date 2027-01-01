package com.glassehr.payroll;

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

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.document.DocPdfRenderer;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** #557 서식 출력: 판본별 차단, 내부 검토본 가림, 같은 입력 재출력, 실패 기록, 접수 근거, 법인 격리·조회 로그. */
class FormPrintServiceTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2027-01-02T03:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final String PATH = "/api/x/print";

    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay1", 1L, Set.of(),
            Set.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1", null, Map.of());
    private final AuthUser other = new AuthUser("T002", "C009", "C009", "pay9", 9L, Set.of(),
            Set.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1", null, Map.of());

    private final FakeStore store = new FakeStore();
    private final WithholdingReportService whtService = mock(WithholdingReportService.class);
    private final WithholdingReportStore whtStore = mock(WithholdingReportStore.class);
    private final SimplePayStmtService spsService = mock(SimplePayStmtService.class);
    private final SimplePayStmtStore spsStore = mock(SimplePayStmtStore.class);
    private final DocPdfRenderer pdf = mock(DocPdfRenderer.class);
    private FormPrintService service;

    @BeforeEach void setUp() {
        service = new FormPrintService(store, whtService, whtStore, spsService, spsStore, pdf, CLOCK);
        when(pdf.render(anyString(), anyString())).thenReturn(new byte[] {1, 2, 3});
    }

    private static WithholdingReportStore.Header wht(long id, String status) {
        return new WithholdingReportStore.Header(id, "S01", "본사", "MONTHLY", "202612", "202612", 1, null, status,
                null, null, 0, "pay1", LocalDateTime.now(), null, null,
                "CLOSED".equals(status) ? "pay1" : null, "CLOSED".equals(status) ? LocalDateTime.now() : null);
    }

    private static SimplePayStmtStore.Header sps(long id, String from, String to, String status) {
        return new SimplePayStmtStore.Header(id, "1234567890", "EARNED", from, to, 1, null, status, null, null, 0,
                "pay1", LocalDateTime.now(), null, null, "CLOSED".equals(status) ? "pay1" : null,
                "CLOSED".equals(status) ? LocalDateTime.now() : null);
    }

    private static SimplePayStmtService.Detail spsDetail(SimplePayStmtStore.Header h, long gross) {
        return new SimplePayStmtService.Detail(h, "가짜상사", LocalDate.of(2027, 2, 28),
                List.of(new SimplePayStmtService.Earner(7L, "E0007", "홍길동", "OK", 1, 0, gross, 0, gross)),
                new SimplePayStmtService.Sum(1, 1, 0, gross, 0, gross), List.of(), List.of(), List.of(), List.of(),
                List.of(), List.of(), List.of(), true, true, false);
    }

    private static WithholdingReportService.Detail whtDetail(WithholdingReportStore.Header h) {
        var sum = new WithholdingReportService.Sum(2, 2, 0, 5_000_000, 200_000, 4_800_000, 120_000, 12_000, 0);
        return new WithholdingReportService.Detail(h, LocalDate.of(2027, 1, 10),
                List.of(new WithholdingReportService.Line("202612", "202612", "EARNED", sum)), sum,
                new WithholdingReportService.Reconcile(sum, sum, 0, 0, 0, 0, 0, 0), List.of(), List.of(), List.of(),
                List.of(new WithholdingReportService.Check("WARN", "X", "안내", null, null)), true, true, false);
    }

    private void givenSps(SimplePayStmtStore.Header h, long gross) {
        when(spsStore.header("C001", h.stmtId())).thenReturn(h);
        when(spsService.detail(any(), eq(h.stmtId()), anyString())).thenReturn(spsDetail(h, gross));
    }

    @Test void 내부_검토본은_이름을_가리고_제출_불가를_찍으며_조회_로그가_남는_상세를_거친다() {
        givenSps(sps(1, "202701", "202701", "DRAFT"), 3_000_000);
        var p = service.print(user, "SPS", 1, new FormPrintService.PrintReq("REVIEW"), PATH);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(pdf).render(anyString(), body.capture());
        assertThat(body.getValue()).contains("내부 검토용 · 제출 불가", "홍**", "3,000,000").doesNotContain("홍길동");
        // 상세 조회가 집계 사원마다 PrivacyAccessLogger 로 조회 로그를 남긴다(SimplePayStmtServiceTest 에서 검증).
        verify(spsService).detail(user, 1L, PATH);
        assertThat(p.fileName()).isEqualTo("simple-pay-stmt-1-v1-review.pdf").doesNotContain("홍");
        assertThat(p.reprint()).isFalse();
        assertThat(store.logs).singleElement().satisfies(l -> {
            assertThat(l.success()).isTrue();
            assertThat(l.purpose()).isEqualTo("REVIEW");
            assertThat(l.editionCode()).isEqualTo("INTERNAL_REVIEW");
            assertThat(l.versionNo()).isEqualTo(1);
            assertThat(l.printedBy()).isEqualTo("pay1");
            assertThat(l.printedAt()).isNotNull();
        });
    }

    @Test void 같은_입력의_재출력은_작성본을_새로_만들지_않고_내용이_바뀌면_새로_만든다() {
        var h = sps(1, "202701", "202701", "DRAFT");
        givenSps(h, 3_000_000);
        service.print(user, "SPS", 1, new FormPrintService.PrintReq("REVIEW"), PATH);
        var again = service.print(user, "SPS", 1, new FormPrintService.PrintReq("REVIEW"), PATH);
        assertThat(again.reprint()).isTrue();
        assertThat(store.prints).hasSize(1);
        assertThat(store.logs).hasSize(2);
        assertThat(store.logs.get(1).reprint()).isTrue();
        assertThat(store.logs.get(1).printId()).isEqualTo(store.logs.get(0).printId());

        when(spsService.detail(any(), eq(1L), anyString())).thenReturn(spsDetail(h, 3_100_000));
        assertThat(service.print(user, "SPS", 1, new FormPrintService.PrintReq("REVIEW"), PATH).reprint()).isFalse();
        assertThat(store.prints).hasSize(2);
    }

    @Test void 원천세_공식_인쇄본은_판본이_승인되지_않아_마감본이라도_막고_실패를_남긴다() {
        when(whtStore.header("C001", 5L)).thenReturn(wht(5, "CLOSED"));
        assertThatThrownBy(() -> service.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("별지 제21호서식")
                .hasMessageContaining("2026.5.22.");
        verify(pdf, never()).render(anyString(), anyString());
        verify(whtService, never()).detail(any(), anyLong(), anyString());
        assertThat(store.prints).isEmpty();
        assertThat(store.logs).singleElement().satisfies(l -> {
            assertThat(l.success()).isFalse();
            assertThat(l.purpose()).isEqualTo("OFFICIAL");
            assertThat(l.editionCode()).isEqualTo("WHT_21_20260522");
            assertThat(l.failReason()).contains("작성요령");
        });
    }

    @Test void 간이지급_월별은_판본_미확보_반기는_반기_판본으로_가르고_둘_다_공식본을_막는다() {
        var monthly = sps(1, "202701", "202701", "CLOSED");
        var half = sps(2, "202601", "202606", "CLOSED");
        when(spsStore.header("C001", 1L)).thenReturn(monthly);
        when(spsStore.header("C001", 2L)).thenReturn(half);

        var m = service.forms(user, "SPS", 1);
        assertThat(m.officialAllowed()).isFalse();
        assertThat(m.editions()).extracting(FormPrintService.EditionView::code)
                .containsExactly("INTERNAL_REVIEW", "SPS_MONTHLY_UNAVAILABLE");
        assertThat(m.officialBlockReason()).contains("미확보");
        var hf = service.forms(user, "SPS", 2);
        assertThat(hf.editions()).extracting(FormPrintService.EditionView::code)
                .containsExactly("INTERNAL_REVIEW", "SPS_24_4_1_HALF_20230320");

        assertThatThrownBy(() -> service.print(user, "SPS", 1, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("반기 서식을 바꿔 쓰지 않아요");
        assertThatThrownBy(() -> service.print(user, "SPS", 2, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("별지 제24호의4서식(1)");
        assertThat(store.logs).extracting(FakeStore.Log::editionCode)
                .containsExactly("SPS_MONTHLY_UNAVAILABLE", "SPS_24_4_1_HALF_20230320");
        assertThat(store.prints).isEmpty();
    }

    @Test void 승인_판본이_없는_지금은_모든_공식_판본이_미승인이다() {
        for (FormEdition e : FormEdition.values()) {
            if (e != FormEdition.INTERNAL_REVIEW) {
                assertThat(e.approved).as(e.name()).isFalse();
                assertThat(e.blockReason).as(e.name()).isNotBlank();
            }
        }
    }

    @Test void 원천세_내부_검토본은_작성_중에도_대사표와_검증_결과를_출력한다() {
        var h = wht(5, "DRAFT");
        when(whtStore.header("C001", 5L)).thenReturn(h);
        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtDetail(h));
        service.print(user, "WHT", 5, new FormPrintService.PrintReq("REVIEW"), PATH);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(pdf).render(anyString(), body.capture());
        assertThat(body.getValue()).contains("제출 불가", "5,000,000", "120,000", "대사", "검증 결과", "WARN 안내");
        verify(whtService).detail(user, 5L, PATH);
    }

    @Test void 출력물을_만들지_못하면_작성본_없이_실패를_기록한다() {
        givenSps(sps(1, "202701", "202701", "DRAFT"), 1);
        when(pdf.render(anyString(), anyString())).thenThrow(new IllegalStateException("글꼴 없음"));
        assertThatThrownBy(() -> service.print(user, "SPS", 1, new FormPrintService.PrintReq("REVIEW"), PATH))
                .isInstanceOf(IllegalStateException.class);
        assertThat(store.prints).isEmpty();
        assertThat(store.logs).singleElement().satisfies(l -> {
            assertThat(l.success()).isFalse();
            assertThat(l.printId()).isNull();
            assertThat(l.failReason()).isEqualTo("출력물을 만들지 못했어요.");
        });
    }

    @Test void 용도가_없거나_틀리면_400() {
        assertThatThrownBy(() -> service.print(user, "SPS", 1, new FormPrintService.PrintReq("FILE"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("용도");
        assertThatThrownBy(() -> service.print(user, "SPS", 1, null, PATH)).isInstanceOf(PayrollInputException.class);
    }

    @Test void 다른_법인의_문서는_찾을_수_없고_이력도_남기지_않는다() {
        when(whtStore.header("C001", 5L)).thenReturn(wht(5, "CLOSED"));
        assertThatThrownBy(() -> service.print(other, "WHT", 5, new FormPrintService.PrintReq("REVIEW"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.forms(other, "WHT", 5)).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.saveReceipt(other, "WHT", 5,
                new FormPrintService.ReceiptReq("R1", LocalDate.of(2027, 1, 2), null)))
                .isInstanceOf(PayrollInputException.class);
        assertThat(store.logs).isEmpty();
        assertThat(store.receipts).isEmpty();
    }

    @Test void 접수_근거는_사람이_마감본에만_입력하고_미래_날짜와_공백은_받지_않는다() {
        when(whtStore.header("C001", 5L)).thenReturn(wht(5, "CLOSED"));
        when(whtStore.header("C001", 6L)).thenReturn(wht(6, "VERIFIED"));
        assertThatThrownBy(() -> service.saveReceipt(user, "WHT", 6,
                new FormPrintService.ReceiptReq("R1", LocalDate.of(2027, 1, 2), null)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("마감본");
        assertThatThrownBy(() -> service.saveReceipt(user, "WHT", 5,
                new FormPrintService.ReceiptReq("R1", LocalDate.of(2027, 1, 3), null)))
                .hasMessageContaining("오늘 이후");
        assertThatThrownBy(() -> service.saveReceipt(user, "WHT", 5,
                new FormPrintService.ReceiptReq("R 1", LocalDate.of(2027, 1, 2), null)))
                .hasMessageContaining("공백");
        assertThatThrownBy(() -> service.saveReceipt(user, "WHT", 5,
                new FormPrintService.ReceiptReq(" ", LocalDate.of(2027, 1, 2), null)))
                .hasMessageContaining("접수번호");

        var f = service.saveReceipt(user, "WHT", 5,
                new FormPrintService.ReceiptReq(" 2027-0110-123 ", LocalDate.of(2027, 1, 2), "홈택스 직접 제출"));
        assertThat(f.receipt().receiptNo()).isEqualTo("2027-0110-123");
        assertThat(f.receipt().createdBy()).isEqualTo("pay1");
        // 출력은 접수 근거를 만들지 않는다.
        assertThat(store.logs).isEmpty();
        assertThat(service.deleteReceipt(user, "WHT", 5).receipt()).isNull();
    }

    @Test void 해시는_내용만으로_정한다() {
        assertThat(FormPrintService.sha256("a")).hasSize(64).isEqualTo(FormPrintService.sha256("a"));
        assertThat(FormPrintService.maskName("김")).isEqualTo("김*");
        assertThat(FormPrintService.maskName("남궁민수")).isEqualTo("남***");
    }

    /** 메모리 저장소. 법인 조건까지 흉내 낸다. */
    static class FakeStore extends FormPrintStore {
        record Print(String enterCd, String kind, long docId, String purpose, String edition, String hash) {
        }

        record Log(String enterCd, Long printId, String docKind, long docId, Integer versionNo, String purpose,
                String editionCode, boolean reprint, boolean success, String failReason, String printedBy,
                LocalDateTime printedAt) {
        }

        final List<Print> prints = new ArrayList<>();
        final List<Log> logs = new ArrayList<>();
        final Map<String, Receipt> receipts = new java.util.HashMap<>();

        FakeStore() {
            super(null);
        }

        @Override public Optional<Long> findPrint(String enterCd, String docKind, long docId, String purpose,
                String edition, String inputHash) {
            Print key = new Print(enterCd, docKind, docId, purpose, edition, inputHash);
            int i = prints.indexOf(key);
            return i < 0 ? Optional.empty() : Optional.of((long) i + 1);
        }

        @Override public long insertPrint(String enterCd, String docKind, long docId, int versionNo, String purpose,
                String edition, String inputHash, String by) {
            prints.add(new Print(enterCd, docKind, docId, purpose, edition, inputHash));
            return prints.size();
        }

        @Override public void insertLog(String enterCd, Long printId, String docKind, long docId, Integer versionNo,
                String purpose, String edition, boolean reprint, boolean success, String failReason, String by) {
            logs.add(new Log(enterCd, printId, docKind, docId, versionNo, purpose, edition, reprint, success,
                    failReason, by, LocalDateTime.now()));
        }

        @Override public List<PrintLog> logs(String enterCd, String docKind, long docId) {
            return List.of();
        }

        @Override public Optional<Receipt> receipt(String enterCd, String docKind, long docId) {
            return Optional.ofNullable(receipts.get(enterCd + docKind + docId));
        }

        @Override public void saveReceipt(String enterCd, String docKind, long docId, String receiptNo,
                LocalDate receiptDate, String note, String by) {
            receipts.put(enterCd + docKind + docId, new Receipt(1, receiptNo, receiptDate, note, by,
                    LocalDateTime.now(), null, null));
        }

        @Override public int deleteReceipt(String enterCd, String docKind, long docId) {
            return receipts.remove(enterCd + docKind + docId) == null ? 0 : 1;
        }
    }
}
