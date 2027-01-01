package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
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
import com.glassehr.payroll.SimplePayStmtService.AckReq;
import com.glassehr.payroll.SimplePayStmtService.Check;
import com.glassehr.payroll.SimplePayStmtService.CreateReq;
import com.glassehr.payroll.SimplePayStmtService.Detail;
import com.glassehr.payroll.SimplePayStmtService.Gap;
import com.glassehr.payroll.SimplePayStmtService.LockReq;
import com.glassehr.payroll.SimplePayStmtStore.Ack;
import com.glassehr.payroll.SimplePayStmtStore.EmpInfo;
import com.glassehr.payroll.SimplePayStmtStore.Header;
import com.glassehr.payroll.SimplePayStmtStore.Src;
import com.glassehr.payroll.SimplePayStmtStore.WhtSrc;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * #556 근로소득 간이지급명세서: 반기(2026년 지급분)/월별(2027년 지급분) 전환 경계, 12월 지급 의제와 실제 지급의 중복 방지,
 * 원천세 신고서와의 차이 표시·확인 사유, 필수값(주민등록번호) 누락 차단이 그 제출자 묶음만 막는지, 마감 후 재생성 이력.
 * 제출 단위·기한은 시드 legal_rate(seed/legal_rate_withholding_filing.sql)로 계산한다. 금액·번호·이름은 가짜 값이다.
 */
class SimplePayStmtServiceTest {

    private static final String BIZ_A = "0000000002";
    private static final String BIZ_B = "0000000003";
    private static final String PATH = "/api/simple-pay-stmt/statements";

    private final PayPaymentDataStore payStore = mock(PayPaymentDataStore.class);
    private final PrivacyAccessLogger logger = mock(PrivacyAccessLogger.class);
    private final Clock clock = Clock.fixed(Instant.parse("2027-03-15T03:00:00Z"), ZoneId.of("Asia/Seoul"));
    private final FakeStore store = new FakeStore();
    private final List<Payment> all = new ArrayList<>();
    private SimplePayStmtService service;
    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay1", 1L, Set.of(),
            Set.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1", null, Map.of());

    @BeforeEach
    void setUp() throws Exception {
        service = new SimplePayStmtService(store, new PayPaymentDataService(payStore, logger, clock), payStore,
                WithholdingFilingRulesFixtureTest.rules(), logger);
        when(payStore.maps("C001")).thenReturn(List.of(
                new PayerMap(1, "S01", "본사(예시)", "예시지급자", "0000000001", "예시제출자", BIZ_A, "가상세무서",
                        "사업자등록증(예시)", LocalDate.of(2020, 1, 1), null),
                new PayerMap(2, "S02", "지점(예시)", "예시지점", "0000000004", "다른제출자", BIZ_B, "가상세무서",
                        "사업자등록증(예시)", LocalDate.of(2020, 1, 1), null)));
        when(payStore.payments(eq("C001"), any(), anyString(), anyString(), isNull())).thenAnswer(inv -> {
            Basis basis = inv.getArgument(1);
            String f = inv.getArgument(2);
            String t = inv.getArgument(3);
            return all.stream().filter(p -> {
                String m = basis == Basis.PAY_MONTH ? p.payMonth()
                        : p.payDate() == null ? "" : YearMonth.from(p.payDate()).toString().replace("-", "");
                return m.compareTo(f) >= 0 && m.compareTo(t) <= 0;
            }).toList();
        });
    }

    /** 지급 단계(PAID) 지급 건. 과세 대상 = 지급액(비과세 0). */
    private static Payment pay(long run, long emp, String site, String payMonth, LocalDate payDate, long gross) {
        return pay(run, emp, site, payMonth, payDate, gross, "PAID", "REGULAR");
    }

    private static Payment pay(long run, long emp, String site, String payMonth, LocalDate payDate, long gross,
            String stage, String kind) {
        return new Payment(run, 1, kind, payMonth + " 급여", "INTERNAL", stage, payMonth, payDate, emp, "E" + emp,
                "예시" + emp, site, "S01".equals(site) ? "본사(예시)" : "지점(예시)", gross, 0, gross, gross / 100,
                gross / 1000);
    }

