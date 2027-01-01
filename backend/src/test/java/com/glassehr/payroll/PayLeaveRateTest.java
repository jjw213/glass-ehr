package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.payroll.PayCalcEngine.CalcMethod;
import com.glassehr.payroll.PayCalcEngine.EmpInput;
import com.glassehr.payroll.PayCalcEngine.Item;
import com.glassehr.payroll.PayCalcEngine.LeaveRate;
import com.glassehr.payroll.PayCalcEngine.Line;
import com.glassehr.payroll.PayCalcEngine.Proration;
import com.glassehr.payroll.PayCalcEngine.Rates;
import com.glassehr.payroll.PayCalcEngine.Result;
import com.glassehr.payroll.PayLeaveRateService.SaveRequest;
import com.glassehr.payroll.PayLeaveRateStore.LeaveType;
import com.glassehr.payroll.PayLeaveRateStore.Rule;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.BitSet;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/** 휴직 종류별 급여 지급률(#571): 적용 순서(입퇴사 일할·#494 뒤)·기간 경계·계산 근거·원 미만 절사, 설정 검증·확정 월·권한. */
class PayLeaveRateTest {

    private static final Rates RATES = new Rates(BigDecimal.valueOf(50), BigDecimal.valueOf(50),
            BigDecimal.valueOf(50), BigDecimal.valueOf(100), true);
    private static final YearMonth JUNE = YearMonth.of(2026, 6);
    private static final Item BASE = new Item("BASE", "기본급", CalcMethod.WAGE, null, null, true, "TAXABLE", null, true);
    private static final Item TEAM = new Item("TEAM", "직책수당", CalcMethod.FIXED, null, null, false, "TAXABLE", null,
            false);
    private static final Item KEEP = new Item("KEEP", "유지수당", CalcMethod.FIXED, null, null, false, "TAXABLE", null,
            false, true);

    private static Line line(Result r, String code) {
        return r.lines().stream().filter(l -> l.code().equals(code)).findFirst().orElseThrow();
    }

    private static Result calc(Proration pr, Item... items) {
        EmpInput in = new EmpInput(1L, 3_000_000L, "월급", Map.of("TEAM", 200_000L, "KEEP", 100_000L), Map.of(), pr,
                null);
        return PayCalcEngine.calculate(List.of(items), in, RATES, Map.of());
    }

    private static LeaveRate rate(String item, String pct, int days, boolean unpaid) {
        return new LeaveRate(item, "SICK", "병가휴직", new BigDecimal(pct), days, unpaid);
    }

    // ---- 계산 엔진: 순서·근거·절사 ----

    @Test
    void 유급_여부_미확인_휴직일은_일할_항목에서_빠졌다가_지급률만큼_돌아온다() {
        // #494: 비육아 휴직 10일은 일할 대상에서 제외(20/30). 지급률 50% → 20 + 10 × 50% = 25일
        Proration pr = Proration.calendarDays(JUNE, null, null, 0, 10)
                .withLeaveRates(List.of(rate("BASE", "50", 10, false)));
        Line l = line(calc(pr, BASE), "BASE");
        assertThat(l.amount()).isEqualTo(2_500_000);
        assertThat(l.basis()).contains("25/30일").contains("휴직 지급률 병가휴직 10일 × 50%")
                .contains("유급 여부 미확인 10일");
    }

    @Test
    void 일할_안_하는_항목은_미확인_휴직일을_전액에서_지급률로_바꾸고_원미만은_한번만_버린다() {
        // #494: 일할 대상 아님 → 미확인 휴직일도 전액(30/30). 지급률 33.33% → 20 + 3.333 = 23.333일
        // 200,000 × 23.333/30 = 155,553.33… → 155,553
        Proration pr = Proration.calendarDays(JUNE, null, null, 0, 10)
                .withLeaveRates(List.of(rate("TEAM", "33.33", 10, false)));
        assertThat(line(calc(pr, TEAM), "TEAM").amount()).isEqualTo(155_553);
    }

