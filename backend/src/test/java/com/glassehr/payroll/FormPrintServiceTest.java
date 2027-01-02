package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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

    @Test void 스프링은_별도_Clock_빈_없이_출력_서비스를_생성한다() {
        try (var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext()) {
            context.registerBean(FormPrintStore.class, () -> store);
            context.registerBean(WithholdingReportService.class, () -> whtService);
            context.registerBean(WithholdingReportStore.class, () -> whtStore);
            context.registerBean(SimplePayStmtService.class, () -> spsService);
            context.registerBean(SimplePayStmtStore.class, () -> spsStore);
            context.registerBean(DocPdfRenderer.class, () -> pdf);
            context.register(FormPrintService.class);
            context.refresh();
            assertThat(context.getBean(FormPrintService.class)).isNotNull();
        }
    }

    @Test void 원천세_사원_오류는_화면_응답을_유지하고_검토본에서만_이름을_가린다() {
        var check = new WithholdingReportService.Check("ERROR", "ROW_ERROR", "(E0007) 지급일 누락", 1L, 7L, "가상인");
        com.fasterxml.jackson.databind.JsonNode json = new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(check);
        assertThat(json.get("message").asText()).isEqualTo("가상인(E0007) 지급일 누락");
        assertThat(json.has("empName")).isFalse();
        assertThat(check.reviewMessage()).isEqualTo("가**(E0007) 지급일 누락");
    }

    @Test void 검토본의_검증_결과는_소득자_목록에_없는_이름도_가린다() {
        var h = sps(1, "202701", "202701", "DRAFT");
        var d = spsDetail(h, 1);
        var checks = List.of(
                new SimplePayStmtService.Check("ERROR", "ID_MISSING", "(E0007) 식별정보 누락", null, 7L, "홍길동"),
                new SimplePayStmtService.Check("ERROR", "WHT_GAP", "(E0008) 차이 <확인>", 2L, 8L, "가상인"));
        assertThat(checks.get(0).message()).startsWith("홍길동(E0007)");
        when(spsStore.header("C001", 1L)).thenReturn(h);
        when(spsService.detail(user, 1L, PATH)).thenReturn(new SimplePayStmtService.Detail(h, d.submitterName(),
                d.deadline(), d.earners(), d.total(), d.sources(), d.gaps(), d.linked(), d.parentDiffs(),
                d.liveDiffs(), d.acks(), checks, false, true, false));
        service.print(user, "SPS", 1, new FormPrintService.PrintReq("REVIEW"), PATH);
        var body = ArgumentCaptor.forClass(String.class);
        verify(pdf).render(anyString(), body.capture());
        assertThat(body.getValue()).contains("홍**(E0007) 식별정보 누락", "가**(E0008) 차이 &lt;확인&gt;")
                .doesNotContain("홍길동", "가상인");
    }

    @Test void 원천징수의무자_기본사항이_없으면_공식본을_차단하고_실패를_기록한다() {
        store.withholder = new FormPrintStore(null).withholder("C001", "S01");
        when(whtStore.header("C001", 5L)).thenReturn(wht(5, "CLOSED"));
        assertThat(service.forms(user, "WHT", 5).officialAllowed()).isFalse();
        assertThatThrownBy(() -> service.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("H1~H8");
        verify(pdf, never()).render(anyString(), anyString());
        assertThat(store.logs).singleElement().satisfies(log -> assertThat(log.success()).isFalse());
    }

    @Test void 미접수_마감본을_건너뛰어_가장_가까운_접수본과_비교한다() {
        var third = new WithholdingReportStore.Header(3, "S01", "본사", "MONTHLY", "202612", "202612", 3, 2L,
                "CLOSED", "정정", null, 0, "pay1", LocalDateTime.now(), null, null, "pay1", LocalDateTime.now());
        var second = new WithholdingReportStore.Header(2, "S01", "본사", "MONTHLY", "202612", "202612", 2, 1L,
                "CLOSED", "정정", null, 0, "pay1", LocalDateTime.now(), null, null, "pay1", LocalDateTime.now());
        when(whtStore.header("C001", 3L)).thenReturn(third);
        when(whtStore.header("C001", 2L)).thenReturn(second);
        when(whtService.detail(user, 3L, PATH)).thenReturn(whtOfficialDetail(third, 125_000));
        when(whtService.detail(user, 1L, PATH)).thenReturn(whtOfficialDetail(wht(1, "CLOSED"), 120_000));
        store.saveReceipt("C001", "WHT", 1L, "R-1", LocalDate.now(CLOCK), null, "pay1");
        service.print(user, "WHT", 3, new FormPrintService.PrintReq("OFFICIAL"), PATH);
        var body = ArgumentCaptor.forClass(String.class);
        verify(pdf).render(anyString(), body.capture());
        assertThat(body.getValue()).containsSubsequence("수정 전", "① 수정", "120000", "수정 후", "125000");
        verify(whtService, never()).detail(user, 2L, PATH);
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

    @Test void 원천세_공식_인쇄본은_마감본에서만_나오고_작성_중이면_막고_실패를_남긴다() {
        when(whtStore.header("C001", 5L)).thenReturn(wht(5, "DRAFT"));
        assertThatThrownBy(() -> service.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("마감본에서만");
        verify(pdf, never()).render(anyString(), anyString());
        verify(whtService, never()).detail(any(), anyLong(), anyString());
        assertThat(store.prints).isEmpty();
        assertThat(store.logs).singleElement().satisfies(l -> {
            assertThat(l.success()).isFalse();
            assertThat(l.purpose()).isEqualTo("OFFICIAL");
            assertThat(l.editionCode()).isEqualTo("WHT_21_20260522");
        });
    }

    private static WithholdingReportService.Detail whtOfficialDetail(WithholdingReportStore.Header h, long tax) {
        var sum = new WithholdingReportService.Sum(2, 2, 0, 5_000_000, 0, 5_000_000, tax, tax / 10, 0);
        return new WithholdingReportService.Detail(h, LocalDate.of(2027, 1, 10),
                List.of(new WithholdingReportService.Line("202612", "202612", "EARNED", sum)), sum,
                new WithholdingReportService.Reconcile(sum, sum, 0, 0, 0, 0, 0, 0), List.of(),
                List.of(src(7L), src(8L)), List.of(), List.of(), true, true, false);
    }

    private static WithholdingReportStore.Src src(long empId) {
        return new WithholdingReportStore.Src(1L, 1, empId, "E000" + empId, "홍길동", "202612",
                LocalDate.of(2026, 12, 25), LocalDate.of(2026, 12, 25), 2_500_000, 0, 2_500_000, 60_000L, 6_000L);
    }

    @Test void 원천세_공식_인쇄본은_별지_제21호서식_칸으로_찍고_같은_입력은_재출력이다() {
        var h = wht(5, "CLOSED");
        when(whtStore.header("C001", 5L)).thenReturn(h);
        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtOfficialDetail(h, 120_000));
        var p1 = service.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH);
        var p2 = service.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH);

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(pdf, times(2)).render(anyString(), body.capture());
        assertThat(body.getValue()).contains("별지 제21호서식", "2026.5.22. 개정본", "① 매월", "2026-12",
                "간이세액 ④ 인원", "5000000", "120000", "총합계 ⑩ 납부 소득세 등(가산세 포함)")
                .doesNotContain("홍길동", "내부 검토용");
        assertThat(body.getValue()).contains("가상법인", "가상대표", "일괄납부여부", "사업자단위과세여부", "0000000000",
                "가상주소", "가상전화", "test@example.invalid").doesNotContain("<th>칸</th>");
        verify(whtService, times(2)).detail(user, 5L, PATH); // 조회 로그는 상세 조회가 남긴다
        assertThat(p1.fileName()).isEqualTo("withholding-report-5-v1-official.pdf");
        assertThat(p1.reprint()).isFalse();
        assertThat(p2.reprint()).isTrue();
        assertThat(store.prints).hasSize(1);
        assertThat(store.logs).extracting(FakeStore.Log::editionCode).containsOnly("WHT_21_20260522");
        assertThat(store.logs).allMatch(FakeStore.Log::success);
    }

    @Test void 원천세_공식_인쇄본은_칸을_가를_근거가_없는_자료면_지어내지_않고_막는다() {
        var h = wht(5, "CLOSED");
        when(whtStore.header("C001", 5L)).thenReturn(h);
        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtDetail(h)); // 비과세 200,000 포함
        assertThatThrownBy(() -> service.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("제214조");

        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtOfficialDetail(h, 120_000));
        when(spsStore.empInfos(eq("C001"), any())).thenReturn(List.of(
                new SimplePayStmtStore.EmpInfo(7L, "OK", LocalDate.of(2020, 1, 1), LocalDate.of(2026, 12, 31))));
        assertThatThrownBy(() -> service.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("중도퇴사");
        verify(pdf, never()).render(anyString(), anyString());
        assertThat(store.prints).isEmpty();
        assertThat(store.logs).hasSize(2).noneMatch(FakeStore.Log::success);
    }

    @Test void 원천세_수정신고서는_접수된_이전_버전을_수정_전으로_함께_찍는다() {
        var parent = wht(4, "CLOSED");
        var h = new WithholdingReportStore.Header(5, "S01", "본사", "MONTHLY", "202612", "202612", 2, 4L, "CLOSED",
                "정정", null, 0, "pay1", LocalDateTime.now(), null, null, "pay1", LocalDateTime.now());
        when(whtStore.header("C001", 5L)).thenReturn(h);
        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtOfficialDetail(h, 125_000));
        when(whtService.detail(any(), eq(4L), anyString())).thenReturn(whtOfficialDetail(parent, 120_000));
        store.saveReceipt("C001", "WHT", 4L, "R-1", LocalDate.of(2027, 1, 2), null, "pay1");

        service.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(pdf).render(anyString(), body.capture());
        String b = body.getValue();
        assertThat(b).contains("수정 전", "수정 후", "① 수정").doesNotContain("① 매월");
        assertThat(b.indexOf("120000")).isLessThan(b.indexOf("수정 후"));
        assertThat(b.indexOf("125000")).isGreaterThan(b.indexOf("수정 후"));
    }

    @Test void 원천세_판본은_신고일_2026_5_22_전이면_종전_서식_미확보로_막는다() {
        var before = new FormPrintService(store, whtService, whtStore, spsService, spsStore, pdf,
                Clock.fixed(Instant.parse("2026-05-21T03:00:00Z"), ZoneId.of("Asia/Seoul")));
        when(whtStore.header("C001", 5L)).thenReturn(wht(5, "CLOSED"));
        assertThat(before.forms(user, "WHT", 5).officialBlockReason()).contains("종전 서식", "미확보");
        assertThatThrownBy(() -> before.print(user, "WHT", 5, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("미확보");
        assertThat(service.forms(user, "WHT", 5).officialAllowed()).isTrue();
    }

    @Test void 간이지급은_2026년_반기_2027년부터_월별_판본으로_가르고_그_밖은_미확보로_막는다() {
        when(spsStore.header("C001", 1L)).thenReturn(sps(1, "202701", "202701", "CLOSED"));
        when(spsStore.header("C001", 2L)).thenReturn(sps(2, "202601", "202606", "CLOSED"));
        when(spsStore.header("C001", 3L)).thenReturn(sps(3, "202612", "202612", "CLOSED"));
        when(spsStore.header("C001", 4L)).thenReturn(sps(4, "202701", "202706", "CLOSED"));

        assertThat(service.forms(user, "SPS", 1).editions()).extracting(FormPrintService.EditionView::code)
                .containsExactly("INTERNAL_REVIEW", "SPS_24_4_1_MONTHLY_20230320");
        assertThat(service.forms(user, "SPS", 2).editions()).extracting(FormPrintService.EditionView::code)
                .containsExactly("INTERNAL_REVIEW", "SPS_24_4_1_HALF_20230320");
        for (long id : new long[] {3, 4}) {
            var f = service.forms(user, "SPS", id);
            assertThat(f.editions().get(1).code()).isEqualTo("SPS_UNAVAILABLE");
            assertThat(f.officialBlockReason()).contains("미확보", "반기 서식을 바꿔 쓰지 않아요");
        }
    }

    @Test void 간이지급_공식본은_승인_판본이라도_내외국인_거주자_자료와_주민번호_열람_절차가_없어_막는다() {
        when(spsStore.header("C001", 1L)).thenReturn(sps(1, "202701", "202701", "CLOSED"));
        when(spsStore.header("C001", 2L)).thenReturn(sps(2, "202601", "202606", "CLOSED"));
        for (long id : new long[] {1, 2}) {
            assertThat(service.forms(user, "SPS", id).officialAllowed()).isFalse();
            assertThatThrownBy(() -> service.print(user, "SPS", id, new FormPrintService.PrintReq("OFFICIAL"), PATH))
                    .isInstanceOf(PayrollInputException.class).hasMessageContaining("주민등록번호 열람 절차");
        }
        verify(spsService, never()).detail(any(), anyLong(), anyString());
        assertThat(store.prints).isEmpty();
        assertThat(store.logs).extracting(FakeStore.Log::editionCode)
                .containsExactly("SPS_24_4_1_MONTHLY_20230320", "SPS_24_4_1_HALF_20230320");
    }

    @Test void 미승인_판본은_차단_사유가_있다() {
        for (FormEdition e : FormEdition.values()) {
            if (!e.approved) {
                assertThat(e.blockReason).as(e.name()).isNotBlank();
            }
        }
        assertThat(FormEdition.SPS_UNAVAILABLE.approved).isFalse();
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

    // ---- #559 홈택스 전자신고 파일 ----

    private static FormPrintService.EfileReq efileReq(String type) {
        return new FormPrintService.EfileReq(type, "fakeuser1");
    }

    /** CR/LF 로 나눈 레코드(EUC-KR 바이트). */
    private static List<byte[]> records(byte[] content) {
        List<byte[]> out = new ArrayList<>();
        int start = 0;
        for (int i = 0; i + 1 < content.length; i++) {
            if (content[i] == '\r' && content[i + 1] == '\n') {
                out.add(java.util.Arrays.copyOfRange(content, start, i));
                start = i + 2;
                i++;
            }
        }
        assertThat(start).as("마지막 레코드도 CR/LF 로 끝난다").isEqualTo(content.length);
        return out;
    }

    private static String ascii(byte[] r, int start, int length) {
        return new String(java.util.Arrays.copyOfRange(r, start - 1, start - 1 + length),
                java.nio.charset.StandardCharsets.US_ASCII);
    }

    @Test void 전자신고_파일은_마감본으로_정기_파일을_만들고_해시와_이력을_남기며_같은_파일은_재생성이다() {
        var h = wht(5, "CLOSED");
        when(whtStore.header("C001", 5L)).thenReturn(h);
        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtOfficialDetail(h, 120_000));

        var f1 = service.efile(user, 5, efileReq("REGULAR"), PATH);
        var f2 = service.efile(user, 5, efileReq("REGULAR"), PATH);

        assertThat(f1.fileName()).isEqualTo("20270102C103900.01");
        List<byte[]> recs = records(f1.content());
        assertThat(recs.get(0)).hasSize(400);
        assertThat(ascii(recs.get(0), 1, 9)).isEqualTo("21C103900");
        assertThat(ascii(recs.get(0), 10, 13)).isEqualTo("0000000000   "); // 사업자등록번호 숫자만
        assertThat(ascii(recs.get(0), 27, 2)).isEqualTo("01");
        assertThat(ascii(recs.get(0), 32, 18)).isEqualTo("202612202612202701"); // 귀속·지급·제출연월
        assertThat(ascii(recs.get(0), 50, 20).trim()).isEqualTo("fakeuser1");
        assertThat(ascii(recs.get(0), 329, 2)).isEqualTo("01"); // 매월
        assertThat(ascii(recs.get(0), 362, 8)).isEqualTo("20270102");
        assertThat(recs.get(1)).hasSize(200);
        assertThat(ascii(recs.get(1), 1, 2)).isEqualTo("22");
        var details = recs.subList(2, recs.size());
        assertThat(details).allSatisfy(r -> assertThat(r).hasSize(150));
        assertThat(details).extracting(r -> ascii(r, 10, 3)).contains("A01").doesNotContain("A02", "A90");
        var a01 = details.stream().filter(r -> ascii(r, 10, 3).equals("A01")).findFirst().orElseThrow();
        assertThat(ascii(a01, 13, 15)).isEqualTo("000000000000002");
        assertThat(ascii(a01, 28, 15)).isEqualTo("000000005000000");
        assertThat(ascii(a01, 43, 15)).isEqualTo("000000000120000");

        assertThat(f1.sha256()).hasSize(64).isEqualTo(FormPrintService.sha256(f1.content()));
        assertThat(f1.reprint()).isFalse();
        assertThat(f2.reprint()).isTrue();
        assertThat(f2.sha256()).isEqualTo(f1.sha256());
        assertThat(store.prints).singleElement().satisfies(p -> {
            assertThat(p.purpose()).isEqualTo("EFILE");
            assertThat(p.edition()).isEqualTo("WHT_EFILE_C103900_20260516");
            assertThat(p.hash()).isEqualTo(f1.sha256());
        });
        assertThat(store.logs).hasSize(2).allMatch(FakeStore.Log::success)
                .extracting(FakeStore.Log::purpose).containsOnly("EFILE");
        verify(whtService, times(2)).detail(user, 5L, PATH); // 금액 상세는 조회 로그가 남는 상세 조회를 거친다
    }

    @Test void 전자신고_파일은_접수된_이전_버전이_있으면_수정_파일이고_기한후는_고를_수_있다() {
        var parent = wht(4, "CLOSED");
        var h = new WithholdingReportStore.Header(5, "S01", "본사", "MONTHLY", "202612", "202612", 2, 4L, "CLOSED",
                "정정", null, 0, "pay1", LocalDateTime.now(), null, null, "pay1", LocalDateTime.now());
        when(whtStore.header("C001", 4L)).thenReturn(parent);
        when(whtStore.header("C001", 5L)).thenReturn(h);
        when(whtService.detail(any(), eq(4L), anyString())).thenReturn(whtOfficialDetail(parent, 120_000));
        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtOfficialDetail(h, 125_000));

        // 이전 버전이 접수되기 전: 정기·기한후
        assertThat(service.efile(user, 5, efileReq("REGULAR"), PATH).fileName()).isEqualTo("20270102C103900.01");
        var late = service.efile(user, 5, efileReq("LATE"), PATH);
        assertThat(late.fileName()).isEqualTo("20270102C103900.03");
        assertThat(ascii(records(late.content()).get(0), 70, 5)).isEqualTo("FF001");

        store.saveReceipt("C001", "WHT", 4L, "R-1", LocalDate.of(2027, 1, 2), null, "pay1");
        var fix = service.efile(user, 5, efileReq("REGULAR"), PATH);
        assertThat(fix.fileName()).isEqualTo("20270102C103900.02");
        List<byte[]> recs = records(fix.content());
        assertThat(ascii(recs.get(0), 27, 2)).isEqualTo("02");
        assertThat(ascii(recs.get(0), 70, 5)).isEqualTo("FF101"); // 수정 민원종류코드
        // 수정 파일은 변경 후 전체만 적는다.
        var a01 = recs.stream().filter(r -> r.length == 150 && ascii(r, 10, 3).equals("A01")).findFirst().orElseThrow();
        assertThat(ascii(a01, 43, 15)).isEqualTo("000000000125000");

        assertThatThrownBy(() -> service.efile(user, 5, efileReq("LATE"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("수정신고(02)");
        assertThat(store.logs).last().satisfies(l -> {
            assertThat(l.success()).isFalse();
            assertThat(l.purpose()).isEqualTo("EFILE");
        });
        assertThat(store.prints).extracting(FakeStore.Print::hash).doesNotHaveDuplicates().hasSize(3);
    }

    @Test void 전자신고_파일은_작성_중이거나_기본사항이_없거나_판본_적용일_전이면_막고_실패를_남긴다() {
        when(whtStore.header("C001", 6L)).thenReturn(wht(6, "VERIFIED"));
        assertThatThrownBy(() -> service.efile(user, 6, efileReq("REGULAR"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("마감본에서만");

        when(whtStore.header("C001", 5L)).thenReturn(wht(5, "CLOSED"));
        store.withholder = Optional.empty();
        assertThatThrownBy(() -> service.efile(user, 5, efileReq("REGULAR"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("H1~H8");

        var before = new FormPrintService(store, whtService, whtStore, spsService, spsStore, pdf,
                Clock.fixed(Instant.parse("2026-05-15T03:00:00Z"), ZoneId.of("Asia/Seoul")));
        assertThatThrownBy(() -> before.efile(user, 5, efileReq("REGULAR"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("미확보");
        verify(whtService, never()).detail(any(), anyLong(), anyString());
        assertThat(store.prints).isEmpty();
        assertThat(store.logs).hasSize(3).noneMatch(FakeStore.Log::success)
                .allSatisfy(l -> {
                    assertThat(l.purpose()).isEqualTo("EFILE");
                    assertThat(l.editionCode()).isEqualTo("WHT_EFILE_C103900_20260516");
                });
    }

    @Test void 전자신고_파일은_칸을_가를_근거가_없거나_규격에_맞지_않으면_막고_사용자ID는_기록하지_않는다() {
        var h = wht(5, "CLOSED");
        when(whtStore.header("C001", 5L)).thenReturn(h);
        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtDetail(h)); // 비과세 포함
        assertThatThrownBy(() -> service.efile(user, 5, efileReq("REGULAR"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("제214조");

        when(whtService.detail(any(), eq(5L), anyString())).thenReturn(whtOfficialDetail(h, 120_000));
        store.withholder = Optional.of(new FormPrintStore.Withholder("가".repeat(16), "가상대표", false, true,
                "000-00-00000", "가상주소", "가상전화", "test@example.invalid"));
        assertThatThrownBy(() -> service.efile(user, 5, efileReq("REGULAR"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("30바이트");
        assertThat(store.logs).hasSize(2).noneMatch(FakeStore.Log::success)
                .noneMatch(l -> l.failReason().contains("fakeuser1"));
        assertThat(store.prints).isEmpty();

        for (var bad : List.of(new FormPrintService.EfileReq("FIX", "fakeuser1"),
                new FormPrintService.EfileReq("REGULAR", " "), new FormPrintService.EfileReq("REGULAR", "가나다"),
                new FormPrintService.EfileReq("REGULAR", "a".repeat(21)))) {
            assertThatThrownBy(() -> service.efile(user, 5, bad, PATH)).isInstanceOf(PayrollInputException.class);
        }
        assertThatThrownBy(() -> service.efile(user, 5, null, PATH)).isInstanceOf(PayrollInputException.class);
    }

    @Test void 전자신고_파일은_다른_법인의_신고서를_찾지_못한다() {
        when(whtStore.header("C001", 5L)).thenReturn(wht(5, "CLOSED"));
        assertThatThrownBy(() -> service.efile(other, 5, efileReq("REGULAR"), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("찾을 수 없어요");
        assertThat(store.logs).isEmpty();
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

        Optional<Withholder> withholder = Optional.of(new Withholder("가상법인", "가상대표", false, true,
                "0000000000", "가상주소", "가상전화", "test@example.invalid"));

        @Override public Optional<Withholder> withholder(String enterCd, String siteCode) {
            return withholder;
        }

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