    /** 원천세 신고서(마감) 사본: 지급 건과 같은 값. */
    private static WhtSrc wht(Payment p, long gross) {
        String m = YearMonth.from(p.payDate()).toString().replace("-", "");
        return new WhtSrc(900 + p.runId(), p.siteCode(), "CLOSED", m, m, 1, p.runId(), p.empId(), p.payDate(),
                p.payDate(), gross, 0, gross);
    }

    private Detail create(String biz, String period) {
        return service.create(user, new CreateReq(biz, period, null), PATH);
    }

    private static List<String> codes(Detail d) {
        return d.checks().stream().map(Check::code).toList();
    }

    private static List<String> gapKinds(Detail d) {
        return d.gaps().stream().map(Gap::kind).toList();
    }

    @Test
    void 반기_지급분과_월별_지급분의_대상_기간과_기한이_시행일에서_갈린다() {
        Payment dec = pay(1, 7, "S01", "202612", LocalDate.of(2026, 12, 24), 3_000_000);
        Payment jan = pay(2, 7, "S01", "202612", LocalDate.of(2027, 1, 5), 500_000);
        all.addAll(List.of(dec, jan));
        store.wht.addAll(List.of(wht(dec, 3_000_000), wht(jan, 500_000)));

        Detail h2 = create(BIZ_A, "2026-09");
        assertThat(h2.stmt().periodFrom()).isEqualTo("202607");
        assertThat(h2.stmt().periodTo()).isEqualTo("202612");
        assertThat(h2.deadline()).isEqualTo(LocalDate.of(2027, 1, 31));
        assertThat(h2.sources()).extracting(Src::runId).containsExactly(1L);

        // 12월 귀속분을 2027-01 에 지급: 의제 대상 아님(1~11월분만) → 실제 지급월(2027-01, 월별) 명세서.
        Detail m1 = create(BIZ_A, "2027-01");
        assertThat(m1.stmt().periodFrom()).isEqualTo("202701");
        assertThat(m1.stmt().periodTo()).isEqualTo("202701");
        assertThat(m1.deadline()).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(m1.sources()).extracting(Src::runId).containsExactly(2L);
        assertThat(m1.sources().get(0).deemed()).isFalse();
        assertThat(m1.closable()).isTrue();

        assertThat(service.units(user, "2026-12")).extracting(SimplePayStmtService.Unit::periodFrom)
                .containsOnly("202607");
        assertThat(service.units(user, "2027-01")).extracting(SimplePayStmtService.Unit::periodTo)
                .containsOnly("202701");
        // 반기 안의 다른 달을 골라도 같은 묶음이라 두 번째 작성은 막힌다.
        assertThatThrownBy(() -> create(BIZ_A, "2026-07")).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("작성 중인 명세서");
    }

