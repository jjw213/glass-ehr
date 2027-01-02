package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.WithholdingManualService.CancelReq;
import com.glassehr.payroll.WithholdingManualService.Detail;
import com.glassehr.payroll.WithholdingManualService.LockReq;
import com.glassehr.payroll.WithholdingManualService.Save;
import com.glassehr.payroll.WithholdingManualStore.Entry;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * #561 수기 지급 원장: 소득 구분별 등록·승인·취소, 정정 개정과 이전 승인본 닫기, 같은 증빙 중복 차단, 오래된 화면 거부,
 * 법인 격리(다른 법인 건은 없는 건), 조회 로그. 금액·증빙 번호는 가짜 값이다. 저장은 메모리 가짜로 대신한다.
 */
class WithholdingManualServiceTest {

    private final PrivacyAccessLogger logger = mock(PrivacyAccessLogger.class);
    private final FakeStore store = new FakeStore();
    private final WithholdingManualService service = new WithholdingManualService(store, logger,
            WithholdingManualTaxFixtureTest.seededTax());
    private final AuthUser user = user("C001");
    private static final String PATH = "/api/withholding-tax/manual";

    private static AuthUser user(String enterCd) {
        return new AuthUser("T001", enterCd, enterCd, "pay1", 1L, Set.of(), Set.of(Permission.PAYROLL_CLOSE), Set.of(),
                "127.0.0.1", null, Map.of());
    }

    private static Save save(String kind, String evidence, long gross) {
        return new Save("S01", 10L, kind, null, "2027-03", LocalDate.of(2027, 3, 31), LocalDate.of(2027, 3, 31), gross,
                0L, "DAILY".equals(kind) ? 1 : null, null, null, evidence, null, null);
    }

    private static Save save(String kind, LocalDate payDate, long gross, long nontax, Integer days, Long expense,
            Boolean deemed, String evidence) {
        return new Save("S01", 10L, kind, null, YearMonth.from(payDate).toString(), payDate, payDate, gross, nontax,
                days, expense, deemed, evidence, null, null);
    }

    @Test
    void 세액은_지급일_기준_legal_rate_로_계산하고_입력값을_받지_않는다() {
        // 일용 2일 400,000원(비과세 0): (400,000-150,000×2)×6%×45% = 2,700 → 지방 270
        Entry d = service.create(user, save("DAILY", LocalDate.of(2027, 3, 31), 400_000, 0, 2, null, null, "EV-D2"),
                PATH).entry();
        assertThat(List.of(d.taxable(), d.incomeTax(), d.localTax(), (long) d.workDays())).containsExactly(400_000L,
                2_700L, 270L, 2L);
        // 사업 2027-01-01 이후 일반세율: 1,000,500 × 2% = 20,010 → 지방 2,001 → 10원 미만 버림 2,000
        Entry b = service.create(user, save("BUSINESS", LocalDate.of(2027, 3, 31), 1_000_500, 0, null, null, null,
                "EV-B2"), PATH).entry();
        assertThat(List.of(b.incomeTax(), b.localTax())).containsExactly(20_010L, 2_000L);
        // 사업 시행일 전(2026-12-31) 3%: 1,000,000 → 30,000
        assertThat(service.create(user, save("BUSINESS", LocalDate.of(2026, 12, 31), 1_000_000, 0, null, null, null,
                "EV-B3"), PATH).entry().incomeTax()).isEqualTo(30_000L);
        // 기타 의제 대상 강연료 500,000(비과세 0): 60% 의제 → 200,000 × 20% = 40,000 → 지방 4,000
        Entry o = service.create(user, save("OTHER", LocalDate.of(2027, 3, 31), 500_000, 0, null, 0L, true,
                "EV-O2"), PATH).entry();
        assertThat(List.of(o.necessaryExpense(), o.incomeTax(), o.localTax())).containsExactly(300_000L, 40_000L,
                4_000L);
        assertThat(o.expenseDeemed()).isTrue();
        // 비과세액은 과세 대상에서 뺀다: 사업 1,100,000 중 비과세 100,000 → 20,000
        Entry n = service.create(user, save("BUSINESS", LocalDate.of(2027, 3, 31), 1_100_000, 100_000, null, null,
                null, "EV-B4"), PATH).entry();
        assertThat(List.of(n.taxable(), n.incomeTax())).containsExactly(1_000_000L, 20_000L);
    }

