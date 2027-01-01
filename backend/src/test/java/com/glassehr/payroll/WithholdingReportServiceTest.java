package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.PayPaymentDataStore.Basis;
import com.glassehr.payroll.PayPaymentDataStore.PayerMap;
import com.glassehr.payroll.PayPaymentDataStore.Payment;
import com.glassehr.payroll.WithholdingReportService.AdjReq;
import com.glassehr.payroll.WithholdingReportService.Check;
import com.glassehr.payroll.WithholdingReportService.CreateReq;
import com.glassehr.payroll.WithholdingReportService.Detail;
import com.glassehr.payroll.WithholdingReportService.LockReq;
import com.glassehr.payroll.WithholdingReportStore.Adj;
import com.glassehr.payroll.WithholdingReportStore.CycleGrant;
import com.glassehr.payroll.WithholdingReportStore.Header;
import com.glassehr.payroll.WithholdingReportStore.Src;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * #555 원천징수이행상황신고서: 무세액자 포함, 복수 차수 건수·실인원, 반기 자격(있음·없음·불명확·부분), 원본 밖 조정,
 * 편집 시 검증 무효, 마감 후 재확정 → 수정 신고 새 버전, 동시 마감·오래된 화면 거부. 금액·번호는 가짜 값이다.
 * 신고서 저장은 lock_no 조건부 갱신을 흉내 내는 메모리 가짜로 대신한다(실DB 동시성은 WithholdingReportOracleTest).
 */
class WithholdingReportServiceTest {

    private final PayPaymentDataStore payStore = mock(PayPaymentDataStore.class);
    private final PrivacyAccessLogger logger = mock(PrivacyAccessLogger.class);
    private final WithholdingFilingRules rules = mock(WithholdingFilingRules.class);
    private final Clock clock = Clock.fixed(java.time.Instant.parse("2027-07-31T03:00:00Z"), ZoneId.of("Asia/Seoul"));
    private final FakeStore store = new FakeStore();
    private final WithholdingReportService service = new WithholdingReportService(store,
            new PayPaymentDataService(payStore, logger, clock), rules, logger);
    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay1", 1L, Set.of(),
            Set.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1", null, Map.of());
    private static final String PATH = "/api/withholding-tax/reports";

    private static Payment pay(long run, int confirm, long emp, String runName, LocalDate payDate, long gross,
            Long tax) {
        return new Payment(run, confirm, "REGULAR", runName, "INTERNAL", "PAID", "2027" + String.format("%02d",
                payDate.getMonthValue()), payDate, emp, "E" + emp, "예시" + emp, "S01", "본사(예시)", gross, 0, gross,
                tax, tax == null ? null : tax / 10);
    }

    @BeforeEach
    void setUp() {
        when(payStore.maps("C001")).thenReturn(List.of(new PayerMap(1, "S01", "본사(예시)", "예시지급자", "0000000001",
                "예시제출자", "0000000002", "가상세무서", "사업자등록증(예시)", LocalDate.of(2020, 1, 1), null)));
        when(rules.filingDeadline(any(), any())).thenReturn(Optional.of(LocalDate.of(2099, 1, 1)));
    }

    private void payments(List<Payment> rows) {
        when(payStore.payments(eq("C001"), eq(Basis.PAY_DATE), anyString(), anyString(), eq("S01"))).thenReturn(rows);
    }

    private static final LocalDate MAR25 = LocalDate.of(2027, 3, 25);

    private List<Payment> march() {
        return List.of(pay(1, 1, 7, "3월 정기", MAR25, 1_500_000, 0L),
                pay(1, 1, 8, "3월 정기", MAR25, 3_000_000, 30_000L),
                pay(2, 1, 8, "3월 상여", LocalDate.of(2027, 3, 31), 1_000_000, 50_000L));
    }

    private Detail createMarch() {
        payments(march());
        return service.create(user, new CreateReq("S01", "MONTHLY", "2027-03", null), PATH);
    }

    private static List<String> codes(Detail d) {
        return d.checks().stream().map(Check::code).toList();
    }

    private static PayPaymentDataStore.Manual manual(long entryId, int rev, String kind, long emp, long gross,
            long tax) {
        return new PayPaymentDataStore.Manual(entryId, entryId, rev, kind, "202703", LocalDate.of(2027, 3, 28),
                LocalDate.of(2027, 3, 28), emp, "E" + emp, "예시" + emp, "S01", "본사(예시)", gross, 0, gross, tax,
                tax / 10);
    }

