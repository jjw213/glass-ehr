package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.glassehr.auth.*;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantRrnKeys;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.*;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PayTransferServiceTest {
    private final PayRunStore runs = mock(PayRunStore.class);
    private final PayLedgerStore ledger = mock(PayLedgerStore.class);
    private final PayTransferStore store = mock(PayTransferStore.class);
    private final TenantRrnKeys keys = mock(TenantRrnKeys.class);
    private final RrnCrypto crypto = mock(RrnCrypto.class);
    private final PrivacyAccessLogger log = mock(PrivacyAccessLogger.class);
    private final PayTransferService service = new PayTransferService(runs, ledger, store, keys, crypto, log);
    private final AuthUser user = mock(AuthUser.class);
    private final LocalDate day = LocalDate.of(2099, 3, 25);
    private final PayRunStore.Run run = mock(PayRunStore.Run.class);
    private final byte[] dek = new byte[32];

    private PayLedgerStore.Emp emp(long id, long net) {
        return new PayLedgerStore.Emp(id, "00" + id, "예시" + id, null, null, null, null, null, null, null,
                null, null, null, null, null, null, net, net, 0, 0, net, 0);
    }

    private PayTransferStore.Account account(long id, String digits) {
        byte[] sealed = {(byte) id};
        when(crypto.openData(dek, PayEmpAccountService.context("ZZ", id), sealed))
                .thenReturn(digits.getBytes(StandardCharsets.US_ASCII));
        return new PayTransferStore.Account(new PayEmpInfoStore.Cipher(id, "ZZ", id, sealed, 1), "FAKE", "예시1");
    }

    private void total(long net) {
        when(ledger.latest("ZZ", 7)).thenReturn(Optional.of(new PayLedgerStore.Head(7, 2, "209903", "REGULAR",
                "시험", day, 1, 5, net, 0, net, 0, "tester", null)));
    }

    @BeforeEach void setup() {
        when(user.enterCd()).thenReturn("ZZ");
        when(user.loginId()).thenReturn("tester");
        when(run.stage()).thenReturn("CONFIRMED");
        when(runs.find("ZZ", 7)).thenReturn(Optional.of(run));
        when(runs.lock("ZZ", 7)).thenReturn(Optional.of(run));
        when(keys.tenantOf("ZZ")).thenReturn("TEST");
        when(keys.find("TEST", 1)).thenReturn(Optional.of(new TenantRrnKeys.DataKey("TEST", 1, dek, null)));
        total(590);
        when(ledger.emps("ZZ", 7, 2)).thenReturn(List.of(emp(1, 100), emp(2, 200), emp(3, 300), emp(4, -10), emp(5, 0)));
        var accounts = List.of(account(1, "000000001234"), account(2, "000000001234"), account(4, "000000009999"));
        when(store.accounts(eq("ZZ"), any())).thenReturn(accounts);
    }

    @Test void 대사_제외사유_경고_가림_엑셀과_원문로그() throws Exception {
        var view = service.preview(user, 7, Set.of(2L), "/preview");
        assertThat(view.sentTotal()).isEqualTo(100);
        assertThat(view.excludedTotal()).isEqualTo(490);
        assertThat(view.byReason()).containsExactlyInAnyOrderEntriesOf(Map.of("실지급 0 이하", -10L, "계좌 없음", 300L, "담당자 제외", 200L));
        assertThat(view.rows().get(1).warnings()).containsExactly("같은 계좌 중복", "예금주 불일치");
        assertThat(view.rows().get(0).masked()).isEqualTo("********1234");
        assertThat(view.toString()).doesNotContain("000000001234");
        verify(log).logEach(user, List.of(1L,2L,3L,4L,5L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, "/preview");
        when(run.stage()).thenReturn("PAID");
        byte[] file = service.export(user, 7, new PayTransferService.Request(Set.of(2L), view.revision(), "시험 이체"), "/export");
        try (var zip = new ZipInputStream(new ByteArrayInputStream(file))) {
            while (!zip.getNextEntry().getName().endsWith("sheet1.xml")) zip.closeEntry();
            assertThat(new String(zip.readAllBytes(), StandardCharsets.UTF_8)).containsOnlyOnce("000000001234")
                    .contains("담당자 제외", "<v>490</v>", "<v>-10</v>").doesNotContain("000000009999");
        }
        verify(log).logTransfer(user, List.of(1L), "시험 이체", "/export");
        verify(store).save(eq("ZZ"), eq("tester"), eq(7L), eq(view),
                eq(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file))), argThat(m -> m.keySet().equals(Set.of(1L))));
    }

    @Test void 대사불일치_미확정_오래된미리보기_거부() {
        var req = new PayTransferService.Request(Set.of(), "old", "시험 이체");
        assertThatThrownBy(() -> service.export(user, 7, req, "/")).hasMessageContaining("변경");
        total(591);
        assertThatThrownBy(() -> service.export(user, 7, req, "/")).hasMessageContaining("합계");
        when(run.stage()).thenReturn("CALCULATED");
        assertThatThrownBy(() -> service.preview(user, 7, Set.of(), "/")).hasMessageContaining("확정 이후");
        verify(store, never()).save(any(), any(), anyLong(), any(), any(), any());
    }

    @Test void 다른법인의_차수는_조회와_생성_모두_거부() {
        when(user.enterCd()).thenReturn("OTHER");
        assertThatThrownBy(() -> service.preview(user, 7, Set.of(), "/")).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.export(user, 7, new PayTransferService.Request(Set.of(), "", "시험 이체"), "/"))
                .hasMessageContaining("찾을 수 없어요");
        verifyNoInteractions(ledger, store, crypto, log);
    }
}