    @Test
    void 일할하지_않는_계산식도_해당_항목의_휴직_지급률을_월_금액에_한번만_적용한다() {
        Item extra = new Item("EXTRA", "추가수당", CalcMethod.FORMULA, "300000", null, false, "TAXABLE", null, false);
        Item linked = new Item("LINKED", "연동수당", CalcMethod.FORMULA, "ITEM_BASE", null, false, "TAXABLE", null, false);
        Proration pr = Proration.calendarDays(JUNE, null, null, 0, 10)
                .withLeaveRates(List.of(rate("EXTRA", "50", 10, false), rate("LINKED", "50", 10, false)));

        Result result = calc(pr, BASE, extra, linked);
        assertThat(line(result, "EXTRA").amount()).isEqualTo(250_000);
        assertThat(line(result, "EXTRA").basis()).contains("25/30일", "휴직 지급률 병가휴직 10일 × 50%");
        assertThat(line(result, "LINKED").amount()).isEqualTo(2_500_000);
    }

    @Test
    void 무급_육아휴직일은_0에서_지급률만큼만_더한다() {
        // #494: 육아휴직 10일 무급 → 20/30. 회사 정책 30% → 20 + 3 = 23일. 200,000 × 23/30 = 153,333.33… → 153,333
        Proration pr = Proration.calendarDays(JUNE, null, null, 10, 0)
                .withLeaveRates(List.of(rate("TEAM", "30", 10, true)));
        Result r = calc(pr, TEAM, BASE);
        assertThat(line(r, "TEAM").amount()).isEqualTo(153_333);
        // 규칙 없는 항목은 #494 그대로
        assertThat(line(r, "BASE").amount()).isEqualTo(2_000_000);
    }

    @Test
    void 휴직중_지급_항목도_규칙이_있으면_지급률로_줄인다() {
        Proration pr = Proration.calendarDays(JUNE, null, null, 10, 0)
                .withLeaveRates(List.of(rate("KEEP", "70", 10, true)));
        // 100,000 × (30 − 10 + 7)/30 = 90,000
        assertThat(line(calc(pr, KEEP), "KEEP").amount()).isEqualTo(90_000);
    }

    @Test
    void 입사_일할_뒤에_휴직_지급률을_적용한다() {
        // 11월 6일 입사(재직 25일), 미확인 휴직 10일 50% → 25 − 10 + 5 = 20일 → 2,000,000
        Proration pr = Proration.calendarDays(YearMonth.of(2026, 11), LocalDate.of(2026, 11, 6), null, 0, 10)
                .withLeaveRates(List.of(rate("BASE", "50", 10, false)));
        Line l = line(calc(pr, BASE), "BASE");
        assertThat(l.amount()).isEqualTo(2_000_000);
        assertThat(l.basis()).contains("입사 2026-11-06").contains("20/30일");
    }

    @Test
    void 지급률이_다른_두_구간은_각각_더한다() {
        Proration pr = Proration.calendarDays(JUNE, null, null, 0, 20)
                .withLeaveRates(List.of(rate("BASE", "50", 10, false), rate("BASE", "0", 10, false)));
        // 10 + 5 + 0 = 15일
        assertThat(line(calc(pr, BASE), "BASE").amount()).isEqualTo(1_500_000);
    }

    // ---- 규칙 → 일수: 기간 경계 ----

    private static Rule rule(long id, String type, String item, String pct, LocalDate from, LocalDate to) {
        return new Rule(id, type, type + "명", item, new BigDecimal(pct), from, to, null);
    }

    private static LeavePeriodView leave(String type, LocalDate start, LocalDate end) {
        return new LeavePeriodView(1L, 1L, start, end, end, null, null, type);
    }