    private void manuals(List<PayPaymentDataStore.Manual> rows) {
        when(payStore.manualPayments(eq("C001"), eq(Basis.PAY_DATE), anyString(), anyString(), eq("S01")))
                .thenReturn(rows);
    }

    @Test
    void 수기_원장_승인본은_소득_구분별_줄로_집계에_들어간다() {
        manuals(List.of(manual(31, 1, "BUSINESS", 20, 1_000_000, 30_000), manual(32, 2, "DAILY", 21, 200_000, 0),
                manual(33, 1, "BUSINESS", 8, 500_000, 15_000)));
        Detail d = createMarch();

        assertThat(d.lines()).extracting(WithholdingReportService.Line::incomeKind)
                .containsExactly("BUSINESS", "DAILY", "EARNED");
        WithholdingReportService.Line biz = d.lines().get(0);
        assertThat(biz.sum().count()).isEqualTo(2);
        assertThat(biz.sum().empCount()).isEqualTo(2);
        assertThat(biz.sum().incomeTax()).isEqualTo(45_000);
        assertThat(d.lines().get(2).sum().count()).isEqualTo(3); // 급여 줄은 그대로
        assertThat(d.total().count()).isEqualTo(6);
        assertThat(d.total().incomeTax()).isEqualTo(125_000);
        assertThat(d.sources()).filteredOn(s -> s.runId() < 0).extracting(Src::incomeKind)
                .containsExactlyInAnyOrder("BUSINESS", "DAILY", "BUSINESS");
        assertThat(d.closable()).isTrue();
        // 수기 원장 소득자도 조회 로그에 남긴다.
        verify(logger).logEach(eq(user), eq(List.of(7L, 8L, 20L, 21L)), eq(PrivacyAccessLog.Item.PAY_INFO),
                eq(PrivacyAccessLog.Action.VIEW), eq(PATH));
    }

    @Test
    void 사본을_만든_뒤_수기_원장을_취소하거나_정정하면_차이로_잡는다() {
        manuals(List.of(manual(31, 1, "BUSINESS", 20, 1_000_000, 30_000), manual(32, 1, "OTHER", 21, 300_000, 0)));
        long id = createMarch().report().reportId();

        // 31 취소(승인본 없음), 32 는 정정 승인으로 새 개정(entry 34)이 유효.
        manuals(List.of(manual(34, 2, "OTHER", 21, 350_000, 0)));
        Detail d = service.detail(user, id, PATH);
        assertThat(d.diffs()).extracting(WithholdingReportService.Diff::kind)
                .containsExactlyInAnyOrder("ADDED", "REMOVED", "REMOVED");
        assertThat(d.closable()).isFalse();
    }

    @Test
    void 무세액자를_포함하고_복수_차수는_건수와_실인원을_나눈다() {
        Detail d = createMarch();

        assertThat(d.report().periodFrom()).isEqualTo("202703");
        assertThat(d.report().status()).isEqualTo("DRAFT");
        assertThat(d.total().count()).isEqualTo(3);
        assertThat(d.total().empCount()).isEqualTo(2);
        assertThat(d.total().noTaxEmpCount()).isEqualTo(1);
        assertThat(d.total().incomeTax()).isEqualTo(80_000);
        assertThat(d.total().localTax()).isEqualTo(8_000);
        assertThat(d.lines()).hasSize(1);
        assertThat(d.lines().get(0).sum().count()).isEqualTo(3);
        assertThat(d.reconcile().report()).isEqualTo(d.reconcile().source());
        assertThat(d.closable()).isTrue();
        verify(logger).logEach(eq(user), eq(List.of(7L, 8L)), eq(PrivacyAccessLog.Item.PAY_INFO),
                eq(PrivacyAccessLog.Action.VIEW), eq(PATH));

        Detail v = service.verify(user, d.report().reportId(), new LockReq(d.report().lockNo()), PATH);
        assertThat(v.report().status()).isEqualTo("VERIFIED");
        Detail c = service.close(user, d.report().reportId(), new LockReq(v.report().lockNo()), PATH);
        assertThat(c.report().status()).isEqualTo("CLOSED");
        assertThat(c.report().closedBy()).isEqualTo("pay1");
        assertThat(c.changedAfterClose()).isFalse();
    }

