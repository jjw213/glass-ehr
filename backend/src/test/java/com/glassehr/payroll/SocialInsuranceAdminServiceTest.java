package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.tenant.EnterSettingService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/** 4대보험 관리: 사업장 산재보험료율 입력 검사(사업장·요율 범위·기간 겹침)와 요율 항목 묶기. */
class SocialInsuranceAdminServiceTest {

    private final AccidentRateStore store = mock(AccidentRateStore.class);
    private final SocialInsuranceAdminService service = new SocialInsuranceAdminService(mock(JdbcTemplate.class), store,
            mock(EnterSettingService.class), mock(InsuranceNoticeStore.class));
    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    @BeforeEach
    void setUp() {
        when(store.lockActiveSite("C001", "S01")).thenReturn(true);
        when(store.insert(eq("C001"), any(), eq("pay"))).thenReturn(9L);
        when(store.find("C001", 9L)).thenReturn(Optional.of(row(9L, LocalDate.of(2026, 1, 1), null)));
    }

    private static AccidentRateStore.Row row(long id, LocalDate from, LocalDate to) {
        return new AccidentRateStore.Row(id, "S01", "본사", null, "가상 업종", new BigDecimal("7.5"), BigDecimal.ZERO, from,
                to, null);
    }

    private static SocialInsuranceAdminService.AccidentRequest req(String site, String rate, LocalDate from, LocalDate to) {
        return new SocialInsuranceAdminService.AccidentRequest(site, "  ", " 가상 업종 ", rate == null ? null : new BigDecimal(rate),
                null, from, to, " ");
    }

    @Test
    void 사업장_요율을_넣고_빈_코드_메모는_비운다() {
        service.createAccident(user, req("S01", "7.5", LocalDate.of(2026, 1, 1), null));
        var order = inOrder(store);
        order.verify(store).lockActiveSite("C001", "S01");
        order.verify(store).forSite("C001", "S01");
        verify(store).insert(eq("C001"), eq(new AccidentRateStore.Row(0L, "S01", null, null, "가상 업종",
                new BigDecimal("7.5"), BigDecimal.ZERO, LocalDate.of(2026, 1, 1), null, null)), eq("pay"));
    }

