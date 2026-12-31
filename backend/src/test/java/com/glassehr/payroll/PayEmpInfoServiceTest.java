package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayEmpInfoService.FixedItemRequest;
import com.glassehr.payroll.PayEmpInfoService.Summary;
import com.glassehr.payroll.PayEmpInfoService.TaxFamilyRequest;
import com.glassehr.payroll.PayEmpInfoService.WageRequest;
import com.glassehr.payroll.PayEmpInfoStore.Account;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import com.glassehr.payroll.PayEmpInfoStore.Kind;
import com.glassehr.payroll.PayEmpInfoStore.TaxFamily;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 사원 급여 정보(#415) 단위 테스트: 적용일 기준 조회·겹침·검증·빠진 사원·법인 격리(404). 금액은 가짜 값. */
class PayEmpInfoServiceTest {

    private static final String ENTER = "E01";
    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);
    private static final LocalDate JUL = LocalDate.of(2026, 7, 1);

    private final AuthUser user = mock(AuthUser.class);
    private PayEmpInfoStore store;
    private PayItemStore items;
    private PayEmpInfoService service;

    @BeforeEach
    void setUp() {
        store = mock(PayEmpInfoStore.class);
        items = mock(PayItemStore.class);
        service = new PayEmpInfoService(store, items);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("pay1");
        when(store.employee(ENTER, 1L)).thenReturn(Optional.of(new Emp(1L, "A001", "가짜사원", JAN, null)));
        when(store.employee(ENTER, 2L)).thenReturn(Optional.of(new Emp(2L, "A002", "가짜둘", JAN, null)));
    }

    private static Wage wage(long id, String type, long amt, LocalDate from, LocalDate to) {
        return new Wage(id, 1L, type, amt, from, to, null, null);
    }

    @Test
    void 적용일_기준으로_그날_덮는_버전을_고른다() {
        List<Wage> rows = List.of(wage(1, "ANNUAL", 1000, JAN, JUL.minusDays(1)), wage(2, "ANNUAL", 2000, JUL, null));
        assertThat(PayEmpInfoService.on(rows, JUL.minusDays(1)).orElseThrow().id()).isEqualTo(1L);
        assertThat(PayEmpInfoService.on(rows, JUL).orElseThrow().id()).isEqualTo(2L);
        assertThat(PayEmpInfoService.on(rows, JAN.minusDays(1))).isEmpty();
    }

    @Test
    void 앞_임금이_새_시작일까지_이어지면_새_시작일_전날로_닫고_넣는다() {
        when(store.wages(ENTER, 1L)).thenReturn(List.of(wage(1, "ANNUAL", 1000, JAN, null)));
        when(store.insertWage(eq(ENTER), any(), eq("pay1"))).thenReturn(9L);
        when(store.wage(ENTER, 9L)).thenReturn(Optional.of(wage(9, "MONTHLY", 100, JUL, null)));
        service.createWage(user, 1L, new WageRequest("MONTHLY", 100L, JUL, null, null, null));
        verify(store).updateWage(ENTER, wage(1, "ANNUAL", 1000, JAN, JUL.minusDays(1)), "pay1");
        verify(store).insertWage(eq(ENTER), any(), eq("pay1"));
    }

    @Test
    void 종료일이_새_시작일_뒤인_앞_임금도_새_시작일_전날로_줄인다() {
        when(store.wages(ENTER, 1L)).thenReturn(List.of(wage(1, "ANNUAL", 1000, JAN, LocalDate.of(2026, 12, 31))));
        when(store.insertWage(eq(ENTER), any(), eq("pay1"))).thenReturn(9L);
        when(store.wage(ENTER, 9L)).thenReturn(Optional.of(wage(9, "MONTHLY", 100, JUL, null)));
        service.createWage(user, 1L, new WageRequest("MONTHLY", 100L, JUL, null, null, null));
        verify(store).updateWage(ENTER, wage(1, "ANNUAL", 1000, JAN, JUL.minusDays(1)), "pay1");
    }

    @Test
    void 새_시작일의_달이_확정된_급여_월이면_앞_임금을_닫지_않고_409() {
        com.glassehr.workperiod.WorkPeriodGuard guard = mock(com.glassehr.workperiod.WorkPeriodGuard.class);
        when(guard.latestLocked(ENTER, com.glassehr.workperiod.WorkPeriodKind.PAYROLL_MONTH))
                .thenReturn(Optional.of(java.time.YearMonth.of(2026, 7)));
        PayEmpInfoService guarded = new PayEmpInfoService(store, items, guard);
        when(store.wages(ENTER, 1L)).thenReturn(List.of(wage(1, "ANNUAL", 1000, JAN, null)));
        assertThatThrownBy(() -> guarded.createWage(user, 1L, new WageRequest("MONTHLY", 100L, JUL, null, null, null)))
                .isInstanceOfSatisfying(PayrollInputException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("2026-08-01");
                });
        verify(store, never()).updateWage(anyString(), any(), anyString());
        verify(store, never()).insertWage(anyString(), any(), anyString());
        var order = org.mockito.Mockito.inOrder(guard, store);
        order.verify(guard).lockPayrollBoundary(ENTER);
        order.verify(store).lockEmployee(ENTER, 1L);
        order.verify(guard).latestLocked(ENTER, com.glassehr.workperiod.WorkPeriodKind.PAYROLL_MONTH);
        // 마감 다음 달부터는 닫고 넣는다
        when(store.insertWage(eq(ENTER), any(), eq("pay1"))).thenReturn(9L);
        when(store.wage(ENTER, 9L)).thenReturn(Optional.of(wage(9, "MONTHLY", 100, JUL.plusMonths(1), null)));
        guarded.createWage(user, 1L, new WageRequest("MONTHLY", 100L, JUL.plusMonths(1), null, null, null));
        verify(store).updateWage(ENTER, wage(1, "ANNUAL", 1000, JAN, JUL.plusMonths(1).minusDays(1)), "pay1");
    }

    @Test
    void 시작이_같거나_뒤인_임금과_겹치면_409이고_아무것도_바꾸지_않는다() {
        when(store.wages(ENTER, 1L)).thenReturn(List.of(wage(1, "ANNUAL", 1000, JAN, null),
                wage(2, "ANNUAL", 2000, JUL, null)));
        assertThatThrownBy(() -> service.createWage(user, 1L, new WageRequest("MONTHLY", 100L, JUL, null, null, null)))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.createWage(user, 1L,
                new WageRequest("MONTHLY", 100L, JAN.minusMonths(1), null, null, null)))
                .isInstanceOf(PayrollInputException.class);
        verify(store, never()).updateWage(anyString(), any(), anyString());
        verify(store, never()).insertWage(anyString(), any(), anyString());
    }

    @Test
    void 앞_버전을_끝낸_뒤_새_임금을_넣고_잠금을_잡는다() {
        when(store.wages(ENTER, 1L)).thenReturn(List.of(wage(1, "ANNUAL", 1000, JAN, JUL.minusDays(1))));
        when(store.insertWage(eq(ENTER), any(), eq("pay1"))).thenReturn(9L);
        when(store.wage(ENTER, 9L)).thenReturn(Optional.of(wage(9, "MONTHLY", 100, JUL, null)));
        assertThat(service.createWage(user, 1L, new WageRequest("MONTHLY", 100L, JUL, null, null, null)).id())
                .isEqualTo(9L);
        verify(store).lockEmployee(ENTER, 1L);
    }

    @Test
    void 임금_형태와_금액과_기간을_검사한다() {
        assertThatThrownBy(() -> service.createWage(user, 1L, new WageRequest("WEEKLY", 1L, JAN, null, null, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.createWage(user, 1L, new WageRequest("ANNUAL", -1L, JAN, null, null, null)))
                .isInstanceOf(PayrollInputException.class).hasMessageNotContaining("-1");
        assertThatThrownBy(() -> service.createWage(user, 1L,
                new WageRequest("ANNUAL", 1L, JUL, JAN, null, null))).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.createWage(user, 1L, new WageRequest("ANNUAL", 1L, null, null, null, null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 다른_법인_사원이나_없는_id는_404() {
        when(store.employee(ENTER, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.detail(user, 99L, JAN)).isInstanceOfSatisfying(PayrollInputException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        when(store.wage(ENTER, 77L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.updateWage(user, 77L, new WageRequest("ANNUAL", 1L, JAN, null, null, null)))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        when(store.account(ENTER, 5L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.delete(user, Kind.ACCOUNT, 5L)).isInstanceOf(PayrollInputException.class);
        verify(store, never()).delete(anyString(), any(), org.mockito.ArgumentMatchers.anyLong());
    }

    @Test
    void 고정_수당_공제는_급여항목에_등록된_지급_공제_코드만_받는다() {
        when(items.lockCode(ENTER, "MEAL")).thenReturn(List.of(new PayItemStore.Row(1L, "MEAL", "식대", "PAY",
                "TAXABLE", null, false, false, false, true, JAN, null)));
        when(items.lockCode(ENTER, "UNION")).thenReturn(List.of(new PayItemStore.Row(2L, "UNION", "조합비", "DEDUCT",
                "TAXABLE", null, false, false, false, true, JAN, null)));
        when(items.lockCode(ENTER, "NOPE")).thenReturn(List.of());
        assertThatThrownBy(() -> service.createFixedItem(user, 1L, new FixedItemRequest("NOPE", 1L, JAN, null)))
                .isInstanceOf(PayrollInputException.class);
        // 공제 항목은 고정 공제(2026-12-28)
        when(store.insertFixedItem(eq(ENTER), any(), eq("pay1"))).thenReturn(4L);
        when(store.fixedItem(ENTER, 4L))
                .thenReturn(Optional.of(new PayEmpInfoStore.FixedItem(4L, 1L, "UNION", 1L, JAN, null)));
        assertThat(service.createFixedItem(user, 1L, new FixedItemRequest("UNION", 1L, JAN, null)).itemCode())
                .isEqualTo("UNION");
        when(store.insertFixedItem(eq(ENTER), any(), eq("pay1"))).thenReturn(3L);
        when(store.fixedItem(ENTER, 3L))
                .thenReturn(Optional.of(new PayEmpInfoStore.FixedItem(3L, 1L, "MEAL", 1L, JAN, null)));
        assertThat(service.createFixedItem(user, 1L, new FixedItemRequest("MEAL", 1L, JAN, null)).itemCode())
                .isEqualTo("MEAL");
    }

    @Test
    void 가족_수와_원천징수_비율은_형식만_본다() {
        assertThatThrownBy(() -> service.createTaxFamily(user, 1L, new TaxFamilyRequest(-1, 0, null, JAN, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.createTaxFamily(user, 1L, new TaxFamilyRequest(1, 0, 0, JAN, null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 정보가_빠진_사원만_보기() {
        when(store.employeesOn(ENTER, JUL)).thenReturn(List.of(new Emp(1L, "A001", "가짜사원", JAN, null),
                new Emp(2L, "A002", "가짜둘", JAN, null)));
        when(store.wages(ENTER, null)).thenReturn(List.of(wage(1, "ANNUAL", 1000, JAN, null)));
        when(store.accounts(ENTER, null)).thenReturn(
                List.of(new Account(1L, 1L, "TEST_BANK", "****5678", "가짜사원", JAN, null)));
        when(store.taxFamilies(ENTER, null)).thenReturn(List.of(new TaxFamily(1L, 1L, 1, 0, null, JAN, null)));
        when(store.insurances(ENTER, null)).thenReturn(List.of(new Insurance(1L, 1L, "HEALTH", "ACQUIRED", null,
                JAN, JAN, null, null)));
        when(store.fixedItems(ENTER, null)).thenReturn(List.of());

        List<Summary> all = service.list(user, JUL, false);
        assertThat(all).hasSize(2);
        assertThat(all.get(0).missing()).isEmpty();
        assertThat(all.get(0).accountNoMasked()).isEqualTo("****5678");
        assertThat(all.get(1).missing()).containsExactly("WAGE", "ACCOUNT", "TAX_FAMILY", "INSURANCE");

        List<Summary> missing = service.list(user, JUL, true);
        assertThat(missing).extracting(Summary::empId).containsExactly(2L);
        // 목록은 다른 법인 값을 읽지 않는다(세션 법인으로만 조회).
        verify(store, never()).wages(eq("E02"), isNull());
    }
}
