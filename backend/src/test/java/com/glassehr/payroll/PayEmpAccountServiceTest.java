package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantKeyedData;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.payroll.PayEmpAccountService.AccountRequest;
import com.glassehr.payroll.PayEmpInfoStore.Account;
import com.glassehr.payroll.PayEmpInfoStore.Cipher;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** 급여 지급 계좌(#415): 고객사 키 암호화·가림·원문 보기(사유)·키 교체 재암호화. 계좌번호는 가짜 값. */
class PayEmpAccountServiceTest {

    private static final String ENTER = "E01";
    private static final String TENANT = "T1";
    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);
    private static final String FAKE_NO = "000-1111-2222";

    private final AuthUser user = mock(AuthUser.class);
    private final RrnCrypto crypto = new RrnCrypto("1:" + key(1), "1", key(9));
    private final TenantRrnKeys.DataKey v1 = new TenantRrnKeys.DataKey(TENANT, 1, bytes(3), bytes(4));
    private final TenantRrnKeys.DataKey v2 = new TenantRrnKeys.DataKey(TENANT, 2, bytes(5), bytes(6));
    private PayEmpInfoStore store;
    private TenantRrnKeys keys;
    private PayEmpAccountService service;

    @BeforeEach
    void setUp() {
        store = mock(PayEmpInfoStore.class);
        keys = mock(TenantRrnKeys.class);
        service = new PayEmpAccountService(store, new PayEmpInfoService(store, mock(PayItemStore.class)), keys,
                crypto);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("pay1");
        when(store.employee(ENTER, 1L)).thenReturn(Optional.of(new Emp(1L, "A001", "가짜사원", JAN, null)));
        when(store.bankExists(ENTER, "TEST_BANK")).thenReturn(true);
        when(keys.tenantOf(ENTER)).thenReturn(TENANT);
        when(keys.current(TENANT)).thenReturn(v1);
        when(keys.find(TENANT, 1)).thenReturn(Optional.of(v1));
        when(keys.find(TENANT, 2)).thenReturn(Optional.of(v2));
    }

    private byte[] saveAndCapture() {
        ArgumentCaptor<Account> row = ArgumentCaptor.forClass(Account.class);
        ArgumentCaptor<byte[]> sealed = ArgumentCaptor.forClass(byte[].class);
        when(store.insertAccount(eq(ENTER), row.capture(), sealed.capture(), eq(1), eq("pay1"))).thenReturn(7L);
        when(store.account(ENTER, 7L)).thenAnswer(i -> Optional.of(row.getValue()));
        Account a = service.create(user, 1L, new AccountRequest("TEST_BANK", FAKE_NO, "가짜사원", JAN, null));
        assertThat(a.accountNoMasked()).isEqualTo("*******2222");
        return sealed.getValue();
    }

    @Test
    void 계좌번호는_암호문으로만_저장하고_화면에는_가린_값() {
        byte[] sealed = saveAndCapture();
        assertThat(new String(sealed, StandardCharsets.ISO_8859_1)).doesNotContain("00011112222");
        verify(keys).lockTenant(TENANT);
    }

    @Test
    void 원문_보기는_사유가_필요하고_같은_사원_맥락에서만_풀린다() {
        byte[] sealed = saveAndCapture();
        when(store.accountCipher(ENTER, 7L)).thenReturn(Optional.of(new Cipher(7L, ENTER, 1L, sealed, 1)));
        assertThatThrownBy(() -> service.reveal(user, 7L, " ")).isInstanceOfSatisfying(PayrollInputException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        PayEmpAccountService.Reveal r = service.reveal(user, 7L, "급여 이체 확인");
        assertThat(r.accountNo()).isEqualTo("00011112222");
        assertThat(r.logEmpId()).isEqualTo(1L);

        // 다른 사원 행으로 옮긴 암호문은 풀리지 않는다(AAD).
        when(store.accountCipher(ENTER, 8L)).thenReturn(Optional.of(new Cipher(8L, ENTER, 2L, sealed, 1)));
        assertThatThrownBy(() -> service.reveal(user, 8L, "급여 이체 확인")).isInstanceOf(RuntimeException.class);
    }

    @Test
    void 다른_법인_계좌_원문_보기는_404() {
        when(store.accountCipher(ENTER, 70L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.reveal(user, 70L, "급여 이체 확인"))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 형식이_틀린_계좌번호는_입력값을_문구에_넣지_않고_400() {
        assertThatThrownBy(() -> service.create(user, 1L,
                new AccountRequest("TEST_BANK", "12ab-99", "가짜사원", JAN, null)))
                .isInstanceOf(PayrollInputException.class).hasMessageNotContaining("12ab");
        assertThatThrownBy(() -> service.create(user, 1L,
                new AccountRequest("NO_BANK", FAKE_NO, "가짜사원", JAN, null))).isInstanceOf(PayrollInputException.class);
        verify(store, never()).insertAccount(anyString(), any(), any(), anyInt(), anyString());
    }

    @Test
    void 기존_계좌를_닫기_전에_고객사를_잠근다() {
        Account old = new Account(3L, 1L, "TEST_BANK", "****2222", "가짜사원", JAN.minusYears(1), null);
        when(store.accounts(ENTER, 1L)).thenReturn(List.of(old));
        saveAndCapture();
        var order = org.mockito.Mockito.inOrder(keys, store);
        order.verify(keys).lockTenant(TENANT);
        order.verify(store).updateAccount(ENTER, new Account(3L, 1L, "TEST_BANK", "****2222", "가짜사원",
                JAN.minusYears(1), JAN.minusDays(1)), null, null, "pay1");
        order.verify(store).insertAccount(eq(ENTER), any(), any(), eq(1), eq("pay1"));
    }

    @Test
    void 수정에서_계좌번호를_비우면_암호문은_그대로() {
        Account cur = new Account(7L, 1L, "TEST_BANK", "****2222", "가짜사원", JAN, null);
        when(store.account(ENTER, 7L)).thenReturn(Optional.of(cur));
        when(store.accounts(ENTER, 1L)).thenReturn(List.of(cur));
        service.update(user, 7L, new AccountRequest("TEST_BANK", "", "새예금주", JAN, null));
        verify(store).updateAccount(eq(ENTER), any(), eq(null), eq(null), eq("pay1"));
    }

    @Test
    void 키_교체_때_새_키로_다시_암호화하고_못_푼_행은_남긴다() {
        byte[] sealed = saveAndCapture();
        when(store.lockAccountsNotOnForTenant(TENANT, 2, 0L, 100)).thenReturn(List.of(
                new Cipher(7L, ENTER, 1L, sealed, 1), new Cipher(9L, ENTER, 1L, new byte[] {1, 2, 3}, 1)));
        ArgumentCaptor<byte[]> resealed = ArgumentCaptor.forClass(byte[].class);
        TenantKeyedData.Batch b = service.reencrypt(TENANT, keys, v2, 0L, 100);
        assertThat(b).isEqualTo(new TenantKeyedData.Batch(9L, 2, 1));
        verify(store).rekeyAccount(eq(ENTER), eq(7L), resealed.capture(), eq(2));
        verify(store, never()).rekeyAccount(anyString(), eq(9L), any(), anyInt());
        assertThat(crypto.openData(v2.dek(), PayEmpAccountService.context(ENTER, 1L), resealed.getValue()))
                .isEqualTo("00011112222".getBytes(StandardCharsets.US_ASCII));
        verify(store, never()).rekeyAccount(anyString(), anyLong(), any(), eq(1));
    }

    @Test
    void 가림은_뒤_4자리만_남긴다() {
        assertThat(PayEmpAccountService.mask("1234")).isEqualTo("****");
        assertThat(PayEmpAccountService.mask("123456")).isEqualTo("**3456");
    }

    private static byte[] bytes(int fill) {
        byte[] b = new byte[32];
        Arrays.fill(b, (byte) fill);
        return b;
    }

    private static String key(int fill) {
        return Base64.getEncoder().encodeToString(bytes(fill));
    }
}
