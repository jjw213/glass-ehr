package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayItemService.NontaxLimit;
import com.glassehr.payroll.PayItemService.SaveRequest;
import com.glassehr.payroll.PayItemStore.NontaxKind;
import com.glassehr.payroll.PayItemStore.Row;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/**
 * 급여항목 마스터(#297) 단위 테스트: CRUD·적용 기간·기본 과세·원장 참조 무결성·비과세 한도 조회 장치.
 * 비과세 종류·한도는 법령 정답이 아니라 장치 확인용 가짜 값(TEST_KIND, 12,345원)이다. 법령 정답 검사는 legal-fixtures 테스트가 한다.
 */
class PayItemServiceTest {

    private static final String ENTER = "E01";
    private static final AuthUser HR = mock(AuthUser.class);
    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);

    private PayItemStore store;
    private LegalRateService legalRates;
    private PayItemService service;

    private static Row row(long id, String code, String kind, LocalDate from, LocalDate to) {
        return new Row(id, code, "항목", kind, "TAXABLE", null, false, false, false, true, from, to);
    }

    private static SaveRequest req(String code, String tax, String nontax, LocalDate from, LocalDate to) {
        return new SaveRequest(code, "식대", "PAY", tax, nontax, true, false, true, null, from, to);
    }

    @BeforeEach
    void setUp() {
        store = mock(PayItemStore.class);
        legalRates = mock(LegalRateService.class);
        service = new PayItemService(store, legalRates);
        when(HR.enterCd()).thenReturn(ENTER);
        when(HR.loginId()).thenReturn("pay1");
        when(store.insert(eq(ENTER), any(), eq("pay1"))).thenReturn(5L);
        when(store.find(ENTER, 5L)).thenReturn(Optional.of(row(5, "MEAL", "PAY", JAN, null)));
        when(store.nontaxKind("TEST_KIND")).thenReturn(Optional.of(
                new NontaxKind("TEST_KIND", "시험 종류", "시험 근거", "TEST_LIMIT", "MONTH")));
    }

    private Row inserted() {
        ArgumentCaptor<Row> c = ArgumentCaptor.forClass(Row.class);
        verify(store).insert(eq(ENTER), c.capture(), eq("pay1"));
        return c.getValue();
    }

    @Test
    void 휴직_중_지급은_입퇴사_일할과_별개로_저장한다() {
        service.create(HR, new SaveRequest("MEAL", "식대", "PAY", null, null, false, false, false, true,
                JAN, null, "FIXED", null, null, false, true));
        assertThat(inserted().payDuringLeave()).isTrue();
    }

    @Test
    void 과세_구분을_비우면_과세로_저장한다() {
        service.create(HR, req("MEAL", null, null, JAN, null));
        Row r = inserted();
        assertThat(r.payDuringLeave()).isFalse();
        assertThat(r.taxType()).isEqualTo("TAXABLE");
        assertThat(r.nontaxKind()).isNull();
        assertThat(r.use()).isTrue();
        assertThat(r.insurance()).isTrue();
        assertThat(r.averageWage()).isTrue();
    }

    @Test
    void 비과세는_등록된_비과세_종류를_고른_경우만() {
        service.create(HR, req("MEAL", "NONTAX", "TEST_KIND", JAN, null));
        assertThat(inserted().nontaxKind()).isEqualTo("TEST_KIND");
        assertThatThrownBy(() -> service.create(HR, req("MEAL2", "NONTAX", null, JAN, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.create(HR, req("MEAL2", "NONTAX", "NO_KIND", JAN, null)))
                .isInstanceOf(PayrollInputException.class);
        // 종류만 고르고 과세 구분을 비우면 과세(기본값)라 종류는 받지 않는다.
        assertThatThrownBy(() -> service.create(HR, req("MEAL2", null, "TEST_KIND", JAN, null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 등록은_법인_행을_먼저_잠그고_같은_코드_버전을_읽는다() {
        service.create(HR, req("MEAL", null, null, JAN, null));
        var order = org.mockito.Mockito.inOrder(store);
        order.verify(store).lockEnter(ENTER);
        order.verify(store).lockCode(ENTER, "MEAL");
        order.verify(store).insert(eq(ENTER), any(), eq("pay1"));
    }

    @Test
    void 코드_형식과_시스템_입력_항목_코드는_거부한다() {
        assertThatThrownBy(() -> service.create(HR, req("meal", null, null, JAN, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.create(HR, req("OVERTIME_MIN", null, null, JAN, null)))
                .isInstanceOf(PayrollInputException.class);
        verify(store, never()).insert(any(), any(), any());
    }

    @Test
    void 공제_항목은_과세_보험_임금_구분을_받지_않는다() {
        SaveRequest deduct = new SaveRequest("UNION_FEE", "조합비", "DEDUCT", null, null, false, false, false, null,
                JAN, null);
        service.create(HR, deduct);
        assertThat(inserted().itemKind()).isEqualTo("DEDUCT");
        SaveRequest bad = new SaveRequest("UNION_FEE2", "조합비", "DEDUCT", null, null, true, false, false, null,
                JAN, null);
        assertThatThrownBy(() -> service.create(HR, bad)).isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 공제_항목은_원장_금액이나_계산식만() {
        service.create(HR, new SaveRequest("UNION_PCT", "노조회비", "DEDUCT", null, null, false, false, false, null, JAN,
                null, "FORMULA", "floor(ITEM_BASE_PAY * 0.01, 0)", null, null));
        assertThat(inserted().calcMethod()).isEqualTo("FORMULA");
        assertThatThrownBy(() -> service.create(HR, new SaveRequest("UNION_FIX", "노조회비", "DEDUCT", null, null, false,
                false, false, null, JAN, null, "FIXED", null, null, null))).isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 같은_코드의_적용_기간은_겹칠_수_없고_이어_붙일_수_있다() {
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(row(1, "MEAL", "PAY", JAN, LocalDate.of(2026, 6, 30))));
        assertThatThrownBy(() -> service.create(HR, req("MEAL", null, null, LocalDate.of(2026, 6, 30), null)))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        service.create(HR, req("MEAL", "NONTAX", "TEST_KIND", LocalDate.of(2026, 7, 1), null));
        assertThat(inserted().effectiveFrom()).isEqualTo(LocalDate.of(2026, 7, 1));
    }

    @Test
    void 종료일이_시작일보다_앞이면_거부하고_같은_코드는_지급_공제가_같아야_한다() {
        assertThatThrownBy(() -> service.create(HR, req("MEAL", null, null, JAN, JAN.minusDays(1))))
                .isInstanceOf(PayrollInputException.class);
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(row(1, "MEAL", "DEDUCT", JAN, LocalDate.of(2026, 6, 30))));
        assertThatThrownBy(() -> service.create(HR, req("MEAL", null, null, LocalDate.of(2026, 7, 1), null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 수정은_코드를_바꾸지_않고_다른_법인_항목은_404() {
        Row cur = row(1, "MEAL", "PAY", JAN, null);
        when(store.find(ENTER, 1L)).thenReturn(Optional.of(cur));
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(cur));
        service.update(HR, 1L, req("OTHER", null, null, JAN, LocalDate.of(2026, 12, 31)));
        ArgumentCaptor<Row> c = ArgumentCaptor.forClass(Row.class);
        verify(store).update(eq(ENTER), c.capture(), eq("pay1"));
        assertThat(c.getValue().itemCode()).isEqualTo("MEAL");
        assertThat(c.getValue().payItemId()).isEqualTo(1L);
        assertThat(c.getValue().effectiveTo()).isEqualTo(LocalDate.of(2026, 12, 31));

        when(store.find(ENTER, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.update(HR, 99L, req("MEAL", null, null, JAN, null)))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.delete(HR, 99L))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 원장이_쓰는_귀속월을_빼는_삭제_기간_변경은_409() {
        Row cur = row(1, "MEAL", "PAY", JAN, null);
        when(store.find(ENTER, 1L)).thenReturn(Optional.of(cur));
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(cur));
        when(store.ledgerMonths(ENTER, "MEAL")).thenReturn(List.of("202603"));
        assertThatThrownBy(() -> service.delete(HR, 1L))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).delete(any(), anyLong());
        // 3월 말일 전에 끝내면 3월 원장 행을 덮는 버전이 없어진다.
        assertThatThrownBy(() -> service.update(HR, 1L, req("MEAL", null, null, JAN, LocalDate.of(2026, 3, 30))))
                .isInstanceOf(PayrollInputException.class);
        // 3월 말일까지 덮으면 된다. 사용 안 함으로 바꾸는 것도 된다.
        service.update(HR, 1L, req("MEAL", null, null, JAN, LocalDate.of(2026, 3, 31)));
        service.update(HR, 1L, new SaveRequest("MEAL", "식대", "PAY", null, null, false, false, false, false, JAN, null));
        // 원장이 쓰는 항목은 지급/공제를 바꿀 수 없다.
        assertThatThrownBy(() -> service.update(HR, 1L,
                new SaveRequest("MEAL", "식대", "DEDUCT", null, null, false, false, false, null, JAN, null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 원장이_쓰지_않는_버전은_삭제할_수_있다() {
        Row cur = row(1, "MEAL", "PAY", JAN, null);
        when(store.find(ENTER, 1L)).thenReturn(Optional.of(cur));
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(cur));
        when(store.ledgerMonths(ENTER, "MEAL")).thenReturn(List.of());
        service.delete(HR, 1L);
        verify(store).delete(ENTER, 1L);
    }

    @Test
    void 고정_수당이_쓰는_항목은_구분_변경과_마지막_버전_삭제가_409() {
        Row old = row(1, "MEAL", "PAY", JAN, LocalDate.of(2026, 3, 31));
        Row cur = row(2, "MEAL", "PAY", LocalDate.of(2026, 4, 1), null);
        when(store.find(ENTER, 1L)).thenReturn(Optional.of(old));
        when(store.find(ENTER, 2L)).thenReturn(Optional.of(cur));
        when(store.ledgerMonths(ENTER, "MEAL")).thenReturn(List.of());
        when(store.fixedItemUsed(ENTER, "MEAL")).thenReturn(true);
        // 다른 버전이 남으면 삭제할 수 있다.
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(old, cur));
        service.delete(HR, 1L);
        verify(store).delete(ENTER, 1L);
        // 마지막 버전은 삭제할 수 없다.
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(cur));
        assertThatThrownBy(() -> service.delete(HR, 2L))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).delete(ENTER, 2L);
        // 지급을 공제로 바꿀 수 없다.
        assertThatThrownBy(() -> service.update(HR, 2L,
                new SaveRequest("MEAL", "식대", "DEDUCT", null, null, false, false, false, null,
                        LocalDate.of(2026, 4, 1), null)))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).update(any(), any(), any());
    }

    @Test
    void 원장_쓰기는_귀속월_말일에_적용되는_사용_중인_버전만() {
        Row old = row(1, "MEAL", "PAY", JAN, LocalDate.of(2026, 3, 31));
        Row off = new Row(2, "MEAL", "항목", "PAY", "TAXABLE", null, false, false, false, false,
                LocalDate.of(2026, 4, 1), null);
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(old, off));
        assertThat(service.lockForLedger(ENTER, "MEAL", YearMonth.of(2026, 3)).payItemId()).isEqualTo(1L);
        assertThatThrownBy(() -> service.lockForLedger(ENTER, "MEAL", YearMonth.of(2026, 4)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.lockForLedger(ENTER, "MEAL", YearMonth.of(2025, 12)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 취소_정산은_사용_중지된_버전도_잠가_쓴다() {
        Row old = row(1, "MEAL", "PAY", JAN, LocalDate.of(2026, 3, 31));
        Row off = new Row(2, "MEAL", "항목", "PAY", "TAXABLE", null, false, false, false, false,
                LocalDate.of(2026, 4, 1), null);
        when(store.lockCode(ENTER, "MEAL")).thenReturn(List.of(old, off));
        assertThat(service.lockForSettlement(ENTER, "MEAL", YearMonth.of(2026, 4)).payItemId()).isEqualTo(2L);
        assertThatThrownBy(() -> service.lockForSettlement(ENTER, "MEAL", YearMonth.of(2025, 12)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 비과세_한도는_종류에_등록된_legal_rate_항목을_기준일로_읽는다() {
        LocalDate day = LocalDate.of(2026, 5, 31);
        when(legalRates.getEffective("TEST_LIMIT", day)).thenReturn(new LegalRateRow("TEST_LIMIT", JAN, null,
                new BigDecimal("12345"), "WON", "시험", null));
        NontaxLimit l = service.nontaxLimit("TEST_KIND", day);
        assertThat(l.limitWon()).isEqualTo(12345L);
        assertThat(l.limitPeriod()).isEqualTo("MONTH");
        assertThat(l.limitMissing()).isFalse();
    }

    @Test
    void 한도_값이_없으면_기본값_없이_실패하고_목록에는_미등록으로_보인다() {
        LegalRateException missing = mock(LegalRateException.class);
        when(legalRates.getEffective(eq("TEST_LIMIT"), any())).thenThrow(missing);
        assertThatThrownBy(() -> service.nontaxLimit("TEST_KIND", JAN)).isSameAs(missing);
        when(store.nontaxKinds()).thenReturn(List.of(
                new NontaxKind("TEST_KIND", "시험 종류", "시험 근거", "TEST_LIMIT", "MONTH"),
                new NontaxKind("NO_LIMIT", "한도 없음", "시험 근거", null, null)));
        List<NontaxLimit> all = service.nontaxKinds(JAN);
        assertThat(all).extracting(NontaxLimit::limitMissing).containsExactly(true, false);
        assertThat(all.get(1).limitWon()).isNull();
    }

    @Test
    void 한도_단위가_WON_이_아니면_실패한다() {
        when(legalRates.getEffective("TEST_LIMIT", JAN)).thenReturn(new LegalRateRow("TEST_LIMIT", JAN, null,
                new BigDecimal("10"), "PERCENT", "시험", null));
        assertThatThrownBy(() -> service.nontaxLimit("TEST_KIND", JAN)).isInstanceOf(IllegalStateException.class);
    }
}