    @Test
    void 규칙_시작일_종료일을_포함해_날마다_센다() {
        LocalDate first = JUNE.atDay(1);
        LocalDate last = JUNE.atEndOfMonth();
        List<Rule> rules = List.of(
                rule(1, "SICK", "BASE", "50", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 10)),
                rule(2, "SICK", "BASE", "70", LocalDate.of(2026, 6, 11), null),
                rule(3, "OTHER", "BASE", "10", first, null));
        List<LeaveRate> out = PayCalcService.leaveRates(List.of(leave("SICK", first, last)), first, last, new BitSet(),
                rules);
        assertThat(out).containsExactly(new LeaveRate("BASE", "SICK", "SICK명", new BigDecimal("50"), 10, false),
                new LeaveRate("BASE", "SICK", "SICK명", new BigDecimal("70"), 20, false));
    }

    @Test
    void 규칙_기간_밖과_재직_구간_밖_휴직일은_세지_않고_겹친_휴직은_하루만() {
        LocalDate first = JUNE.atDay(1);
        LocalDate last = JUNE.atEndOfMonth();
        List<Rule> rules = List.of(rule(1, "SICK", "BASE", "50", LocalDate.of(2026, 6, 16), null));
        BitSet unpaid = new BitSet();
        // 재직 6/1~6/20(퇴사), 휴직 5/20~6/30 과 겹친 6/18~6/25
        List<LeaveRate> out = PayCalcService.leaveRates(List.of(leave("SICK", LocalDate.of(2026, 5, 20), last),
                leave("SICK", LocalDate.of(2026, 6, 18), LocalDate.of(2026, 6, 25))), first, LocalDate.of(2026, 6, 20),
                unpaid, rules);
        assertThat(out).containsExactly(new LeaveRate("BASE", "SICK", "SICK명", new BigDecimal("50"), 5, false));
        assertThat(PayCalcService.leaveRates(List.of(leave("SICK", first, last)), first, last, unpaid, List.of()))
                .isEmpty();
    }

    @Test
    void 무급_여부는_날마다_따로_넘긴다() {
        LocalDate first = JUNE.atDay(1);
        LocalDate last = JUNE.atEndOfMonth();
        BitSet unpaid = new BitSet();
        unpaid.set(1, 6); // 6/1~6/5 육아휴직(무급)
        List<LeaveRate> out = PayCalcService.leaveRates(List.of(leave("PAR", first, LocalDate.of(2026, 6, 10))),
                first, last, unpaid, List.of(rule(1, "PAR", "TEAM", "40", first, null)));
        assertThat(out).containsExactly(new LeaveRate("TEAM", "PAR", "PAR명", new BigDecimal("40"), 5, true),
                new LeaveRate("TEAM", "PAR", "PAR명", new BigDecimal("40"), 5, false));
    }

    // ---- 설정: 검증·겹침·확정 월 ----

    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");
    private final PayLeaveRateStore store = mock(PayLeaveRateStore.class);
    private final PayItemStore items = mock(PayItemStore.class);
    private final WorkPeriodGuard periods = mock(WorkPeriodGuard.class);
    private final PayLeaveRateService service = new PayLeaveRateService(store, items, periods);

    private static PayItemStore.Row item(String code, String kind, String method) {
        return new PayItemStore.Row(1, code, code, kind, "TAXABLE", null, false, false, false, true,
                LocalDate.of(2020, 1, 1), null, method, null, null, true, false);
    }

    private void setup() {
        when(store.leaveTypes("C001")).thenReturn(List.of(new LeaveType("SICK", "병가휴직", false)));
        when(items.list("C001")).thenReturn(List.of(item("BASE", "PAY", "WAGE"), item("OT", "PAY", "PREMIUM"),
                item("DED", "DEDUCT", "FIXED")));
        when(periods.latestLocked("C001", WorkPeriodKind.PAYROLL_MONTH)).thenReturn(Optional.of(YearMonth.of(2026, 5)));
    }

    private static SaveRequest req(String type, String item, String pct, LocalDate from, LocalDate to) {
        return new SaveRequest(type, item, pct == null ? null : new BigDecimal(pct), from, to, null);
    }

    @Test
    void 잘못된_입력은_400() {
        setup();
        LocalDate jul = LocalDate.of(2026, 7, 1);
        for (SaveRequest bad : List.of(req("NONE", "BASE", "50", jul, null), req("SICK", "NOPE", "50", jul, null),
                req("SICK", "OT", "50", jul, null), req("SICK", "DED", "50", jul, null),
                req("SICK", "BASE", "100.01", jul, null), req("SICK", "BASE", "-1", jul, null),
                req("SICK", "BASE", "12.345", jul, null), req("SICK", "BASE", null, jul, null),
                req("SICK", "BASE", "50", null, null), req("SICK", "BASE", "50", jul, jul.minusDays(1)))) {
            assertThatThrownBy(() -> service.create(user, bad)).isInstanceOf(PayrollInputException.class)
                    .extracting("status").hasToString("400 BAD_REQUEST");
        }
        verify(store, never()).insert(anyString(), any(), anyString());
    }

    @Test
    void 같은_유형_항목의_기간이_겹치면_409_끝난_다음날부터는_된다() {
        setup();
        when(store.forPair("C001", "SICK", "BASE")).thenReturn(List.of(
                rule(7, "SICK", "BASE", "50", LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 31))));
        assertThatThrownBy(() -> service.create(user, req("SICK", "BASE", "60", LocalDate.of(2026, 7, 31), null)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("겹치는");
        when(store.insert(anyString(), any(), anyString())).thenReturn(8L);
        when(store.find("C001", 8L)).thenReturn(Optional.of(
                rule(8, "SICK", "BASE", "60", LocalDate.of(2026, 8, 1), null)));
        assertThat(service.create(user, req("SICK", "BASE", "60", LocalDate.of(2026, 8, 1), null)).ruleId())
                .isEqualTo(8L);
    }

    @Test
    void 확정된_급여_월에_닿는_변경은_409() {
        setup();
        assertThatThrownBy(() -> service.create(user, req("SICK", "BASE", "50", LocalDate.of(2026, 5, 31), null)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("확정된 급여 월");
        Rule old = rule(3, "SICK", "BASE", "50", LocalDate.of(2026, 1, 1), null);
        when(store.find("C001", 3L)).thenReturn(Optional.of(old));
        assertThatThrownBy(() -> service.delete(user, 3L)).isInstanceOf(PayrollInputException.class);
        // 종료일만 6/30 으로 닫으면 7/1 부터 바뀌므로 된다
        service.update(user, 3L, req("SICK", "BASE", "50", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30)));
        verify(store).update(anyString(), any(), anyString());
        // 지급률을 바꾸면 시작일(확정 월)부터 바뀌므로 막는다
        assertThatThrownBy(() -> service.update(user, 3L, req("SICK", "BASE", "60", LocalDate.of(2026, 1, 1), null)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("확정된 급여 월");
    }

    @Test
    void 다른_법인_규칙은_404() {
        when(store.find("C001", 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.delete(user, 99L)).isInstanceOf(PayrollInputException.class)
                .extracting("status").hasToString("404 NOT_FOUND");
        verify(store, never()).delete(anyString(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void 수정이_처음_닿는_날() {
        Rule old = rule(1, "SICK", "BASE", "50", LocalDate.of(2026, 3, 1), LocalDate.of(2026, 12, 31));
        assertThat(PayLeaveRateService.firstChangedDay(old, old)).isEmpty();
        assertThat(PayLeaveRateService.firstChangedDay(old,
                rule(1, "SICK", "BASE", "50", LocalDate.of(2026, 3, 1), LocalDate.of(2026, 9, 30))))
                .contains(LocalDate.of(2026, 10, 1));
        assertThat(PayLeaveRateService.firstChangedDay(old,
                rule(1, "SICK", "BASE", "50", LocalDate.of(2026, 3, 1), null))).contains(LocalDate.of(2027, 1, 1));
        assertThat(PayLeaveRateService.firstChangedDay(old,
                rule(1, "SICK", "BASE", "50", LocalDate.of(2026, 2, 1), null))).contains(LocalDate.of(2026, 2, 1));
    }

    @Test
    void API는_급여_모듈과_급여_담당_권한을_요구한다() {
        assertThat(PayLeaveRateController.class.getAnnotation(RequiresModule.class).value())
                .isEqualTo(TenantModules.PAYROLL);
        int endpoints = 0;
        for (Method m : PayLeaveRateController.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(GetMapping.class) || m.isAnnotationPresent(PostMapping.class)
                    || m.isAnnotationPresent(PutMapping.class) || m.isAnnotationPresent(DeleteMapping.class)) {
                endpoints++;
                assertThat(m.getAnnotation(RequiresPermission.class).value()).as(m.getName())
                        .containsExactly(Permission.PAYROLL_CLOSE);
            }
        }
        assertThat(endpoints).isEqualTo(4);
    }
}
