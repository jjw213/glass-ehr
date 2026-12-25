package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalRateItem;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalScope;
import com.glassehr.legalrate.LegalScopeKey;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PayRunStore.Target;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.workperiod.WorkPeriodGuard;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 지급 항목 계산 서비스(#417): 차수 단계 검사, 다시 계산하면 결과 교체, 근태 미구독 고객사의 수기·엑셀 원장 계산,
 * 가산율·규모 기준을 legal_rate·LegalScope 에서 읽는지(값이 없으면 0 대신 경고), 무급 휴직 일할.
 * 가산율 값은 seed/legal_rate_hr_current.sql 과 같은 값(근로기준법 제56조)을 목으로 돌려준다.
 */
class PayCalcServiceTest {

    private static final String ENTER = "C001";
    private static final YearMonth MONTH = YearMonth.of(2026, 11);
    private static final LocalDate DAY = MONTH.atEndOfMonth();

    private PayRunStore runs;
    private PayCalcStore store;
    private PayItemStore items;
    private PayEmpInfoStore empInfo;
    private PayrollInputStore inputs;
    private AppointmentService appointments;
    private LegalRateService legalRates;
    private LegalScope scope;
    private EnterSettingService settings;
    private PayCalcService service;
    private AuthUser user;

    @BeforeEach
    void setUp() {
        runs = mock(PayRunStore.class);
        store = mock(PayCalcStore.class);
        items = mock(PayItemStore.class);
        empInfo = mock(PayEmpInfoStore.class);
        inputs = mock(PayrollInputStore.class);
        appointments = mock(AppointmentService.class);
        legalRates = mock(LegalRateService.class);
        scope = mock(LegalScope.class);
        settings = mock(EnterSettingService.class);
        PayItemService itemService = new PayItemService(items, legalRates);
        service = new PayCalcService(runs, store, items, itemService, empInfo, inputs, appointments, legalRates,
                scope, settings, mock(WorkPeriodGuard.class));
        user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("hr");
        run("INPUT");
        when(runs.targets(ENTER, 1L)).thenReturn(List.of(new Target(10L, LocalDate.of(2020, 1, 1), null,
                false, false, false)));
        when(store.nextVersion(ENTER, 1L)).thenReturn(2L);
        when(settings.value(ENTER, EnterSettingKey.PAY_PRORATION_METHOD, DAY)).thenReturn(1);
        when(settings.value(ENTER, EnterSettingKey.PAY_MONTHLY_STD_MINUTES, DAY)).thenReturn(12540);
        when(empInfo.fixedItems(ENTER, null)).thenReturn(List.of());
        when(empInfo.wages(ENTER, 10L)).thenReturn(List.of(new PayEmpInfoStore.Wage(1L, 10L, "MONTHLY", 2_508_000L,
                LocalDate.of(2020, 1, 1), null, null, null)));
        when(appointments.leavePeriods(eq(ENTER), any(), any())).thenReturn(List.of());
        rate(LegalRateItem.OVERTIME_PREMIUM_RATE, "50");
        rate(LegalRateItem.NIGHT_PREMIUM_RATE, "50");
        rate(LegalRateItem.HOLIDAY_PREMIUM_RATE, "50");
        rate(LegalRateItem.HOLIDAY_EXCESS_PREMIUM_RATE, "100");
        when(scope.applies(LegalScopeKey.OVERTIME_PREMIUM, ENTER, DAY)).thenReturn(true);
        when(items.list(ENTER)).thenReturn(List.of(
                item("BASE", "WAGE", null, true, true),
                item("OT_PAY", "PREMIUM", "OVERTIME_MIN", false, false),
                item("BONUS_X", "INPUT", null, false, false)));
    }

    @Test
    void 근태_미구독_고객사도_수기_엑셀_원장으로_계산하고_이전_결과를_바꾼다() {
        // 근태 마감 없이 엑셀(FILE)로 넣은 연장 분 60분, 수기(MANUAL)로 넣은 금액 행
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(100L, "OVERTIME_MIN", null, 60L, "FILE"),
                ledger(101L, "BONUS_X", 30_000L, null, "MANUAL")));

        service.calculate(user, 1L);

        PayCalcEngine.Result r = saved();
        assertThat(r.warnings()).isEmpty();
        assertThat(amount(r, "BASE")).isEqualTo(2_508_000L);
        // legal-fixtures payroll-overtime-premium.csv night_overtime_30: 60분 → 18000원
        assertThat(amount(r, "OT_PAY")).isEqualTo(18_000L);
        assertThat(amount(r, "BONUS_X")).isEqualTo(30_000L);
        var order = inOrder(store);
        // 다음 버전은 이전 결과를 지우기 전에 구한다(지운 뒤면 늘 1)
        order.verify(store).nextVersion(ENTER, 1L);
        order.verify(store).deleteRun(ENTER, 1L);
        order.verify(store).insert(eq(ENTER), eq(1L), any(), any(), eq(2L), eq("hr"));
    }

    @Test
    void 원장_입력이_없으면_0이_아니라_출처_없음_경고() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());

        service.calculate(user, 1L);

        PayCalcEngine.Result r = saved();
        assertThat(r.lines()).extracting(PayCalcEngine.Line::code).containsExactly("BASE");
        assertThat(r.warnings()).extracting(PayCalcEngine.Warning::itemCode).contains("OT_PAY", "BONUS_X");
        assertThat(r.warnings()).allMatch(w -> w.message().contains("출처가 없어요"));
    }

    @Test
    void 규모_미적용이면_연장근로는_100퍼센트() {
        when(scope.applies(LegalScopeKey.OVERTIME_PREMIUM, ENTER, DAY)).thenReturn(false);
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(ledger(100L, "OVERTIME_MIN", null, 60L,
                "FILE")));

        service.calculate(user, 1L);

        // legal-fixtures night_overtime_4: 4명 사업장 60분 → 12000원
        assertThat(amount(saved(), "OT_PAY")).isEqualTo(12_000L);
    }

    @Test
    void 가산율_legal_rate가_없으면_가산수당은_계산하지_않고_경고() {
        when(legalRates.getEffective(LegalRateItem.NIGHT_PREMIUM_RATE, DAY))
                .thenThrow(mock(LegalRateException.class));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(ledger(100L, "OVERTIME_MIN", null, 60L,
                "FILE")));

        service.calculate(user, 1L);

        PayCalcEngine.Result r = saved();
        assertThat(r.lines()).extracting(PayCalcEngine.Line::code).doesNotContain("OT_PAY");
        assertThat(r.warnings()).anyMatch(w -> "OT_PAY".equals(w.itemCode()) && w.code().equals("RATE_MISSING"));
    }

    @Test
    void 무급_휴직_기간은_달력_일수_일할에서_뺀다() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        // 11월 21일부터 휴직(복귀 예정 12월) → 11월 지급 20일 / 30일
        when(appointments.leavePeriods(eq(ENTER), any(), any())).thenReturn(List.of(new LeavePeriodView(10L, 5L,
                LocalDate.of(2026, 11, 21), LocalDate.of(2027, 2, 28), null, null, "개인 사유", "PERSONAL")));

        service.calculate(user, 1L);

        // 2,508,000 × 20 / 30 = 1,672,000
        assertThat(amount(saved(), "BASE")).isEqualTo(1_672_000L);
    }

    @Test
    void 연봉은_12로_나눠_원_미만_절사() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        when(empInfo.wages(ENTER, 10L)).thenReturn(List.of(new PayEmpInfoStore.Wage(1L, 10L, "ANNUAL", 30_000_005L,
                LocalDate.of(2020, 1, 1), null, null, null)));

        service.calculate(user, 1L);

        assertThat(amount(saved(), "BASE")).isEqualTo(2_500_000L);
    }

    @Test
    void 확정_뒤에는_다시_계산을_거부한다() {
        run("CONFIRMED");

        assertThatThrownBy(() -> service.calculate(user, 1L)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("다시 계산할 수 없어요");
        verify(store, never()).deleteRun(anyString(), anyLong());
    }

    @Test
    void 계산_단계에서는_다시_계산할_수_있다() {
        run("CALCULATED");
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());

        service.calculate(user, 1L);

        verify(store, times(1)).deleteRun(ENTER, 1L);
    }

    @Test
    void 다른_법인_차수는_404() {
        when(runs.find(ENTER, 99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.calculate(user, 99L)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("찾을 수 없어요");
    }

    private void run(String stage) {
        Run run = new Run(1L, MONTH, 1, "REGULAR", "11월 정기", LocalDate.of(2026, 12, 10), "INTERNAL", stage, null,
                LocalDateTime.of(2026, 11, 30, 9, 0));
        when(runs.find(ENTER, 1L)).thenReturn(Optional.of(run));
        when(runs.lock(ENTER, 1L)).thenReturn(Optional.of(run));
    }

    private void rate(LegalRateItem item, String value) {
        when(legalRates.getEffective(item, DAY)).thenReturn(new LegalRateRow(item.name(), LocalDate.of(2018, 3, 20),
                null, new BigDecimal(value), "PERCENT", "근로기준법 제56조", null));
    }

    private static PayItemStore.Row item(String code, String method, String premium, boolean ordinary,
            boolean prorate) {
        return new PayItemStore.Row(1L, code, code, "PAY", "TAXABLE", null, false, ordinary, false, true,
                LocalDate.of(2020, 1, 1), null, method, null, premium, prorate);
    }

    private static PayrollInputStore.Row ledger(long id, String code, Long amount, Long quantity, String source) {
        return new PayrollInputStore.Row(id, 10L, "202611", code, amount, quantity, quantity == null ? null : "MINUTE",
                source, "ref-" + id, null, "ACTIVE", "hr", LocalDateTime.of(2026, 11, 30, 9, 0), null, null, null);
    }

    private PayCalcEngine.Result saved() {
        ArgumentCaptor<PayCalcEngine.Result> c = ArgumentCaptor.forClass(PayCalcEngine.Result.class);
        verify(store).insert(eq(ENTER), eq(1L), c.capture(), any(), anyLong(), anyString());
        return c.getValue();
    }

    private static long amount(PayCalcEngine.Result r, String code) {
        return new ArrayList<>(r.lines()).stream().filter(l -> l.code().equals(code)).findFirst().orElseThrow()
                .amount();
    }
}