    @Test
    void 미지급_세액미확인_매핑누락은_마감을_막는다() {
        payments(List.of(new Payment(1, 1, "REGULAR", "3월 정기", "INTERNAL", "CONFIRMED", "202703", MAR25, 7, "E7",
                "예시7", "S01", "본사(예시)", 1_000, 0, 1_000, null, null)));
        Detail d = service.create(user, new CreateReq("S01", "MONTHLY", "2027-03", null), PATH);

        assertThat(codes(d)).contains("ROW_REVIEW");
        assertThat(d.total().taxUnknown()).isEqualTo(1);
        assertThat(d.total().noTaxEmpCount()).isZero();
        assertThat(d.closable()).isFalse();
        Detail v = service.verify(user, d.report().reportId(), new LockReq(0L), PATH);
        assertThat(v.report().status()).isEqualTo("DRAFT");
    }

    @Test
    void 반기_자격이_없으면_오류_있으면_통과_불명확하거나_부분이면_보류() {
        payments(march());
        // 근거가 없으면 반기 초안을 만들지 않아 같은 기간 월별 작성이 막히지 않는다.
        assertThatThrownBy(() -> service.create(user, new CreateReq("S01", "SEMIANNUAL", "2027-03", null), PATH))
                .hasMessageContaining("반기 승인·지정 근거가 없어");
        assertThat(store.overlappingReports("C001", "S01", "202701", "202706")).isEmpty();

        store.grants.add(new CycleGrant(1, "S01", "본사(예시)", "APPROVED", "승인 통지서(예시)", LocalDate.of(2027, 1, 1),
                null, true));
        Detail none = service.create(user, new CreateReq("S01", "SEMIANNUAL", "2027-03", null), PATH);
        assertThat(none.report().periodFrom()).isEqualTo("202701");
        assertThat(none.report().periodTo()).isEqualTo("202706");
        Detail ok = service.detail(user, none.report().reportId(), PATH);
        assertThat(codes(ok)).doesNotContain("CYCLE_NOT_ELIGIBLE", "CYCLE_UNCLEAR", "CYCLE_PARTIAL");
        assertThat(ok.closable()).isTrue();

        store.grants.set(0, new CycleGrant(1, "S01", "본사(예시)", "APPROVED", "통지서 확인 중", LocalDate.of(2027, 1, 1),
                null, false));
        Detail unclear = service.detail(user, none.report().reportId(), PATH);
        assertThat(codes(unclear)).contains("CYCLE_UNCLEAR");
        assertThat(unclear.closable()).isFalse();

        store.grants.set(0, new CycleGrant(1, "S01", "본사(예시)", "APPROVED", "승인 통지서(예시)", LocalDate.of(2027, 3, 1),
                null, true));
        Detail partial = service.detail(user, none.report().reportId(), PATH);
        assertThat(codes(partial)).contains("CYCLE_PARTIAL");
        assertThat(partial.closable()).isFalse();

        // 작성 뒤 근거가 지워지면 검증에서 오류로 마감을 막는다.
        store.grants.clear();
        Detail gone = service.detail(user, none.report().reportId(), PATH);
        assertThat(codes(gone)).contains("CYCLE_NOT_ELIGIBLE");
        assertThat(gone.closable()).isFalse();
    }

    @Test
    void 반기_승인_기간의_월별_신고는_안내만_하고_불명확하면_월별도_보류() {
        store.grants.add(new CycleGrant(1, "S01", "본사(예시)", "DESIGNATED", "지정 통지(예시)", LocalDate.of(2027, 1, 1),
                LocalDate.of(2027, 12, 31), true));
        Detail d = createMarch();
        assertThat(codes(d)).contains("CYCLE_SEMIANNUAL_GRANTED");
        assertThat(d.closable()).isTrue();
        store.grants.set(0, new CycleGrant(1, "S01", "본사(예시)", "DESIGNATED", "확인 중", LocalDate.of(2027, 1, 1),
                null, false));
        assertThat(service.detail(user, d.report().reportId(), PATH).closable()).isFalse();
    }