    @Test
    void 연말_미지급분은_12월_지급으로_넣고_다음_해_실제_지급_때_다시_넣지_않는다() {
        // 11월 귀속분을 2027-01-10 에 지급, 10월 귀속분은 아직 확정만(지급 예정 2027-03-20).
        Payment late = pay(3, 7, "S01", "202611", LocalDate.of(2027, 1, 10), 1_000_000);
        Payment unpaid = pay(4, 8, "S01", "202610", LocalDate.of(2027, 3, 20), 2_000_000, "CONFIRMED", "REGULAR");
        all.addAll(List.of(late, unpaid));
        store.wht.add(wht(late, 1_000_000));

        Detail h2 = create(BIZ_A, "2026-12");
        assertThat(h2.sources()).extracting(Src::runId).containsExactlyInAnyOrder(3L, 4L);
        assertThat(h2.sources()).allMatch(s -> s.deemed() && "202612".equals(s.stmtMonth()));
        assertThat(h2.total().deemedCount()).isEqualTo(2);
        // 의제로 생긴 원천세 기간 차이는 안내(막지 않음). 원천세는 실제 지급일(2027-01) 신고서에 있다.
        assertThat(h2.gaps()).allMatch(g -> "DEEMED".equals(g.kind()) && !g.blocking());
        assertThat(codes(h2)).doesNotContain("ROW_REVIEW", "WHT_GAP");
        assertThat(h2.closable()).isTrue();

        Detail jan = create(BIZ_A, "2027-01");
        assertThat(jan.sources()).isEmpty();
        assertThat(jan.linked()).singleElement().satisfies(l -> {
            assertThat(l.runId()).isEqualTo(3L);
            assertThat(l.stmtMonth()).isEqualTo("202612");
        });
        // 원천세에는 2027-01 에 있지만 의제로 이미 제출한 건이라 막지 않는다.
        assertThat(jan.gaps()).singleElement().satisfies(g -> {
            assertThat(g.kind()).isEqualTo("DEEMED");
            assertThat(g.blocking()).isFalse();
        });
        assertThat(jan.closable()).isTrue();
    }

    @Test
    void 원천세와_다른_지급_건은_사유와_금액을_보이고_확인_사유를_남겨야_마감된다() {
        Payment a = pay(5, 7, "S01", "202702", LocalDate.of(2027, 2, 25), 3_000_000);
        Payment b = pay(5, 8, "S01", "202702", LocalDate.of(2027, 2, 25), 2_000_000);
        Payment other = pay(6, 9, "S02", "202702", LocalDate.of(2027, 2, 25), 1_500_000);
        all.addAll(List.of(a, b, other));
        WhtSrc onlyWht = new WhtSrc(905, "S01", "CLOSED", "202702", "202702", 1, 50, 10, LocalDate.of(2027, 2, 26),
                LocalDate.of(2027, 2, 26), 700_000, 0, 700_000);
        store.wht.addAll(List.of(wht(a, 2_900_000), onlyWht, wht(other, 1_500_000)));

        Detail d = create(BIZ_A, "2027-02");
        assertThat(gapKinds(d)).containsExactlyInAnyOrder("AMOUNT", "WHT_MISSING", "WHT_ONLY");
        Gap amount = d.gaps().stream().filter(g -> "AMOUNT".equals(g.kind())).findFirst().orElseThrow();
        assertThat(amount.amount()).isEqualTo(100_000);
        assertThat(amount.reason()).contains("지급액 100,000원");
        assertThat(d.gaps().stream().filter(g -> "WHT_ONLY".equals(g.kind())).findFirst().orElseThrow().amount())
                .isEqualTo(-700_000);
        assertThat(codes(d)).contains("WHT_GAP");
        assertThat(d.closable()).isFalse();
        assertThat(service.verify(user, d.stmt().stmtId(), new LockReq(d.stmt().lockNo()), PATH).stmt().status())
                .isEqualTo("DRAFT");

        // 다른 제출자의 묶음은 막히지 않는다(상쇄·연쇄 차단 없음).
        Detail b2 = create(BIZ_B, "2027-02");
        assertThat(b2.gaps()).isEmpty();
        assertThat(b2.closable()).isTrue();
        assertThat(b2.total().gross()).isEqualTo(1_500_000);

        Detail cur = d;
        for (Gap g : d.gaps()) {
            cur = service.addAck(user, d.stmt().stmtId(), new AckReq(cur.stmt().lockNo(), g.kind(), g.runId(),
                    g.empId(), "원천세 수정 신고 예정(예시)"), PATH);
        }
        assertThat(cur.gaps()).allMatch(g -> g.ackReason() != null);
        assertThat(cur.closable()).isTrue();
        Detail v = service.verify(user, d.stmt().stmtId(), new LockReq(cur.stmt().lockNo()), PATH);
        assertThat(v.stmt().status()).isEqualTo("VERIFIED");
        assertThat(service.close(user, d.stmt().stmtId(), new LockReq(v.stmt().lockNo()), PATH).stmt().status())
                .isEqualTo("CLOSED");
    }