    @Test
    void 소득_구분에_맞지_않는_입력은_막는다() {
        assertThatThrownBy(() -> service.create(user, save("DAILY", LocalDate.of(2027, 3, 31), 200_000, 0, null, null,
                null, "X1"), PATH)).hasMessageContaining("근로일수");
        assertThatThrownBy(() -> service.create(user, save("DAILY", LocalDate.of(2027, 3, 31), 200_000, 0, 367, null,
                null, "X1"), PATH)).hasMessageContaining("근로일수");
        assertThatThrownBy(() -> service.create(user, save("BUSINESS", LocalDate.of(2027, 3, 31), 200_000, 0, 1, null,
                null, "X1"), PATH)).hasMessageContaining("일용 소득에만");
        assertThatThrownBy(() -> service.create(user, save("BUSINESS", LocalDate.of(2027, 3, 31), 200_000, 0, null,
                1L, null, "X1"), PATH)).hasMessageContaining("기타소득에만");
        assertThatThrownBy(() -> service.create(user, save("DAILY", LocalDate.of(2027, 3, 31), 200_000, 0, 1, null,
                true, "X1"), PATH)).hasMessageContaining("기타소득에만");
        assertThatThrownBy(() -> service.create(user, save("OTHER", LocalDate.of(2027, 3, 31), 200_000, 0, null,
                -1L, null, "X1"), PATH)).hasMessageContaining("0원 이상");
        assertThatThrownBy(() -> service.create(user, save("BUSINESS", LocalDate.of(2017, 12, 31), 200_000, 0, null,
                null, null, "X1"), PATH)).hasMessageContaining("법정 기준값");
        assertThat(store.approved("C001", LocalDate.of(2000, 1, 1), LocalDate.of(2099, 12, 31), null)).isEmpty();
    }

