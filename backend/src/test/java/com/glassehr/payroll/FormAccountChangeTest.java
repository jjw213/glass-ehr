package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.form.FormRequestApprovedEvent;
import com.glassehr.payroll.PayEmpAccountService.AccountRequest;
import com.glassehr.payroll.PayEmpInfoStore.Account;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class FormAccountChangeTest {
    private final FormAccountStore requests = mock(FormAccountStore.class);
    private final PayEmpInfoStore store = mock(PayEmpInfoStore.class);
    private final PayEmpInfoService info = mock(PayEmpInfoService.class);
    private final PayEmpAccountService accounts = mock(PayEmpAccountService.class);
    private final WorkPeriodGuard periods = mock(WorkPeriodGuard.class);
    private final TenantRrnKeys keys = mock(TenantRrnKeys.class);
    private static String testKey() {
        byte[] bytes = new byte[32];
        new java.security.SecureRandom().nextBytes(bytes);
        return java.util.Base64.getEncoder().encodeToString(bytes);
    }

    private final RrnCrypto crypto = new RrnCrypto("1:" + testKey(), "1", testKey());
    private final FormAccountChange change = new FormAccountChange(requests, store, info, accounts, periods, keys, crypto);
    private static final LocalDate FROM = LocalDate.of(2028, 3, 1);
    private static final Account CURRENT = new Account(9, 5, "TEST", "*******2222", "가상사원", FROM, null);
    private static final Account PRIOR = new Account(8, 5, "TEST", "*******3333", "가상사원", FROM.minusYears(1), null);
    private static final FormAccountStore.Row APPLIED =
            new FormAccountStore.Row("E01", 5, 7, null, 1, 9L, FROM, 8L, null);

    @Test
    void sealedPerRequestAndTenantAndAppliedOnlyOnceAfterClose() {
        var key = new TenantRrnKeys.DataKey("T1", 1, new byte[32], new byte[32]);
        when(keys.tenantOf("E01")).thenReturn("T1");
        when(keys.current("T1")).thenReturn(key);
        when(keys.find("T1", 1)).thenReturn(Optional.of(key));
        change.save("E01", 5, 7, "000-1111-2222");
        var order = inOrder(info, keys, requests);
        order.verify(info).lockForCreate("E01", 5L);
        order.verify(keys).lockTenant("T1");
        var bytes = ArgumentCaptor.forClass(byte[].class);
        order.verify(requests).seal(eq("E01"), eq(5L), eq(7L), bytes.capture(), eq(1));
        byte[] sealed = bytes.getValue();
        assertThat(sealed).isNotEqualTo(PayEmpAccountService.digits("00011112222"));
        for (String ctx : List.of("form_request:E02:5:7", "form_request:E01:6:7", "form_request:E01:5:8")) {
            assertThatThrownBy(() -> crypto.openData(key.dek(), ctx, sealed)).isInstanceOf(RuntimeException.class);
        }
        var pending = new FormAccountStore.Row("E01", 5, 7, sealed, 1, null, null, null, null);
        when(requests.lock("E01", 5, 7)).thenReturn(pending, APPLIED);
        when(store.accounts("E01", 5L)).thenReturn(List.of(PRIOR));
        when(periods.latestLocked("E01", WorkPeriodKind.PAYROLL_MONTH)).thenReturn(Optional.of(YearMonth.of(2028, 2)));
        var event = new FormRequestApprovedEvent("E01", 7, 1, "BANK", 3, "PAY_ACCOUNT", 5,
                Map.of("effectiveFrom", "2028-02-29", "bankCode", "TEST", "holderName", "가상사원"));
        var input = new AccountRequest("TEST", "00011112222", "가상사원", FROM, null);
        when(accounts.create("E01", "form-link", 5, input)).thenReturn(CURRENT);
        change.apply(event);
        change.apply(event);
        verify(accounts).create("E01", "form-link", 5, input);
        verify(requests).applied("E01", 7, CURRENT, PRIOR, true);
    }

    @Test
    void cancelRestoresOnlyPreviousAccountInSameCompany() {
        when(requests.lock("E01", 5, 7)).thenReturn(APPLIED);
        when(store.accounts("E01", 5L)).thenReturn(List.of(CURRENT,
                new Account(8, 5, "TEST", "*******3333", "가상사원", PRIOR.effectiveFrom(), FROM.minusDays(1))));
        when(store.delete("E01", PayEmpInfoStore.Kind.ACCOUNT, 9)).thenReturn(1);
        when(store.updateAccount("E01", PRIOR, null, null, "hr")).thenReturn(1);
        change.cancel("E01", 5, 7, "hr");
        verify(store).updateAccount("E01", PRIOR, null, null, "hr");
        verify(store, never()).delete(eq("E02"), any(), anyLong());
    }

    @Test
    void nextMonthPaymentShiftsAccountAndBlocksCancellationThroughPayDate() {
        var key = new TenantRrnKeys.DataKey("T1", 1, new byte[32], new byte[32]);
        when(keys.tenantOf("E01")).thenReturn("T1");
        when(keys.find("T1", 1)).thenReturn(Optional.of(key));
        byte[] sealed = crypto.sealData(key.dek(), "form_request:E01:5:7", PayEmpAccountService.digits("00011112222"));
        var pending = new FormAccountStore.Row("E01", 5, 7, sealed, 1, null, null, null, null);
        when(requests.lock("E01", 5, 7)).thenReturn(pending, APPLIED);
        when(requests.latestConfirmed("E01")).thenReturn(YearMonth.from(FROM.minusMonths(1)));
        when(requests.latestConfirmedPayDate("E01", 5)).thenReturn(FROM.plusDays(9), FROM);
        LocalDate shifted = FROM.plusMonths(1);
        var created = new Account(10, 5, "TEST", "*******2222", "가상사원", shifted, null);
        var input = new AccountRequest("TEST", "00011112222", "가상사원", shifted, null);
        when(accounts.create("E01", "form-link", 5, input)).thenReturn(created);
        change.apply(new FormRequestApprovedEvent("E01", 7, 1, "BANK", 3, "PAY_ACCOUNT", 5,
                Map.of("effectiveFrom", FROM.toString(), "bankCode", "TEST", "holderName", "가상사원")));
        verify(requests).applied("E01", 7, created, null, true);
        assertThatThrownBy(() -> change.cancel("E01", 5, 7, "hr"))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("확정");
        verify(store, never()).delete(anyString(), any(), anyLong());
    }

    @Test
    void confirmedRunBlocksCancellation() {
        when(requests.lock("E01", 5, 7)).thenReturn(APPLIED);
        when(requests.latestConfirmed("E01")).thenReturn(YearMonth.from(FROM));
        assertThatThrownBy(() -> change.cancel("E01", 5, 7, "hr"))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("확정");
        verifyNoInteractions(store);
    }
}
