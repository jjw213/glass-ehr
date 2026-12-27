package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.payroll.BonusRuleService.SaveRequest;
import com.glassehr.payroll.BonusRuleStore.Row;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 상여 지급 규칙(V150, 2026-12-27): 검사·지급월 정리·겹침 거부·적용 월 판단. */
class BonusRuleServiceTest {

    private static final String ENTER = "C001";
    private static final AuthUser USER = new AuthUser("T001", ENTER, ENTER, "pay1", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");
    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);

    private BonusRuleStore store;
    private PayItemStore items;
    private BonusRuleService service;

    @BeforeEach
    void setUp() {
        store = mock(BonusRuleStore.class);
        items = mock(PayItemStore.class);
        service = new BonusRuleService(store, items);
        when(items.list(ENTER)).thenReturn(List.of(
                new PayItemStore.Row(1L, "BONUS", "상여", "PAY", "TAXABLE", null, true, false, false, true, JAN, null,
                        "INPUT", null, null, false),
                new PayItemStore.Row(2L, "BASE_PAY", "기본급", "PAY", "TAXABLE", null, true, true, true, true, JAN, null,
                        "WAGE", null, null, true),
                new PayItemStore.Row(3L, "UNION_FEE", "조합비", "DEDUCT", "TAXABLE", null, false, false, false, true, JAN,
                        null, "INPUT", null, null, false)));
        when(store.insert(eq(ENTER), any(), eq("pay1"))).thenReturn(5L);
        when(store.find(ENTER, 5L)).thenReturn(Optional.of(rule(5L, true, List.of(1, 7), JAN, null)));
    }

    private static Row rule(long id, boolean use, List<Integer> months, LocalDate from, LocalDate to) {
        return new Row(id, "BONUS", "정기상여", BigDecimal.valueOf(100), months, from, to, use, null);
    }

    private static SaveRequest req(String code, String rate, List<Integer> months, LocalDate from, LocalDate to) {
        return new SaveRequest(code, " 정기상여 ", rate == null ? null : new BigDecimal(rate), months, from, to, null, " ");
    }

    @Test
    void 지급월을_정렬_중복_제거하고_이름_메모를_다듬어_저장한다() {
        service.create(USER, req("BONUS", "100", List.of(7, 1, 7), JAN, null));
        ArgumentCaptor<Row> saved = ArgumentCaptor.forClass(Row.class);
        verify(store).insert(eq(ENTER), saved.capture(), eq("pay1"));
        assertThat(saved.getValue().payMonths()).containsExactly(1, 7);
        assertThat(saved.getValue().ruleName()).isEqualTo("정기상여");
        assertThat(saved.getValue().memo()).isNull();
        assertThat(saved.getValue().use()).isTrue();
        assertThat(BonusRuleStore.monthsText(saved.getValue().payMonths())).isEqualTo("01,07");
    }

    @Test
    void 지급월_말일에_적용되는_항목_버전만_검사한다() {
        LocalDate change = LocalDate.of(2026, 7, 16);
        when(items.list(ENTER)).thenReturn(List.of(
                new PayItemStore.Row(1L, "BONUS", "상여", "PAY", "TAXABLE", null, true, false, false, true,
                        JAN, change.minusDays(1), "FIXED", "1000", null, false),
                new PayItemStore.Row(2L, "BONUS", "상여", "PAY", "TAXABLE", null, true, false, false, true,
                        change, null)));

        service.create(USER, req("BONUS", "100", List.of(1), change, null));
        service.update(USER, 5L, req("BONUS", "100", List.of(7), JAN, change.minusDays(1)));
        verify(store).insert(eq(ENTER), any(), eq("pay1"));
        verify(store).update(eq(ENTER), any(), eq("pay1"));
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "100", List.of(6, 7), JAN, null)))
                .hasMessageContaining("원장 금액");
    }

    @Test
    void 잘못된_값은_400() {
        assertThatThrownBy(() -> service.create(USER, req("NOPE", "100", List.of(1), JAN, null))).hasMessageContaining("급여항목");
        assertThatThrownBy(() -> service.create(USER, req("BASE_PAY", "100", List.of(1), JAN, null))).hasMessageContaining("원장 금액");
        assertThatThrownBy(() -> service.create(USER, req("UNION_FEE", "100", List.of(1), JAN, null))).hasMessageContaining("원장 금액");
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "0", List.of(1), JAN, null))).hasMessageContaining("지급률");
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "1.00001", List.of(1), JAN, null))).hasMessageContaining("지급률");
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "10000.1", List.of(1), JAN, null))).hasMessageContaining("지급률");
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "100", List.of(13), JAN, null))).hasMessageContaining("지급월");
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "100", List.of(), JAN, null))).hasMessageContaining("지급월");
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "100", List.of(1), null, null))).hasMessageContaining("시작일");
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "100", List.of(1), JAN, JAN.minusDays(1))))
                .hasMessageContaining("종료일");
        verify(store, never()).insert(any(), any(), any());
    }

    @Test
    void 같은_항목에서_기간과_지급월이_겹치는_사용_중_규칙은_409() {
        when(store.forItem(ENTER, "BONUS")).thenReturn(List.of(rule(1L, true, List.of(1, 7), JAN, null),
                rule(2L, false, List.of(12), JAN, null), rule(3L, true, List.of(12), JAN, LocalDate.of(2026, 6, 30))));
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "50", List.of(7), LocalDate.of(2026, 3, 1), null)))
                .hasMessageContaining("겹치는");
        // 사용 안 함 규칙·지난 기간 규칙과는 겹쳐도 된다
        service.create(USER, req("BONUS", "50", List.of(12), LocalDate.of(2026, 7, 1), null));
        // 자기 자신은 빼고 본다
        when(store.find(ENTER, 1L)).thenReturn(Optional.of(rule(1L, true, List.of(1, 7), JAN, null)));
        service.update(USER, 1L, req("BONUS", "150", List.of(1, 7), JAN, null));
        verify(store).update(eq(ENTER), any(), eq("pay1"));
    }

    @Test
    void 적용_월은_사용_중_기간_지급월이_모두_맞을_때() {
        Row r = rule(1L, true, List.of(1, 7), LocalDate.of(2026, 1, 15), LocalDate.of(2026, 7, 10));
        assertThat(r.appliesTo(YearMonth.of(2026, 1))).isTrue();
        assertThat(r.appliesTo(YearMonth.of(2026, 7))).isTrue();
        assertThat(r.appliesTo(YearMonth.of(2026, 2))).isFalse();
        assertThat(r.appliesTo(YearMonth.of(2027, 1))).isFalse();
        assertThat(rule(1L, false, List.of(1), JAN, null).appliesTo(YearMonth.of(2026, 1))).isFalse();
    }

    @Test
    void 월중에_규칙이_바뀌어도_같은_귀속월에_지급하면_거부한다() {
        LocalDate end = LocalDate.of(2026, 7, 15);
        when(store.forItem(ENTER, "BONUS")).thenReturn(List.of(rule(1L, true, List.of(1, 7), JAN, end)));
        assertThatThrownBy(() -> service.create(USER, req("BONUS", "50", List.of(7), end.plusDays(1), null)))
                .hasMessageContaining("겹치는");
        verify(store, never()).insert(any(), any(), any());
        // 공통 지급월인 1월은 두 규칙이 함께 적용되는 기간에 없다.
        service.create(USER, req("BONUS", "50", List.of(1), end.minusDays(1), null));
        verify(store).insert(eq(ENTER), any(), eq("pay1"));
    }
}