    @Test
    void 소득_구분별로_등록하고_승인하면_승인본만_남는다() {
        for (String kind : List.of("DAILY", "BUSINESS", "OTHER")) {
            Detail d = service.create(user, save(kind, "EV-" + kind, 1_000_000), PATH);
            assertThat(d.entry().status()).isEqualTo("DRAFT");
            assertThat(d.entry().revNo()).isEqualTo(1);
            Detail a = service.approve(user, d.entry().entryId(), new LockReq(d.entry().lockNo()), PATH);
            assertThat(a.entry().status()).isEqualTo("APPROVED");
            assertThat(a.entry().incomeKind()).isEqualTo(kind);
        }
        assertThat(store.approved("C001", LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), null)).hasSize(3);
        assertThat(service.list(user, "2027-03", "2027-03", PATH)).hasSize(3);
    }

    @Test
    void 같은_증빙은_공백_대소문자가_달라도_막고_취소하면_다시_쓸_수_있다() {
        Detail d = service.create(user, save("BUSINESS", "inv 2027-001", 500_000), PATH);
        assertThatThrownBy(() -> service.create(user, save("OTHER", "INV2027-001", 500_000), PATH))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("같은 증빙")
                .extracting(e -> ((PayrollInputException) e).status()).isEqualTo(HttpStatus.CONFLICT);
        service.cancel(user, d.entry().entryId(), new CancelReq(d.entry().lockNo(), "잘못 입력"), PATH);
        assertThat(service.create(user, save("OTHER", "INV2027-001", 500_000), PATH).entry().status())
                .isEqualTo("DRAFT");
    }

    @Test
    void 정정은_새_개정이고_승인할_때_이전_승인본을_닫는다() {
        Detail d = service.create(user, save("BUSINESS", "EV-1", 1_000_000), PATH);
        Detail a = service.approve(user, d.entry().entryId(), new LockReq(0L), PATH);
        assertThatThrownBy(() -> service.update(user, a.entry().entryId(), save("BUSINESS", "EV-1", 1), PATH))
                .hasMessageContaining("정정");
        Save fix = new Save("S01", 10L, "BUSINESS", null, "2027-03", LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 3, 31), 900_000L, 0L, null, null, null, "EV-1", null, null);
        assertThatThrownBy(() -> service.correct(user, a.entry().entryId(), fix, PATH)).hasMessageContaining("사유");
        Save withReason = new Save("S01", 10L, "BUSINESS", null, "2027-03", LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 3, 31), 900_000L, 0L, null, null, null, "EV-1", "금액 오기", null);
        Detail c = service.correct(user, a.entry().entryId(), withReason, PATH);
        assertThat(c.entry().revNo()).isEqualTo(2);
        assertThat(c.entry().parentId()).isEqualTo(a.entry().entryId());
        assertThat(c.entry().entryNo()).isEqualTo(a.entry().entryNo());
        // 승인 전까지는 이전 승인본이 유효하다.
        assertThat(store.approved("C001", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), null))
                .extracting(Entry::gross).containsExactly(1_000_000L);
        assertThatThrownBy(() -> service.correct(user, a.entry().entryId(), withReason, PATH))
                .hasMessageContaining("정정본이 이미");
        assertThatThrownBy(() -> service.cancel(user, a.entry().entryId(), new CancelReq(1L, "취소"), PATH))
                .hasMessageContaining("정정본을 먼저");

        Detail ca = service.approve(user, c.entry().entryId(), new LockReq(0L), PATH);
        assertThat(ca.history()).extracting(Entry::status).containsExactly("SUPERSEDED", "APPROVED");
        assertThat(store.approved("C001", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), null))
                .extracting(Entry::gross).containsExactly(900_000L);
        assertThat(service.list(user, "2027-03", "2027-03", PATH)).singleElement()
                .extracting(Entry::revNo).isEqualTo(2);
    }

    @Test
    void 승인본을_취소하면_집계_대상에서_빠지고_다시_승인할_수_없다() {
        Detail d = service.create(user, save("DAILY", "EV-D", 150_000), PATH);
        Detail a = service.approve(user, d.entry().entryId(), new LockReq(0L), PATH);
        assertThatThrownBy(() -> service.cancel(user, a.entry().entryId(), new CancelReq(1L, " "), PATH))
                .hasMessageContaining("취소 사유");
        Detail x = service.cancel(user, a.entry().entryId(), new CancelReq(1L, "지급 취소"), PATH);
        assertThat(x.entry().status()).isEqualTo("CANCELED");
        assertThat(x.entry().cancelReason()).isEqualTo("지급 취소");
        assertThat(store.approved("C001", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 31), null)).isEmpty();
        assertThatThrownBy(() -> service.approve(user, a.entry().entryId(), new LockReq(2L), PATH))
                .hasMessageContaining("작성 중인 건만");
    }

    @Test
    void 오래된_화면의_수정_승인은_거부한다() {
        Detail d = service.create(user, save("OTHER", "EV-O", 100_000), PATH);
        service.update(user, d.entry().entryId(), new Save("S01", 10L, "OTHER", "강연료", "2027-03",
                LocalDate.of(2027, 3, 31), LocalDate.of(2027, 3, 31), 100_000L, 0L, null, 0L, true, "EV-O",
                null, 0L), PATH);
        assertThatThrownBy(() -> service.approve(user, d.entry().entryId(), new LockReq(0L), PATH))
                .hasMessageContaining("먼저 바꿨어요");
        assertThat(service.approve(user, d.entry().entryId(), new LockReq(1L), PATH).entry().incomeDetail())
                .isEqualTo("강연료");
    }

    @Test
    void 다른_법인의_건은_보이지_않고_없는_건으로_처리한다() {
        Detail d = service.create(user, save("BUSINESS", "EV-T", 100_000), PATH);
        AuthUser other = user("C002");
        assertThatThrownBy(() -> service.detail(other, d.entry().entryId(), PATH)).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.approve(other, d.entry().entryId(), new LockReq(0L), PATH))
                .hasMessageContaining("찾을 수 없어요");
        assertThat(service.list(other, "2027-03", "2027-03", PATH)).isEmpty();
        // 다른 법인에서는 같은 증빙 참조도 중복이 아니다(법인별 검사). 다만 소득자·사업장은 그 법인 것이어야 한다.
        assertThatThrownBy(() -> service.create(other, save("BUSINESS", "EV-T", 100_000), PATH))
                .hasMessageContaining("사업장");
    }

    @Test
    void 조회_결과의_소득자는_조회_로그에_남긴다() {
        Detail d = service.create(user, save("BUSINESS", "EV-L", 100_000), PATH);
        service.detail(user, d.entry().entryId(), PATH + "/1");
        verify(logger).logEach(eq(user), eq(List.of(10L)), eq(PrivacyAccessLog.Item.PAY_INFO),
                eq(PrivacyAccessLog.Action.VIEW), eq(PATH + "/1"));
    }

    @Test
    void 입력_검증() {
        assertThatThrownBy(() -> service.create(user, save("EARNED", "A", 1), PATH))
                .hasMessageContaining("소득 구분");
        assertThatThrownBy(() -> service.create(user, new Save("S01", 99L, "OTHER", null, "2027-03",
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 1), 1L, 0L, null, null, null, "A", null, null), PATH))
                .hasMessageContaining("소득자");
        assertThatThrownBy(() -> service.create(user, new Save("S01", 10L, "OTHER", null, "2027-03",
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 1), 100L, 150L, null, null, null, "A", null, null), PATH))
                .hasMessageContaining("지급액보다");
        assertThatThrownBy(() -> service.create(user, new Save("S01", 10L, "OTHER", null, "2027-03",
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 1), -1L, 0L, null, null, null, "A", null, null), PATH))
                .hasMessageContaining("0원 이상");
        assertThatThrownBy(() -> service.create(user, new Save("S01", 10L, "OTHER", null, "2027-03",
                null, LocalDate.of(2027, 3, 1), 100L, 0L, null, null, null, "A", null, null), PATH))
                .hasMessageContaining("지급일");
        assertThatThrownBy(() -> service.create(user, save("OTHER", " ", 1), PATH)).hasMessageContaining("증빙");
        assertThatThrownBy(() -> service.list(user, "2027-01", "2029-01", PATH)).hasMessageContaining("24개월");
    }

    /** lock_no 조건부 갱신과 법인 조건을 흉내 내는 메모리 가짜. C001 에만 사업장 S01·사원 10 이 있다. */
    static final class FakeStore extends WithholdingManualStore {
        private final List<Entry> rows = new ArrayList<>();
        private final List<String> enters = new ArrayList<>();
        private long seq;

        FakeStore() {
            super(null);
        }

        private Entry copy(Entry e, long id, String status, long lockNo, String approvedBy, String canceledBy,
                String cancelReason) {
            return new Entry(id, e.entryNo(), e.revNo(), e.parentId(), status, e.siteCode(), e.empId(), "E" + e.empId(),
                    "예시" + e.empId(), e.incomeKind(), e.incomeDetail(), e.payMonth(), e.payDate(), e.withholdDate(),
                    e.gross(), e.nontax(), e.taxable(), e.incomeTax(), e.localTax(), e.evidenceRef(), e.evidenceKey(),
                    e.reason(), lockNo, e.createdBy(), approvedBy, canceledBy, cancelReason, e.workDays(),
                    e.necessaryExpense(), e.expenseDeemed());
        }

        private int idx(String enterCd, long id) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).entryId() == id && enters.get(i).equals(enterCd)) {
                    return i;
                }
            }
            return -1;
        }

        private List<Entry> of(String enterCd) {
            List<Entry> out = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                if (enters.get(i).equals(enterCd)) {
                    out.add(rows.get(i));
                }
            }
            return out;
        }

        @Override public List<Entry> latest(String enterCd, LocalDate from, LocalDate to) {
            List<Entry> all = of(enterCd);
            return all.stream().filter(e -> !e.payDate().isBefore(from) && !e.payDate().isAfter(to))
                    .filter(e -> all.stream().noneMatch(o -> o.entryNo() == e.entryNo() && o.revNo() > e.revNo()))
                    .toList();
        }

        /** 유효한 승인본(공통 지급 자료 변환 대상) 확인용. 실제 변환은 PayPaymentDataStore.manualPayments. */
        List<Entry> approved(String enterCd, LocalDate from, LocalDate to, String siteCode) {
            return of(enterCd).stream().filter(e -> "APPROVED".equals(e.status()))
                    .filter(e -> !e.payDate().isBefore(from) && !e.payDate().isAfter(to))
                    .filter(e -> siteCode == null || siteCode.equals(e.siteCode())).toList();
        }

        @Override public Entry find(String enterCd, long entryId) {
            int i = idx(enterCd, entryId);
            return i < 0 ? null : rows.get(i);
        }

        @Override public List<Entry> history(String enterCd, long entryNo) {
            return of(enterCd).stream().filter(e -> e.entryNo() == entryNo)
                    .sorted(java.util.Comparator.comparingInt(Entry::revNo)).toList();
        }

        @Override public List<Entry> activeByEvidence(String enterCd, String evidenceKey) {
            return of(enterCd).stream().filter(e -> e.evidenceKey().equals(evidenceKey))
                    .filter(e -> "DRAFT".equals(e.status()) || "APPROVED".equals(e.status())).toList();
        }

        @Override public void lockTenant(String enterCd) { }

        @Override public boolean empExists(String enterCd, long empId) { return "C001".equals(enterCd) && empId == 10; }

        @Override public boolean siteExists(String enterCd, String siteCode) {
            return "C001".equals(enterCd) && "S01".equals(siteCode);
        }

        @Override public long nextEntryNo(String enterCd) {
            return of(enterCd).stream().mapToLong(Entry::entryNo).max().orElse(0) + 1;
        }

        @Override public long insert(String enterCd, Entry e, String actor) {
            long id = ++seq;
            rows.add(copy(e, id, "DRAFT", 0, null, null, null));
            enters.add(enterCd);
            return id;
        }

        @Override public int updateDraft(String enterCd, Entry e, long lockNo, String actor) {
            int i = idx(enterCd, e.entryId());
            Entry old = i < 0 ? null : rows.get(i);
            if (old == null || !"DRAFT".equals(old.status()) || old.lockNo() != lockNo) {
                return 0;
            }
            rows.set(i, copy(e, old.entryId(), "DRAFT", lockNo + 1, null, null, null));
            return 1;
        }

        private int change(String enterCd, long id, Long lockNo, Set<String> from, String to, String approvedBy,
                String canceledBy, String reason) {
            int i = idx(enterCd, id);
            Entry old = i < 0 ? null : rows.get(i);
            if (old == null || !from.contains(old.status()) || (lockNo != null && old.lockNo() != lockNo)) {
                return 0;
            }
            rows.set(i, copy(old, id, to, old.lockNo() + 1, approvedBy != null ? approvedBy : old.approvedBy(),
                    canceledBy, reason));
            return 1;
        }

        @Override public int approve(String enterCd, long entryId, long lockNo, String actor) {
            return change(enterCd, entryId, lockNo, Set.of("DRAFT"), "APPROVED", actor, null, null);
        }

        @Override public int supersede(String enterCd, long entryId, String actor) {
            return change(enterCd, entryId, null, Set.of("APPROVED"), "SUPERSEDED", null, null, null);
        }

        @Override public int cancel(String enterCd, long entryId, long lockNo, String reason, String actor) {
            return change(enterCd, entryId, lockNo, Set.of("DRAFT", "APPROVED"), "CANCELED", null, actor, reason);
        }
    }
}
