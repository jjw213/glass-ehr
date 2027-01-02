package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import com.glassehr.payroll.PayEmpInfoStore.FixedItem;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import com.glassehr.payroll.PaySalaryRaiseService.CompositionPoint;
import com.glassehr.payroll.PaySalaryRaiseService.Row;
import com.glassehr.payroll.PaySalaryRaiseService.SimRequest;
import com.glassehr.payroll.PaySalaryRaiseService.Simulation;
import com.glassehr.payroll.PaySalaryRaiseService.Target;
import com.glassehr.tenant.EnterSettingService;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

/** 연봉 구성·인상 시뮬레이션(#514): 월 환산, 시뮬레이션 합계, 승인 반영. */
class PaySalaryRaiseServiceTest {

    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);
    private static final LocalDate MAR = LocalDate.of(2027, 3, 1);

    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");
    private final PayEmpInfoStore store = mock(PayEmpInfoStore.class);
    private final PayEmpInfoService empInfo = mock(PayEmpInfoService.class);
    private final PayItemStore items = mock(PayItemStore.class);
    private final PaySalaryTableStore tables = mock(PaySalaryTableStore.class);
    private final LegalRateService legalRates = mock(LegalRateService.class);
    private final PaySalaryRaiseService service = new PaySalaryRaiseService(store, empInfo,
            legalRates, mock(EnterSettingService.class), items, tables);

    private static Wage wage(long id, long empId, String type, long amount, LocalDate from, LocalDate to) {
        return new Wage(id, empId, type, amount, from, to, null, null);
    }

    private static PayItemStore.Row item(String code, String kind, boolean use, LocalDate from, LocalDate to) {
        return new PayItemStore.Row(1, code, code, kind, null, null, false, false, false, use, from, to,
                "FIXED", null, null, false);
    }

    private void twoEmployees() {
        when(items.list("C001")).thenReturn(List.of(item("POS_ALLOW", "PAY", true, JAN, null)));
        when(store.employee("C001", 1L)).thenReturn(Optional.of(new Emp(1L, "E001", "가나다", JAN, null)));
        when(store.employee("C001", 2L)).thenReturn(Optional.of(new Emp(2L, "E002", "라마바", JAN, null)));
        when(store.employee("C001", 3L)).thenReturn(Optional.of(new Emp(3L, "E003", "사아자", JAN, null)));
        when(store.wages("C001", null)).thenReturn(List.of(
                wage(11, 1L, "ANNUAL", 36_000_000L, JAN, null),
                wage(12, 2L, "MONTHLY", 3_000_000L, JAN, null),
                new Wage(13, 3L, "MONTHLY", 2_500_000L, JAN, null, null, null, true, "G1", 1)));
        when(store.fixedItems("C001", null)).thenReturn(List.of(
                new FixedItem(21, 1L, "POS_ALLOW", 200_000L, JAN, null)));
    }

    private SimRequest request(Long expected) {
        return request(expected, null);
    }

    private SimRequest request(Long expected, String token) {
        return new SimRequest(MAR, List.of(new Target(1L, null, null), new Target(2L, "AMOUNT", new BigDecimal("100000")),
                new Target(3L, null, null)), "RATE", new BigDecimal("5"), 10_000L, "DOWN", null, expected, token);
    }

    // ---- 월 환산·연봉 구성 ----

    @Test
    void 연봉은_12로_나눠_원_미만을_버리고_월급은_12를_곱해_연_환산한다() {
        assertThat(PaySalaryRaiseService.monthlyOf(wage(1, 1, "ANNUAL", 40_000_001L, JAN, null))).isEqualTo(3_333_333L);
        assertThat(PaySalaryRaiseService.annualOf(wage(1, 1, "ANNUAL", 40_000_001L, JAN, null))).isEqualTo(40_000_001L);
        assertThat(PaySalaryRaiseService.monthlyOf(wage(1, 1, "MONTHLY", 2_500_000L, JAN, null))).isEqualTo(2_500_000L);
        assertThat(PaySalaryRaiseService.annualOf(wage(1, 1, "MONTHLY", 2_500_000L, JAN, null))).isEqualTo(30_000_000L);
        assertThat(PayCalcService.annualToMonthly(11L)).isZero();
    }

    @Test
    void 연봉_구성은_임금과_고정수당이_바뀐_날마다_나뉜다() {
        List<Wage> wages = List.of(wage(1, 1, "ANNUAL", 36_000_000L, JAN, LocalDate.of(2026, 12, 31)),
                wage(2, 1, "ANNUAL", 37_800_000L, LocalDate.of(2027, 1, 1), null));
        List<FixedItem> fixed = List.of(new FixedItem(3, 1, "POS_ALLOW", 200_000L, LocalDate.of(2026, 7, 1), null));

        twoEmployees();
        when(store.wages("C001", 1L)).thenReturn(wages);
        when(store.fixedItems("C001", 1L)).thenReturn(fixed);
        List<CompositionPoint> h = service.composition(user, 1L).history();

        assertThat(h).extracting(CompositionPoint::from).containsExactly(LocalDate.of(2027, 1, 1),
                LocalDate.of(2026, 7, 1), JAN);
        CompositionPoint now = h.get(0);
        assertThat(now.to()).isNull();
        assertThat(now.baseMonthly()).isEqualTo(3_150_000L);
        assertThat(now.fixedMonthly()).isEqualTo(200_000L);
        assertThat(now.monthlyTotal()).isEqualTo(3_350_000L);
        assertThat(now.annualTotal()).isEqualTo(37_800_000L + 2_400_000L);
        assertThat(h.get(1).to()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(h.get(1).annualTotal()).isEqualTo(38_400_000L);
        assertThat(h.get(2).fixedMonthly()).isZero();
        assertThat(h.get(2).annualTotal()).isEqualTo(36_000_000L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"INPUT", "FORMULA"})
    void 계산_방식이_바뀐_날부터_등록된_고정수당을_구성과_인건비에서_제외한다(String method) {
        twoEmployees();
        when(items.list("C001")).thenReturn(List.of(
                item("POS_ALLOW", "PAY", true, JAN, MAR.minusDays(1)),
                new PayItemStore.Row(2, "POS_ALLOW", "POS_ALLOW", "PAY", null, null, false, false, false,
                        true, MAR, null, method, "FORMULA".equals(method) ? "1000" : null, null, false)));
        when(store.wages("C001", 1L)).thenReturn(List.of(wage(11, 1, "ANNUAL", 36_000_000, JAN, null)));
        when(store.fixedItems("C001", 1L)).thenReturn(List.of(new FixedItem(21, 1, "POS_ALLOW", 200_000, JAN, null)));

        var history = service.composition(user, 1).history();
        assertThat(history).extracting(CompositionPoint::from).containsExactly(MAR, JAN);
        assertThat(history).extracting(CompositionPoint::annualTotal).containsExactly(36_000_000L, 38_400_000L);
        assertThat(history.get(0).fixed()).isEmpty();
        var row = service.simulate(user, request(null)).rows().get(0);
        assertThat(row.fixedMonthly()).isZero();
        assertThat(row.laborBefore()).isEqualTo(36_000_000);
        assertThat(row.laborAfter()).isEqualTo(37_800_000);
    }

    @Test
    void 고정_공제와_사용중지_항목은_구성과_인건비에서_제외한다() {
        twoEmployees();
        when(items.list("C001")).thenReturn(List.of(item("DUES", "DEDUCT", true, JAN, null),
                item("A", "PAY", false, JAN, MAR.minusDays(1)), item("A", "PAY", true, MAR, null)));
        var fixed = List.of(new FixedItem(1, 1, "DUES", 50_000, JAN.plusMonths(1), null),
                new FixedItem(2, 1, "A", 100_000, JAN, null));
        when(store.fixedItems("C001", null)).thenReturn(fixed);
        when(store.fixedItems("C001", 1L)).thenReturn(fixed);
        when(store.wages("C001", 1L)).thenReturn(List.of(wage(11, 1, "ANNUAL", 36_000_000, JAN, null)));
        var history = service.composition(user, 1).history();
        assertThat(history).extracting(CompositionPoint::from).containsExactly(MAR, JAN);
        assertThat(history.get(1).fixed()).isEmpty();
        assertThat(history.get(0).fixedMonthly()).isEqualTo(100_000);
        var row = service.simulate(user, request(null)).rows().get(0);
        assertThat(row.fixedMonthly()).isEqualTo(100_000);
        assertThat(row.laborBefore()).isEqualTo(37_200_000);
        assertThat(row.laborAfter()).isEqualTo(39_000_000);
    }

    @Test
    void 급여표_변경일에_구간을_나누고_금액이_없으면_저장된_참고값을_쓰지_않는다() {
        twoEmployees();
        when(store.wages("C001", 3L)).thenReturn(List.of(
                new Wage(13, 3, "MONTHLY", 1, JAN, null, null, null, true, "G1", 1)));
        when(tables.versions("C001")).thenReturn(List.of(
                new PaySalaryTableStore.Version(1, JAN, MAR.minusDays(1), null, 1),
                new PaySalaryTableStore.Version(2, MAR, MAR.plusDays(30), null, 1)));
        when(tables.amountOn("C001", "G1", 1, JAN)).thenReturn(Optional.of(3_000_000L));
        when(tables.amountOn("C001", "G1", 1, MAR)).thenReturn(Optional.of(3_200_000L));
        var history = service.composition(user, 3).history();
        assertThat(history).extracting(CompositionPoint::from).containsExactly(MAR, JAN);
        assertThat(history.get(0).to()).isEqualTo(MAR.plusDays(30));
        assertThat(history.get(0).baseMonthly()).isEqualTo(3_200_000);
        assertThat(history.get(0).annualTotal()).isEqualTo(38_400_000);
        assertThat(history.get(1).wageAmount()).isEqualTo(3_000_000);
        assertThat(history.get(1).to()).isEqualTo(MAR.minusDays(1));
    }

    // ---- 시뮬레이션 ----

    @Test
    void 시뮬레이션은_사원별_인상액과_합계를_계산하고_급여표_따름_사원은_뺀다() {
        twoEmployees();

        Simulation s = service.simulate(user, request(null));

        assertThat(s.rows()).extracting(Row::empId).containsExactly(1L, 2L);
        Row annual = s.rows().get(0);
        assertThat(annual.afterAmount()).isEqualTo(37_800_000L);
        assertThat(annual.beforeAnnual()).isEqualTo(38_400_000L);
        assertThat(annual.afterAnnual()).isEqualTo(40_200_000L);
        assertThat(annual.annualIncrease()).isEqualTo(1_800_000L);
        assertThat(annual.increaseRate()).isEqualByComparingTo("4.69");
        Row monthly = s.rows().get(1);
        assertThat(monthly.afterAmount()).isEqualTo(3_100_000L);
        assertThat(monthly.annualIncrease()).isEqualTo(1_200_000L);
        assertThat(s.skipped()).singleElement().satisfies(k -> assertThat(k.empId()).isEqualTo(3L));
        assertThat(s.totals().count()).isEqualTo(2);
        assertThat(s.totals().beforeAnnual()).isEqualTo(38_400_000L + 36_000_000L);
        assertThat(s.totals().afterAnnual()).isEqualTo(40_200_000L + 37_200_000L);
        assertThat(s.totals().annualIncrease()).isEqualTo(3_000_000L);
        // 자격 이력이 없으면 회사 부담은 0 — 인건비 증감 = 임금 증감
        assertThat(s.totals().laborIncrease()).isEqualTo(3_000_000L);
        verify(empInfo, never()).createWage(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void 합계는_회사_부담과_인건비까지_더한다() {
        Row a = new Row(1, "E1", "가", "ANNUAL", 10, 11, 0, 100, 110, 10, null, 20, 22, 120, 132);
        Row b = new Row(2, "E2", "나", "MONTHLY", 5, 6, 0, 60, 72, 12, null, 7, 9, 67, 81);

        var t = PaySalaryRaiseService.totals(List.of(a, b));

        assertThat(t.employerBefore()).isEqualTo(27);
        assertThat(t.employerAfter()).isEqualTo(31);
        assertThat(t.laborBefore()).isEqualTo(187);
        assertThat(t.laborAfter()).isEqualTo(213);
        assertThat(t.laborIncrease()).isEqualTo(26);
    }

    @Test
    void 월중_재취득해도_상실_전_회사_부담과_연간_인건비_증감을_보존한다() throws IOException {
        twoEmployees();
        var rates = SocialInsuranceFixtureTest.withTestUnit(SocialInsuranceFixtureTest.seedRates(), MAR);
        when(legalRates.findEffective(anyString(), eq(MAR))).thenAnswer(invocation -> {
            String key = invocation.getArgument(0);
            return rates.apply(key).map(value -> new LegalRateRow(key, MAR, null, value, null, null, null));
        });
        var acquired = new Insurance(1, 1L, "HEALTH", "ACQUIRED", 3_000_000L, JAN, JAN, null, null);
        var lost = new Insurance(2, 1L, "HEALTH", "LOST", null, MAR.withDayOfMonth(10), MAR.withDayOfMonth(10), null, null);
        var reacquired = new Insurance(3, 1L, "HEALTH", "ACQUIRED", 4_000_000L,
                MAR.withDayOfMonth(20), MAR.withDayOfMonth(20), null, null);
        when(store.insurances("C001", null)).thenReturn(List.of(acquired, lost), List.of(acquired, lost, reacquired));

        var before = service.simulate(user, request(null)).totals();
        assertThat(before.employerBefore()).isPositive();
        assertThat(before.employerAfter()).isGreaterThan(before.employerBefore());
        assertThat(service.simulate(user, request(null)).totals()).isEqualTo(before);
    }

    @Test
    void 보험_기준값이_없으면_회사_부담에서_빼고_경고한다() {
        twoEmployees();
        when(store.insurances("C001", null)).thenReturn(List.of(new Insurance(1, 1L, "HEALTH", "ACQUIRED",
                3_000_000L, JAN, JAN, null, null)));

        Simulation s = service.simulate(user, request(null));

        assertThat(s.rows().get(0).employerAfter()).isZero();
        assertThat(s.warnings()).anyMatch(w -> w.contains("법령 기준값"));
        assertThat(s.warnings()).anyMatch(w -> w.contains("고용안정"));
    }

    @Test
    void 적용일_이후_이력이_있거나_전날_이력이_없으면_대상에서_뺀다() {
        when(store.employee("C001", 1L)).thenReturn(Optional.of(new Emp(1L, "E001", "가나다", JAN, null)));
        when(store.employee("C001", 2L)).thenReturn(Optional.of(new Emp(2L, "E002", "라마바", JAN, null)));
        when(store.wages("C001", null)).thenReturn(List.of(wage(11, 1L, "ANNUAL", 36_000_000L, MAR, null)));

        Simulation s = service.simulate(user, new SimRequest(MAR, List.of(new Target(1L, null, null),
                new Target(2L, null, null)), "RATE", new BigDecimal("3"), null, null, null, null, null));

        assertThat(s.rows()).isEmpty();
        assertThat(s.skipped()).extracting(PaySalaryRaiseService.Skipped::reason).containsExactly(
                "적용 시작일 이후 임금 이력이 이미 있어요", "적용 시작일 전날 임금 이력이 없어요");
    }

    @Test
    void 인상률_형식이_틀리면_400() {
        twoEmployees();
        assertThatThrownBy(() -> service.simulate(user, new SimRequest(MAR, List.of(), "RATE",
                new BigDecimal("3.123"), null, null, null, null, null))).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.simulate(user, new SimRequest(null, List.of(), "RATE",
                new BigDecimal("3"), null, null, null, null, null))).isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 다른_법인_사원은_404() {
        when(store.employee("C001", 9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.simulate(user, new SimRequest(MAR, List.of(new Target(9L, null, null)),
                "RATE", new BigDecimal("3"), null, null, null, null, null)))
                .isInstanceOfSatisfying(PayrollInputException.class, e -> assertThat(e.getMessage()).contains("사원"));
        assertThatThrownBy(() -> service.composition(user, 9L)).isInstanceOf(PayrollInputException.class);
    }

    // ---- 승인 반영 ----

    @Test
    void 전사_승인에서_잠금을_기다리는_동안_기준_임금이_바뀌면_저장하지_않는다() {
        twoEmployees();
        when(store.employeesOn("C001", MAR)).thenReturn(List.of(
                new Emp(2L, "E002", "라마바", JAN, null), new Emp(1L, "E001", "가나다", JAN, null)));
        var preview = service.simulate(user, new SimRequest(MAR, List.of(), "RATE", BigDecimal.TEN,
                1L, "DOWN", null, null, null));
        verify(empInfo, never()).lockForCreate(anyString(), anyLong());
        doAnswer(invocation -> {
            when(store.wages("C001", null)).thenReturn(List.of(
                    wage(11, 1L, "ANNUAL", 36_000_000L, JAN, null),
                    wage(12, 2L, "MONTHLY", 4_000_000L, JAN, null)));
            return null;
        }).when(empInfo).lockForCreate("C001", 2L);
        var approval = new SimRequest(MAR, List.of(), "RATE", BigDecimal.TEN, 1L, "DOWN", null,
                preview.totals().afterAnnual(), preview.previewToken());

        assertThatThrownBy(() -> service.apply(user, approval)).isInstanceOfSatisfying(PayrollInputException.class,
                e -> assertThat(e.status().value()).isEqualTo(409));
        var order = inOrder(empInfo, store);
        order.verify(empInfo).lockForCreate("C001", 1L);
        order.verify(empInfo).lockForCreate("C001", 2L);
        order.verify(store).wages("C001", null);
        verify(empInfo, never()).createWage(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void 합계가_같아도_사원별_금액이_달라지면_승인하지_않는다() {
        twoEmployees();
        var targets = List.of(new Target(1, null, null), new Target(2, null, null));
        when(store.wages("C001", null)).thenReturn(List.of(wage(11, 1, "MONTHLY", 3_000_000, JAN, null),
                wage(12, 2, "MONTHLY", 3_000_000, JAN, null)));
        var preview = service.simulate(user, new SimRequest(MAR, targets, "RATE", BigDecimal.TEN, 1L, "DOWN", null, null, null));
        var approval = new SimRequest(MAR, targets, "RATE", BigDecimal.TEN, 1L, "DOWN", null,
                preview.totals().afterAnnual(), preview.previewToken());
        when(store.wages("C001", null)).thenReturn(List.of(wage(11, 1, "MONTHLY", 3_100_000, JAN, null),
                wage(12, 2, "MONTHLY", 2_900_000, JAN, null)));
        assertThat(service.simulate(user, approval).totals()).isEqualTo(preview.totals());
        assertThatThrownBy(() -> service.apply(user, approval)).isInstanceOfSatisfying(PayrollInputException.class,
                e -> assertThat(e.status().value()).isEqualTo(409));
        verify(empInfo, never()).createWage(anyString(), anyString(), anyLong(), any());
    }

    @Test
    void 승인하면_미리보기와_같은_금액으로_임금_이력을_넣는다() {
        twoEmployees();
        when(empInfo.createWage(eq("C001"), eq("pay"), anyLong(), any()))
                .thenAnswer(i -> wage(100 + i.getArgument(2, Long.class), i.getArgument(2), "ANNUAL", 1, MAR, null));

        var applied = service.apply(user, request(40_200_000L + 37_200_000L, service.simulate(user, request(null)).previewToken()));

        assertThat(applied.count()).isEqualTo(2);
        ArgumentCaptor<PayEmpInfoService.WageRequest> req = ArgumentCaptor.forClass(PayEmpInfoService.WageRequest.class);
        verify(empInfo).createWage(eq("C001"), eq("pay"), eq(1L), req.capture());
        assertThat(req.getValue().wageType()).isEqualTo("ANNUAL");
        assertThat(req.getValue().amount()).isEqualTo(37_800_000L);
        assertThat(req.getValue().effectiveFrom()).isEqualTo(MAR);
        assertThat(req.getValue().reason()).isEqualTo("연봉 인상");
        assertThat(req.getValue().sourceRef()).isEqualTo(PaySalaryRaiseService.SOURCE_REF);
        verify(empInfo).createWage(eq("C001"), eq("pay"), eq(2L), any());
        verify(empInfo, never()).createWage(eq("C001"), eq("pay"), eq(3L), any());
    }

    @Test
    void 미리보기_뒤_금액이_바뀌었으면_반영하지_않는다() {
        twoEmployees();

        assertThatThrownBy(() -> service.apply(user, request(1L)))
                .isInstanceOfSatisfying(PayrollInputException.class, e -> assertThat(e.getMessage()).contains("다시 미리보기"));
        assertThatThrownBy(() -> service.apply(user, request(null))).isInstanceOf(PayrollInputException.class);
        verify(empInfo, never()).createWage(anyString(), anyString(), anyLong(), any());
    }
}