    @Test
    void 원본_밖_조정은_합계에_더하지_않고_근거가_없으면_차액으로_막는다() {
        Detail d = createMarch();
        long id = d.report().reportId();
        Detail unbased = service.addAdjustment(user, id, new AdjReq(d.report().lockNo(), "REFUND", -10_000L, -1_000L,
                "연말정산 환급(예시)", null, null), PATH);
        assertThat(codes(unbased)).contains("ADJ_NO_BASIS");
        assertThat(unbased.closable()).isFalse();
        assertThat(unbased.total().incomeTax()).isEqualTo(80_000);
        assertThat(unbased.reconcile().unbasedIncomeTax()).isEqualTo(-10_000);

        long adjId = unbased.adjustments().get(0).adjId();
        Detail removed = service.deleteAdjustment(user, id, adjId, unbased.report().lockNo(), PATH);
        Detail based = service.addAdjustment(user, id, new AdjReq(removed.report().lockNo(), "REFUND", -10_000L,
                -1_000L, "연말정산 환급(예시)", "환급 신청서(예시)", null), PATH);
        assertThat(based.closable()).isTrue();
        assertThat(based.total().incomeTax()).isEqualTo(80_000);
        assertThat(based.reconcile().adjIncomeTax()).isEqualTo(-10_000);
    }

    @Test
    void 반기_제외_세액은_따로_표시한다() {
        store.grants.add(new CycleGrant(1, "S01", "본사(예시)", "APPROVED", "승인 통지서(예시)", LocalDate.of(2027, 1, 1),
                null, true));
        payments(march());
        Detail d = service.create(user, new CreateReq("S01", "SEMIANNUAL", "2027-01", null), PATH);
        Detail x = service.addAdjustment(user, d.report().reportId(), new AdjReq(d.report().lockNo(), "ADJUST",
                20_000L, 2_000L, "제외 대상(예시)", "근거 문서(예시)", "제128조 제2항 제1호"), PATH);
        assertThat(x.reconcile().excludedIncomeTax()).isEqualTo(20_000);
        assertThat(x.reconcile().adjIncomeTax()).isZero();
        assertThat(x.total().incomeTax()).isEqualTo(80_000);
        assertThat(codes(x)).contains("SEMIANNUAL_EXCLUDED");
    }

    @Test
    void 편집하면_검증이_무효가_되고_오래된_화면은_거부한다() {
        Detail d = createMarch();
        long id = d.report().reportId();
        Detail v = service.verify(user, id, new LockReq(d.report().lockNo()), PATH);
        assertThat(v.report().status()).isEqualTo("VERIFIED");

        Detail edited = service.refresh(user, id, new LockReq(v.report().lockNo()), PATH);
        assertThat(edited.report().status()).isEqualTo("DRAFT");
        assertThat(edited.report().verifiedBy()).isNull();

        assertThatThrownBy(() -> service.addAdjustment(user, id, new AdjReq(v.report().lockNo(), "ADJUST", 1L, 0L,
                "예시", "예시", null), PATH)).hasMessageContaining("새로 불러와");
        assertThatThrownBy(() -> service.close(user, id, new LockReq(edited.report().lockNo()), PATH))
                .hasMessageContaining("검증을 먼저");
        assertThatThrownBy(() -> service.create(user, new CreateReq("S01", "MONTHLY", "2027-03", null), PATH))
                .hasMessageContaining("작성 중인 신고서");
        assertThatThrownBy(() -> service.create(user, new CreateReq("S01", "SEMIANNUAL", "2027-03", null), PATH))
                .hasMessageContaining("기간이 겹치는");
    }