    @Test
    void 소득자_식별정보가_없거나_금액_분류가_맞지_않으면_그_제출자_묶음만_막는다() {
        Payment a = pay(7, 7, "S01", "202702", LocalDate.of(2027, 2, 25), 3_000_000);
        Payment bad = new Payment(7, 1, "REGULAR", "2월 급여", "INTERNAL", "PAID", "202702", LocalDate.of(2027, 2, 25),
                8, "E8", "예시8", "S01", "본사(예시)", 1_000_000, 200_000, 700_000, 0L, 0L);
        Payment other = pay(8, 9, "S02", "202702", LocalDate.of(2027, 2, 25), 1_500_000);
        all.addAll(List.of(a, bad, other));
        store.wht.addAll(List.of(wht(a, 3_000_000), new WhtSrc(907, "S01", "CLOSED", "202702", "202702", 1, 7, 8,
                bad.payDate(), bad.payDate(), 1_000_000, 200_000, 700_000), wht(other, 1_500_000)));
        store.noRrn.add(7L);

        Detail d = create(BIZ_A, "2027-02");
        assertThat(codes(d)).contains("ID_MISSING", "AMOUNT_SPLIT");
        assertThat(d.earners()).filteredOn(e -> e.empId() == 7L).singleElement()
                .satisfies(e -> assertThat(e.idStatus()).isEqualTo("MISSING"));
        assertThat(d.closable()).isFalse();
        Detail v = service.verify(user, d.stmt().stmtId(), new LockReq(d.stmt().lockNo()), PATH);
        assertThat(v.stmt().status()).isEqualTo("DRAFT");
        assertThatThrownBy(() -> service.close(user, d.stmt().stmtId(), new LockReq(v.stmt().lockNo()), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("검증을 먼저");

        Detail b = create(BIZ_B, "2027-02");
        assertThat(b.closable()).isTrue();
        // 주민번호 원문은 응답 어디에도 없다(상태만).
        assertThat(d.toString()).doesNotContainPattern("[0-9]{6}-[0-9]{7}");
        verify(logger, org.mockito.Mockito.atLeastOnce()).logEach(eq(user), eq(List.of(7L, 8L)), eq(PrivacyAccessLog.Item.PAY_INFO),
                eq(PrivacyAccessLog.Action.VIEW), eq(PATH));
    }

    @Test
    void 마감_후_원본이_바뀌면_알리고_사유를_적어_재생성하며_이전_본은_남는다() {
        Payment a = pay(9, 7, "S01", "202702", LocalDate.of(2027, 2, 25), 3_000_000);
        all.add(a);
        store.wht.add(wht(a, 3_000_000));
        Detail d = create(BIZ_A, "2027-02");
        Detail v = service.verify(user, d.stmt().stmtId(), new LockReq(d.stmt().lockNo()), PATH);
        assertThatThrownBy(() -> service.verify(user, d.stmt().stmtId(), new LockReq(d.stmt().lockNo()), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("화면을 새로");
        Detail c = service.close(user, d.stmt().stmtId(), new LockReq(v.stmt().lockNo()), PATH);
        assertThat(c.changedAfterClose()).isFalse();

        // 재확정으로 금액이 바뀌고 추가 지급 건이 생김.
        all.clear();
        Payment a2 = new Payment(9, 2, "REGULAR", "2월 급여", "INTERNAL", "PAID", "202702", a.payDate(), 7, "E7",
                "예시7", "S01", "본사(예시)", 3_200_000, 0, 3_200_000, 32_000L, 3_200L);
        Payment added = pay(10, 8, "S01", "202702", LocalDate.of(2027, 2, 26), 1_000_000);
        all.addAll(List.of(a2, added));
        store.wht.clear();
        store.wht.addAll(List.of(wht(a2, 3_200_000), wht(added, 1_000_000)));

        Detail after = service.detail(user, d.stmt().stmtId(), PATH);
        assertThat(after.changedAfterClose()).isTrue();
        assertThat(after.liveDiffs()).extracting(SimplePayStmtService.EarnerDiff::kind)
                .containsExactlyInAnyOrder("CHANGED", "ADDED");
        assertThat(service.units(user, "2027-02")).filteredOn(u -> BIZ_A.equals(u.submitterBizNo())).singleElement()
                .satisfies(u -> assertThat(u.changedAfterClose()).isTrue());

        assertThatThrownBy(() -> create(BIZ_A, "2027-02")).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("재생성 사유");
        Detail v2 = service.create(user, new CreateReq(BIZ_A, "2027-02", "재확정 반영(예시)"), PATH);
        assertThat(v2.stmt().versionNo()).isEqualTo(2);
        assertThat(v2.stmt().parentId()).isEqualTo(d.stmt().stmtId());
        assertThat(v2.stmt().diffNote()).contains("소득자 추가 1명", "변경 1명", "+1,200,000원");
        assertThat(v2.parentDiffs()).extracting(SimplePayStmtService.EarnerDiff::grossDiff)
                .containsExactlyInAnyOrder(200_000L, 1_000_000L);
        assertThat(v2.closable()).isTrue();
        assertThat(store.header("C001", d.stmt().stmtId()).status()).isEqualTo("CLOSED");
        assertThat(store.sources("C001", d.stmt().stmtId())).singleElement()
                .satisfies(s -> assertThat(s.gross()).isEqualTo(3_000_000));
        assertThat(service.history(user, v2.stmt().stmtId())).extracting(Header::versionNo).containsExactly(1, 2);
        assertThat(service.detail(user, d.stmt().stmtId(), PATH).latest()).isFalse();
    }

    @Test
    void 같은_귀속월_같은_종류_차수가_겹치면_확인_사유가_있어야_한다() {
        Payment a = pay(11, 7, "S01", "202702", LocalDate.of(2027, 2, 25), 1_000_000);
        Payment b = pay(12, 7, "S01", "202702", LocalDate.of(2027, 2, 26), 1_000_000);
        all.addAll(List.of(a, b));
        store.wht.addAll(List.of(wht(a, 1_000_000), wht(b, 1_000_000)));
        Detail d = create(BIZ_A, "2027-02");
        Check dup = d.checks().stream().filter(c -> "DUPLICATE".equals(c.code())).findFirst().orElseThrow();
        assertThat(d.closable()).isFalse();
        Detail acked = service.addAck(user, d.stmt().stmtId(), new AckReq(d.stmt().lockNo(), "DUPLICATE",
                dup.runId(), dup.empId(), "분할 지급(예시)"), PATH);
        assertThat(codes(acked)).doesNotContain("DUPLICATE");
        assertThat(acked.closable()).isTrue();
    }

    /** lock_no 조건부 갱신을 흉내 내는 메모리 가짜(실DB 동작은 Oracle 테스트가 따로 본다). */
    static final class FakeStore extends SimplePayStmtStore {
        final Map<Long, Header> stmts = new LinkedHashMap<>();
        final Map<Long, List<Src>> srcs = new LinkedHashMap<>();
        final Map<Long, List<Ack>> acks = new LinkedHashMap<>();
        final List<WhtSrc> wht = new ArrayList<>();
        final Set<Long> noRrn = new java.util.HashSet<>();
        long seq;

        FakeStore() {
            super(null);
        }

        private static Header with(Header h, String status, long lockNo, String verifiedBy, String closedBy,
                String diffNote) {
            return new Header(h.stmtId(), h.submitterBizNo(), h.incomeKind(), h.periodFrom(), h.periodTo(),
                    h.versionNo(), h.parentId(), status, h.reason(), diffNote, lockNo, h.createdBy(), h.createdAt(),
                    verifiedBy, verifiedBy == null ? null : LocalDateTime.now(), closedBy,
                    closedBy == null ? null : LocalDateTime.now());
        }

        @Override public boolean lockSubmitter(String enterCd, String biz) { return "C001".equals(enterCd) && (BIZ_A.equals(biz) || BIZ_B.equals(biz)); }
        @Override public Header header(String enterCd, long id) { return stmts.get(id); }

        @Override public List<Header> headers(String enterCd, String fromYm, String toYm) {
            return stmts.values().stream().filter(h -> h.periodTo().compareTo(fromYm) >= 0
                    && h.periodFrom().compareTo(toYm) <= 0).toList();
        }

        @Override public List<Header> overlapping(String enterCd, String biz, String kind, String fromYm, String toYm) {
            return headers(enterCd, fromYm, toYm).stream().filter(h -> h.submitterBizNo().equals(biz)
                    && h.incomeKind().equals(kind)).toList();
        }

        @Override public long insert(String enterCd, String biz, String kind, String fromYm, String toYm, int versionNo,
                Long parentId, String reason, String diffNote, String actor) {
            long id = ++seq;
            stmts.put(id, new Header(id, biz, kind, fromYm, toYm, versionNo, parentId, "DRAFT", reason, diffNote, 0,
                    actor, LocalDateTime.now(), null, null, null, null));
            return id;
        }

        @Override public int touchDraft(String enterCd, long id, long lockNo, String diffNote, String actor) {
            Header h = stmts.get(id);
            if (h == null || h.lockNo() != lockNo || "CLOSED".equals(h.status())) {
                return 0;
            }
            stmts.put(id, with(h, "DRAFT", lockNo + 1, null, null, diffNote == null ? h.diffNote() : diffNote));
            return 1;
        }

        @Override public int markVerified(String enterCd, long id, long lockNo, String actor) {
            Header h = stmts.get(id);
            if (h == null || h.lockNo() != lockNo || !"DRAFT".equals(h.status())) {
                return 0;
            }
            stmts.put(id, with(h, "VERIFIED", lockNo + 1, actor, null, h.diffNote()));
            return 1;
        }

        @Override public int markClosed(String enterCd, long id, long lockNo, String actor) {
            Header h = stmts.get(id);
            if (h == null || h.lockNo() != lockNo || !"VERIFIED".equals(h.status())) {
                return 0;
            }
            stmts.put(id, with(h, "CLOSED", lockNo + 1, h.verifiedBy(), actor, h.diffNote()));
            return 1;
        }

        @Override public List<Src> sources(String enterCd, long id) { return srcs.getOrDefault(id, List.of()); }
        @Override public void replaceSources(String enterCd, long id, List<Src> rows) { srcs.put(id, List.copyOf(rows)); }
        @Override public List<Ack> acks(String enterCd, long id) { return acks.getOrDefault(id, List.of()); }

        @Override public void insertAck(String enterCd, long id, String kind, long runId, long empId, String reason,
                String actor) {
            acks.computeIfAbsent(id, k -> new ArrayList<>()).add(new Ack(++seq, kind, runId, empId, reason, actor,
                    LocalDateTime.now()));
        }

        @Override public int deleteAck(String enterCd, long id, long ackId) {
            return acks.getOrDefault(id, new ArrayList<>()).removeIf(a -> a.ackId() == ackId) ? 1 : 0;
        }

        @Override public void copyAcks(String enterCd, long from, long to, String actor) {
            acks.put(to, new ArrayList<>(acks.getOrDefault(from, List.of())));
        }

        @Override public List<WhtSrc> whtSources(String enterCd, String fromYm, String toYm) {
            return wht.stream().filter(w -> w.periodTo().compareTo(fromYm) >= 0 && w.periodFrom().compareTo(toYm) <= 0)
                    .toList();
        }

        @Override public List<EmpInfo> empInfos(String enterCd, Collection<Long> empIds) {
            return empIds.stream().map(id -> new EmpInfo(id, noRrn.contains(id) ? "MISSING" : "OK",
                    LocalDate.of(2020, 1, 1), null)).toList();
        }
    }
}