    @Test
    void 없는_사업장_범위_밖_요율_뒤집힌_기간은_거부한다() {
        for (var bad : List.of(req("S09", "7.5", LocalDate.of(2026, 1, 1), null),
                req("S01", "1000", LocalDate.of(2026, 1, 1), null), req("S01", "-1", LocalDate.of(2026, 1, 1), null),
                req("S01", "1.23456", LocalDate.of(2026, 1, 1), null), req("S01", null, LocalDate.of(2026, 1, 1), null),
                req("S01", "7.5", null, null), req("S01", "7.5", LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1)))) {
            assertThatThrownBy(() -> service.createAccident(user, bad)).isInstanceOfSatisfying(PayrollInputException.class,
                    e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(store, never()).insert(any(), any(), any());
    }

    @Test
    void 같은_사업장_기간이_겹치면_409_끝난_기간_뒤면_넣는다() {
        when(store.forSite("C001", "S01")).thenReturn(List.of(row(1L, LocalDate.of(2025, 1, 1), null)));
        assertThatThrownBy(() -> service.createAccident(user, req("S01", "7.5", LocalDate.of(2026, 1, 1), null)))
                .isInstanceOfSatisfying(PayrollInputException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("2025-01-01");
                });
        when(store.forSite("C001", "S01")).thenReturn(List.of(row(1L, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31))));
        service.createAccident(user, req("S01", "7.5", LocalDate.of(2026, 1, 1), null));
        verify(store).insert(eq("C001"), any(), eq("pay"));
    }

    @Test
    void 수정은_자기_자신과는_겹침으로_보지_않는다() {
        when(store.find("C001", 1L)).thenReturn(Optional.of(row(1L, LocalDate.of(2025, 1, 1), null)));
        when(store.forSite("C001", "S01")).thenReturn(List.of(row(1L, LocalDate.of(2025, 1, 1), null)));
        service.updateAccident(user, 1L, req("S01", "8", LocalDate.of(2025, 1, 1), null));
        var order = inOrder(store);
        order.verify(store).lockActiveSite("C001", "S01");
        order.verify(store).forSite("C001", "S01");
        verify(store).update(eq("C001"), any(), eq("pay"));
    }

    @Test
    void 법령_항목과_임시_값이_없어도_계산에_필요한_항목을_선택할_수_있다() {
        var rows = service.rates(user, LocalDate.of(2027, 1, 1)).rates();
        assertThat(rows).extracting(SocialInsuranceAdminService.RateView::itemCode)
                .containsOnlyOnce("EMPLOYMENT_PREMIUM_TRUNC_UNIT", "EMPLOYMENT_LOSS_LOOKBACK_DAYS",
                        "INDUSTRIAL_ACCIDENT_PREMIUM_TRUNC_UNIT");
        assertThat(rows).allSatisfy(row -> {
            assertThat(row.value()).isNull();
            assertThat(row.group()).isNotEqualTo("OTHER");
        });
    }

    @Test
    void 날짜와_나이_계산에_쓰는_임시_기준값은_소수를_거부한다() {
        for (String code : List.of("employment_loss_lookback_days", "HEALTH_ACQUIRE_MONTH_DAY",
                "NATIONAL_PENSION_MAX_AGE", "EMPLOYMENT_UNEMPLOYMENT_EXEMPT_AGE", "EMPLOYMENT_CONTINUOUS_MONTHS")) {
            var request = new SocialInsuranceAdminService.OverrideRequest(code, new BigDecimal("0.5"),
                    LocalDate.of(2027, 1, 1), null, "공단 안내");
            assertThatThrownBy(() -> service.addOverride(user, request))
                    .isInstanceOf(PayrollInputException.class).hasMessageContaining("정수");
        }
    }

    @Test
    void 국민연금_기준소득월액_상하한은_소수_금액을_거부한다() {
        for (String code : List.of("national_pension_base_min", "NATIONAL_PENSION_BASE_MAX")) {
            var request = new SocialInsuranceAdminService.OverrideRequest(code, new BigDecimal("410000.5"),
                    LocalDate.of(2027, 7, 1), null, "공단 안내");
            assertThatThrownBy(() -> service.addOverride(user, request))
                    .isInstanceOf(PayrollInputException.class).hasMessageContaining("원 단위 정수");
        }
    }

    @Test
    void 끝수_처리_단위는_0을_거부한다() {
        for (String code : List.of("industrial_accident_premium_trunc_unit", "NATIONAL_PENSION_BASE_TRUNC_UNIT")) {
            var request = new SocialInsuranceAdminService.OverrideRequest(code, new BigDecimal("0.00"),
                    LocalDate.of(2027, 1, 1), null, "공단 안내");
            assertThatThrownBy(() -> service.addOverride(user, request))
                    .isInstanceOf(PayrollInputException.class).hasMessageContaining("0보다");
        }
    }

    @Test
    void 요율_항목은_보험별로_묶는다() {
        assertThat(SocialInsuranceAdminService.group("LONG_TERM_CARE_INCOME_RATE")).isEqualTo("LONG_TERM_CARE");
        assertThat(SocialInsuranceAdminService.group("HEALTH_EMPLOYEE_RATE")).isEqualTo("HEALTH");
        assertThat(SocialInsuranceAdminService.group("EMPLOYMENT_STABILITY_EMPLOYER_RATE_LT150")).isEqualTo("EMPLOYMENT");
        assertThat(SocialInsuranceAdminService.group("INCOME_TAX_X")).isEqualTo("OTHER");
    }

    @Test
    void 회사_임시_기준값은_4대보험_항목_코드와_출처_메모가_있어야_하고_기간이_겹치면_409() {
        RateOverrideStore overrides = mock(RateOverrideStore.class);
        service.setOverrides(overrides);
        LocalDate jan = LocalDate.of(2027, 1, 1);
        when(overrides.forItem("C001", "LONG_TERM_CARE_INCOME_RATE")).thenReturn(List.of(
                new RateOverrideStore.Row(1L, "LONG_TERM_CARE_INCOME_RATE", new BigDecimal("0.9994"), jan, null, "의결", "pay")));
        when(overrides.insert(eq("C001"), any(), eq("pay"))).thenReturn(5L);
        when(overrides.find("C001", 5L)).thenReturn(Optional.of(new RateOverrideStore.Row(5L, "HEALTH_PREMIUM_MAX",
                BigDecimal.ONE, jan, null, "고시", "pay")));
        var ok = new SocialInsuranceAdminService.OverrideRequest("health_premium_max", BigDecimal.ONE, jan, null, " 고시 ");
        assertThat(service.addOverride(user, ok).overrideId()).isEqualTo(5L);
        org.mockito.ArgumentCaptor<RateOverrideStore.Row> saved = org.mockito.ArgumentCaptor.forClass(RateOverrideStore.Row.class);
        org.mockito.Mockito.verify(overrides).insert(eq("C001"), saved.capture(), eq("pay"));
        assertThat(saved.getValue().itemCode()).isEqualTo("HEALTH_PREMIUM_MAX");
        assertThat(saved.getValue().memo()).isEqualTo("고시");

        assertThatThrownBy(() -> service.addOverride(user, new SocialInsuranceAdminService.OverrideRequest("BASE_PAY",
                BigDecimal.ONE, jan, null, "x"))).hasMessageContaining("항목 코드");
        assertThatThrownBy(() -> service.addOverride(user, new SocialInsuranceAdminService.OverrideRequest(
                "HEALTH_PREMIUM_MAX", BigDecimal.ONE, jan, null, " "))).hasMessageContaining("출처 메모");
        assertThatThrownBy(() -> service.addOverride(user, new SocialInsuranceAdminService.OverrideRequest(
                "HEALTH_PREMIUM_MAX", BigDecimal.valueOf(-1), jan, null, "x"))).hasMessageContaining("0 이상");
        assertThatThrownBy(() -> service.addOverride(user, new SocialInsuranceAdminService.OverrideRequest(
                "LONG_TERM_CARE_INCOME_RATE", BigDecimal.ONE, LocalDate.of(2027, 6, 1), null, "x")))
                .hasMessageContaining("겹쳐요");
    }
}
