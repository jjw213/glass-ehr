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
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.PayPaymentDataService.MapSave;
import com.glassehr.payroll.PayPaymentDataStore.Basis;
import com.glassehr.payroll.PayPaymentDataStore.PayerMap;
import com.glassehr.payroll.PayPaymentDataStore.Payment;
import com.glassehr.payroll.PayPaymentDataStore.RunRef;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** #554 공통 지급 자료 판정(기간·검토·지급자 매핑)과 매핑 저장 검증. 금액·번호는 가짜 값이다. */
class PayPaymentDataServiceTest {

    private final PayPaymentDataStore store = mock(PayPaymentDataStore.class);
    private final PrivacyAccessLogger logger = mock(PrivacyAccessLogger.class);
    private final Clock clock = Clock.fixed(java.time.Instant.parse("2027-03-31T15:30:00Z"), ZoneId.of("Asia/Seoul"));
    private final PayPaymentDataService service = new PayPaymentDataService(store, logger, clock);
    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay1", 1L, Set.of(), Set.of(Permission.PAYROLL_CLOSE),
            Set.of(), "127.0.0.1", null, Map.of());

    private static Payment pay(long run, long emp, String site, String stage, LocalDate payDate, Long tax) {
        return new Payment(run, 2, "REGULAR", "정기", "INTERNAL", stage, "202703", payDate, emp, "E" + emp, "예시" + emp,
                site, "본사(예시)", 1_000, 100, 900, tax, tax == null ? null : tax / 10);
    }

    private static PayerMap map(long id, String site, LocalDate from, LocalDate to) {
        return new PayerMap(id, site, "본사(예시)", "예시지급자" + id, "0000000001", "예시제출자", "0000000002", "가상세무서",
                "사업자등록증(예시)", from, to);
    }

    @Test
    void 매핑_유효기간으로_지급자를_찾고_누락_중복은_오류() {
        when(store.payments("C001", Basis.PAY_MONTH, "202703", "202703", null)).thenReturn(List.of(
                pay(1, 7, "S01", "PAID", LocalDate.of(2027, 3, 25), 30L),
                pay(1, 8, "S02", "PAID", LocalDate.of(2027, 3, 25), 30L),
                pay(1, 9, "S03", "PAID", LocalDate.of(2027, 3, 25), 30L)));
        when(store.maps("C001")).thenReturn(List.of(
                map(1, "S01", LocalDate.of(2026, 1, 1), LocalDate.of(2027, 3, 24)),
                map(2, "S01", LocalDate.of(2027, 3, 25), null),
                map(3, "S03", LocalDate.of(2027, 1, 1), null),
                map(4, "S03", LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31))));

        var view = service.payments(user, "PAY_MONTH", "2027-03", "2027-03", null, "/api/withholding-tax/payments");

        assertThat(view.rows()).extracting(PayPaymentDataService.Row::mapId).containsExactly(2L, null, null);
        assertThat(view.rows().get(1).error()).contains("매핑이 없어요");
        assertThat(view.rows().get(2).error()).contains("둘 이상");
        assertThat(view.blocked()).isTrue();
        assertThat(view.rows().get(0).withholdDate()).isEqualTo(LocalDate.of(2027, 3, 25));
        assertThat(view.rows().get(0).incomeKind()).isEqualTo("EARNED");
        assertThat(view.rows().get(0).deemedDate()).isNull();
        verify(logger).logEach(user, List.of(7L, 8L, 9L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                "/api/withholding-tax/payments");
    }

    @Test
    void 미지급_미래지급일_세액미확인은_검토_대상이고_합계는_확인된_세액만() {
        when(store.payments(eq("C001"), eq(Basis.PAY_DATE), eq("202703"), eq("202704"), eq("S01"))).thenReturn(List.of(
                pay(1, 7, "S01", "CONFIRMED", LocalDate.of(2027, 3, 25), 30L),
                pay(2, 7, "S01", "PAID", LocalDate.of(2027, 4, 10), 50L),
                pay(3, 8, "S01", "PAID", LocalDate.of(2027, 3, 31), null)));
        when(store.maps("C001")).thenReturn(List.of(map(1, "S01", LocalDate.of(2020, 1, 1), null)));
        when(store.missingConfirm("C001", Basis.PAY_DATE, "202703", "202704"))
                .thenReturn(List.of(new RunRef(5, "상여", "202703", LocalDate.of(2027, 3, 30), "PAID")));
        when(store.unpaidUpTo("C001", "202704", "S01"))
                .thenReturn(List.of(new RunRef(1, "정기", "202703", LocalDate.of(2027, 3, 25), "CONFIRMED")));

        var view = service.payments(user, "PAY_DATE", "2027-03", "2027-04", "S01", "/p");

        var rows = view.rows();
        assertThat(rows.get(0).paidDate()).isNull();
        assertThat(rows.get(0).withholdDate()).isNull();
        assertThat(rows.get(0).reviews()).anyMatch(s -> s.contains("실제 지급 여부"));
        assertThat(rows.get(1).reviews()).anyMatch(s -> s.contains("아직 오지 않았어요"));
        assertThat(rows.get(2).reviews()).anyMatch(s -> s.contains("세액을 확인"));
        assertThat(rows.get(2).incomeTax()).isNull();
        assertThat(view.total().count()).isEqualTo(3);
        assertThat(view.total().empCount()).isEqualTo(2);
        assertThat(view.total().gross()).isEqualTo(3_000);
        assertThat(view.total().incomeTax()).isEqualTo(80);
        assertThat(view.total().localTax()).isEqualTo(8);
        assertThat(view.total().taxUnknown()).isEqualTo(1);
        assertThat(view.siteTotals()).singleElement().extracting(PayPaymentDataService.Total::siteCode).isEqualTo("S01");
        assertThat(view.errors()).singleElement().extracting(PayPaymentDataService.Issue::kind).isEqualTo("MISSING_CONFIRM");
        assertThat(view.reviews()).singleElement().extracting(PayPaymentDataService.Issue::kind).isEqualTo("UNPAID");
        verify(logger).logEach(user, List.of(7L, 8L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, "/p");
    }

    @Test
    void 기간_입력_검사() {
        assertThatThrownBy(() -> service.payments(user, null, "2027-04", "2027-03", null, "/p"))
                .hasMessageContaining("앞이에요");
        assertThatThrownBy(() -> service.payments(user, null, "2025-01", "2027-01", null, "/p"))
                .hasMessageContaining("24개월");
        assertThatThrownBy(() -> service.payments(user, "ETC", "2027-01", "2027-01", null, "/p"))
                .hasMessageContaining("기간 기준");
        assertThatThrownBy(() -> service.payments(user, null, "202701", "2027-01", null, "/p"))
                .hasMessageContaining("YYYY-MM");
        assertThatThrownBy(() -> service.payments(user, null, "2027-01", "2027-01", "X1", "/p"))
                .hasMessageContaining("사업장");
        verify(store, never()).payments(anyString(), any(), anyString(), anyString(), any());
    }

    private static MapSave save(Long id, String site, LocalDate from, LocalDate to) {
        return new MapSave(id, site, "예시지급자", "000-00-00001", "예시제출자", "0000000002", "가상세무서", "사업자등록증(예시)",
                from, to);
    }

    @Test
    void 매핑_저장은_사업장을_잠그고_겹침을_막는다() {
        when(store.lockSite("C001", "S01")).thenReturn(true);
        when(store.overlapping("C001", "S01", LocalDate.of(2027, 1, 1), null, null)).thenReturn(List.of(3L));
        assertThatThrownBy(() -> service.saveMap(user, save(null, "S01", LocalDate.of(2027, 1, 1), null)))
                .hasMessageContaining("겹치는");
        verify(store, never()).insert(anyString(), any(), anyString());

        when(store.overlapping("C001", "S01", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), null))
                .thenReturn(List.of());
        service.saveMap(user, save(null, "S01", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)));
        verify(store).insert(eq("C001"), any(), eq("pay1"));
    }

    @Test
    void 매핑_입력_검사와_다른_법인_사업장_거부() {
        assertThatThrownBy(() -> service.saveMap(user, save(null, "S01", null, null))).hasMessageContaining("시작일");
        assertThatThrownBy(() -> service.saveMap(user, save(null, "S01", LocalDate.of(2027, 2, 1), LocalDate.of(2027, 1, 1))))
                .hasMessageContaining("앞이에요");
        assertThatThrownBy(() -> service.saveMap(user, new MapSave(null, "S01", "a", "12", "b", "0000000002", "c", "d",
                LocalDate.of(2027, 1, 1), null))).hasMessageContaining("10자리");
        assertThatThrownBy(() -> service.saveMap(user, new MapSave(null, "S01", "a", "0000000001", "b", "0000000002", "c",
                " ", LocalDate.of(2027, 1, 1), null))).hasMessageContaining("근거");
        when(store.lockSite("C001", "S09")).thenReturn(false);
        assertThatThrownBy(() -> service.saveMap(user, save(null, "S09", LocalDate.of(2027, 1, 1), null)))
                .hasMessageContaining("없는 사업장");
        verify(store, never()).insert(anyString(), any(), anyString());
    }

    @Test
    void 매핑_수정은_사업장을_바꾸지_않고_자기_자신과는_겹침으로_보지_않는다() {
        when(store.find("C001", 5L)).thenReturn(map(5, "S01", LocalDate.of(2027, 1, 1), null));
        assertThatThrownBy(() -> service.saveMap(user, save(5L, "S02", LocalDate.of(2027, 1, 1), null)))
                .hasMessageContaining("바꿀 수 없어요");
        when(store.lockSite("C001", "S01")).thenReturn(true);
        when(store.overlapping(eq("C001"), eq("S01"), any(), isNull(), eq(5L))).thenReturn(List.of());
        service.saveMap(user, save(5L, "S01", LocalDate.of(2027, 1, 1), null));
        verify(store).update(eq("C001"), any(), eq("pay1"));
        when(store.find("C001", 6L)).thenReturn(null);
        assertThatThrownBy(() -> service.saveMap(user, save(6L, "S01", LocalDate.of(2027, 1, 1), null)))
                .hasMessageContaining("찾을 수 없어요");
        when(store.delete("C001", 6L)).thenReturn(0);
        assertThatThrownBy(() -> service.deleteMap(user, 6L)).hasMessageContaining("찾을 수 없어요");
    }
}
