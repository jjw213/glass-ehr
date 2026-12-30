package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.InsuranceLedgerStore.Member;
import com.glassehr.payroll.InsuranceLedgerStore.Premium;
import com.glassehr.payroll.InsuranceOverviewService.Row;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class InsuranceOverviewTest {
    private final InsuranceLedgerStore ledger = mock(InsuranceLedgerStore.class);
    private final PayEmpInfoStore info = mock(PayEmpInfoStore.class);
    private final InsuranceLeaveStore leaves = mock(InsuranceLeaveStore.class);
    private final InsuranceOverviewService service = new InsuranceOverviewService(ledger, info, leaves,
            mock(AppointmentService.class), mock(PayLedgerStore.class));
    private final LocalDate day = LocalDate.of(2028, 2, 29);

    private PayEmpInfoStore.Insurance qualification(long id, String status, LocalDate from, LocalDate to) {
        return new PayEmpInfoStore.Insurance(id, 7, "HEALTH", status, null, from, from, to, null);
    }

    private InsuranceLeaveStore.Row leave(String status) {
        return new InsuranceLeaveStore.Row(1, 7, "X", "가상", "HEALTH", null, day, day, null, null, false,
                status, null, null, null, false, null);
    }

    private Row health(LocalDate date) {
        return service.overview("C1", date).stream().filter(r -> r.insurance().equals("HEALTH")).findFirst().orElseThrow();
    }

    @Test
    void 자격과_휴직_시작일과_마지막날을_포함하고_취소는_제외한다() {
        when(ledger.members(eq("C1"), any())).thenReturn(List.of(new Member(7, "X", "가상", null, null)));
        when(info.insurances("C1", null)).thenReturn(List.of(
                qualification(1, "ACQUIRED", day.minusDays(1), day),
                qualification(2, "LOST", day.plusDays(1), day.plusDays(2)),
                qualification(3, "EXEMPT", day.plusDays(3), null)));
        when(leaves.list("C1", null, false)).thenReturn(List.of(leave("ACTIVE"), leave("CANCELLED")));
        assertThat(health(day.minusDays(2)).status()).isEqualTo("MISSING");
        assertThat(health(day.minusDays(1)).leaveStatus()).isNull();
        assertThat(health(day).status()).isEqualTo("ACQUIRED");
        assertThat(health(day).leaveStatus()).isEqualTo("ACTIVE");
        assertThat(health(day.plusDays(1)).leaveStatus()).isNull();
        assertThat(health(day.plusDays(1)).status()).isEqualTo("LOST");
        assertThat(health(day.plusDays(3)).status()).isEqualTo("EXEMPT");
        when(leaves.list("C1", null, false)).thenReturn(List.of(leave("CANCELLED")));
        assertThat(health(day).leaveStatus()).isNull();
    }

    @Test
    void 다른_법인의_사원은_급여를_읽기_전에_거부한다() {
        assertThatThrownBy(() -> service.detail("C2", 7)).isInstanceOf(PayrollInputException.class);
        verifyNoInteractions(ledger, leaves);
    }

    @Test
    void 내려받기는_동월_차수와_음수_정산을_그대로_남기고_한번_기록한다() {
        var user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn("C1");
        var log = mock(PrivacyAccessLogger.class);
        var source = mock(InsuranceOverviewService.class);
        when(source.detail("C1", 7)).thenReturn(new InsuranceOverviewService.Detail(List.of(), List.of(), List.of(
                new Premium("2028-02", 3, 1, "정기", "PAID", "HEALTH", 900, 1200, -100),
                new Premium("2028-02", 4, 2, "=추가", "CONFIRMED", "HEALTH", 300, 400, 0))));
        var result = new InsuranceOverviewController(source, log).premiums(7, user, new MockHttpServletRequest("GET", "/test"));
        assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(new String(result.getBody(), StandardCharsets.UTF_8).lines().skip(1)).containsExactly(
                "2028-02,1,정기,지급,건강보험,900,-100,1200", "2028-02,2,'=추가,확정,건강보험,300,0,400");
        verify(log).logEach(user, List.of(7L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD, "/test");
    }
}