    @Test
    void 동시_마감은_하나만_성공하고_마감_직전_원본이_바뀌면_거부() {
        Detail d = createMarch();
        long id = d.report().reportId();
        long lock = service.verify(user, id, new LockReq(d.report().lockNo()), PATH).report().lockNo();

        // 같은 화면(lockNo)을 본 두 사람이 마감: 먼저 한 쪽만 성공한다.
        service.close(user, id, new LockReq(lock), PATH);
        assertThatThrownBy(() -> service.close(user, id, new LockReq(lock), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("이미 마감");

        // 검증 뒤 재확정(확정번호 변경)이 생기면 마감 때 다시 비교해 막는다.
        payments(List.of(pay(11, 1, 7, "4월 정기", LocalDate.of(2027, 4, 25), 1_000, 0L)));
        Detail a = service.create(user, new CreateReq("S01", "MONTHLY", "2027-04", null), PATH);
        long lockA = service.verify(user, a.report().reportId(), new LockReq(a.report().lockNo()), PATH).report()
                .lockNo();
        payments(List.of(pay(11, 2, 7, "4월 정기", LocalDate.of(2027, 4, 25), 1_000, 0L)));
        assertThatThrownBy(() -> service.close(user, a.report().reportId(), new LockReq(lockA), PATH))
                .hasMessageContaining("마감 직전");
        assertThat(store.header("C001", a.report().reportId()).status()).isEqualTo("VERIFIED");
    }

    @Test
    void 마감_후_재확정은_알림과_이전_본을_잇는_수정_신고_새_버전() {
        Detail d = createMarch();
        long id = d.report().reportId();
        service.addAdjustment(user, id, new AdjReq(d.report().lockNo(), "REFUND", -1_000L, -100L, "환급(예시)",
                "환급 근거(예시)", null), PATH);
        Header h = store.header("C001", id);
        long lock = service.verify(user, id, new LockReq(h.lockNo()), PATH).report().lockNo();
        service.close(user, id, new LockReq(lock), PATH);

        // 상여 차수 재확정(확정번호 2, 세액 변경)과 추가 지급
        payments(List.of(pay(1, 1, 7, "3월 정기", MAR25, 1_500_000, 0L), pay(1, 1, 8, "3월 정기", MAR25, 3_000_000, 30_000L),
                pay(2, 2, 8, "3월 상여", LocalDate.of(2027, 3, 31), 1_200_000, 60_000L),
                pay(3, 1, 9, "3월 추가", LocalDate.of(2027, 3, 31), 500_000, 5_000L)));
        Detail closed = service.detail(user, id, PATH);
        assertThat(closed.changedAfterClose()).isTrue();
        assertThat(closed.diffs()).extracting(WithholdingReportService.Diff::kind).containsExactly("CHANGED", "ADDED");
        assertThat(service.list(user, "2027-03", "2027-03")).singleElement()
                .satisfies(i -> assertThat(i.changedAfterClose()).isTrue());
        assertThatThrownBy(() -> service.refresh(user, id, new LockReq(closed.report().lockNo()), PATH))
                .hasMessageContaining("수정 신고");
        assertThatThrownBy(() -> service.create(user, new CreateReq("S01", "MONTHLY", "2027-03", " "), PATH))
                .hasMessageContaining("수정 사유");

        Detail v2 = service.create(user, new CreateReq("S01", "MONTHLY", "2027-03", "상여 재확정·추가 지급(예시)"), PATH);
        assertThat(v2.report().versionNo()).isEqualTo(2);
        assertThat(v2.report().parentId()).isEqualTo(id);
        assertThat(v2.report().createdBy()).isEqualTo("pay1");
        assertThat(v2.report().reason()).isEqualTo("상여 재확정·추가 지급(예시)");
        assertThat(v2.report().diffNote()).contains("추가 1건").contains("변경 1건").contains("소득세 +15,000원");
        assertThat(v2.adjustments()).hasSize(1);
        assertThat(v2.total().count()).isEqualTo(4);
        assertThat(v2.closable()).isTrue();
        assertThat(store.header("C001", id).status()).isEqualTo("CLOSED");
        assertThat(service.detail(user, id, PATH).latest()).isFalse();
        assertThat(service.detail(user, id, PATH).changedAfterClose()).isFalse();
    }

    @Test
    void 입력_검증() {
        assertThatThrownBy(() -> service.create(user, new CreateReq("X1", "MONTHLY", "2027-03", null), PATH))
                .hasMessageContaining("사업장 코드");
        assertThatThrownBy(() -> service.create(user, new CreateReq("S01", "YEARLY", "2027-03", null), PATH))
                .hasMessageContaining("신고 주기");
        assertThatThrownBy(() -> service.create(user, new CreateReq("S01", "MONTHLY", "2027/03", null), PATH))
                .hasMessageContaining("YYYY-MM");
        assertThatThrownBy(() -> service.create(user, new CreateReq("S99", "MONTHLY", "2027-03", null), PATH))
                .hasMessageContaining("없는 사업장");
        assertThatThrownBy(() -> service.detail(user, 999, PATH)).hasMessageContaining("찾을 수 없어요");
    }

    /** lock_no 조건부 갱신과 버전 규칙을 흉내 내는 메모리 저장소(법인 C001, 사업장 S01 만 있다). */
    static final class FakeStore extends WithholdingReportStore {
        final Map<Long, Header> reports = new LinkedHashMap<>();
        final Map<Long, List<Src>> srcs = new LinkedHashMap<>();
        final Map<Long, List<Adj>> adjs = new LinkedHashMap<>();
        final List<CycleGrant> grants = new ArrayList<>();
        long seq;

        FakeStore() {
            super(null);
        }

        private static Header with(Header h, String status, long lockNo, String verifiedBy, String closedBy,
                String diffNote) {
            return new Header(h.reportId(), h.siteCode(), h.siteName(), h.cycle(), h.periodFrom(), h.periodTo(),
                    h.versionNo(), h.parentId(), status, h.reason(), diffNote, lockNo, h.createdBy(), h.createdAt(),
                    verifiedBy, verifiedBy == null ? null : LocalDateTime.now(), closedBy,
                    closedBy == null ? null : LocalDateTime.now());
        }

        @Override public List<CycleGrant> grants(String enterCd) { return List.copyOf(grants); }
        @Override public boolean lockSite(String enterCd, String siteCode) { return "C001".equals(enterCd) && "S01".equals(siteCode); }
        @Override public Header header(String enterCd, long reportId) { return reports.get(reportId); }

        @Override public List<Header> headers(String enterCd, String fromYm, String toYm) {
            return reports.values().stream().filter(h -> h.periodTo().compareTo(fromYm) >= 0
                    && h.periodFrom().compareTo(toYm) <= 0).toList();
        }

        @Override public List<Header> overlappingReports(String enterCd, String siteCode, String fromYm, String toYm) {
            return headers(enterCd, fromYm, toYm).stream().filter(h -> h.siteCode().equals(siteCode)).toList();
        }

        @Override public long insertReport(String enterCd, String siteCode, String cycle, String fromYm, String toYm,
                int versionNo, Long parentId, String reason, String diffNote, String actor) {
            long id = ++seq;
            reports.put(id, new Header(id, siteCode, "본사(예시)", cycle, fromYm, toYm, versionNo, parentId, "DRAFT",
                    reason, diffNote, 0, actor, LocalDateTime.now(), null, null, null, null));
            return id;
        }

        @Override public int touchDraft(String enterCd, long reportId, long lockNo, String diffNote, String actor) {
            Header h = reports.get(reportId);
            if (h == null || h.lockNo() != lockNo || "CLOSED".equals(h.status())) {
                return 0;
            }
            reports.put(reportId, with(h, "DRAFT", lockNo + 1, null, null, diffNote == null ? h.diffNote() : diffNote));
            return 1;
        }

        @Override public int markVerified(String enterCd, long reportId, long lockNo, String actor) {
            Header h = reports.get(reportId);
            if (h == null || h.lockNo() != lockNo || !"DRAFT".equals(h.status())) {
                return 0;
            }
            reports.put(reportId, with(h, "VERIFIED", lockNo + 1, actor, null, h.diffNote()));
            return 1;
        }

        @Override public int markClosed(String enterCd, long reportId, long lockNo, String actor) {
            Header h = reports.get(reportId);
            if (h == null || h.lockNo() != lockNo || !"VERIFIED".equals(h.status())) {
                return 0;
            }
            reports.put(reportId, with(h, "CLOSED", lockNo + 1, h.verifiedBy(), actor, h.diffNote()));
            return 1;
        }

        @Override public List<Src> sources(String enterCd, long reportId) { return srcs.getOrDefault(reportId, List.of()); }
        @Override public void replaceSources(String enterCd, long reportId, List<Src> rows) { srcs.put(reportId, List.copyOf(rows)); }
        @Override public List<Adj> adjustments(String enterCd, long reportId) { return adjs.getOrDefault(reportId, List.of()); }

        @Override public void insertAdj(String enterCd, long reportId, Adj a, String actor) {
            adjs.computeIfAbsent(reportId, k -> new ArrayList<>()).add(new Adj(++seq, a.adjKind(), a.incomeTax(),
                    a.localTax(), a.reason(), a.basis(), a.excludedClause(), actor, LocalDateTime.now()));
        }

        @Override public int deleteAdj(String enterCd, long reportId, long adjId) {
            return adjs.getOrDefault(reportId, new ArrayList<>()).removeIf(a -> a.adjId() == adjId) ? 1 : 0;
        }

        @Override public void copyAdjustments(String enterCd, long fromReportId, long toReportId, String actor) {
            for (Adj a : adjustments(enterCd, fromReportId)) {
                insertAdj(enterCd, toReportId, a, actor);
            }
        }
    }
}
