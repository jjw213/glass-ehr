package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayEmpInfoService.ForeignFlatRequest;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import com.glassehr.payroll.PayEmpInfoStore.ForeignFlat;
import com.glassehr.payroll.PayEmpInfoStore.Kind;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 외국인근로자 단일세율 신청 등록(#570) 단위 테스트: 같은 급여 구분 앞 기간 자동 종료, 근거 없는 특례 차단(요건·기준값·상여),
 * 법인 격리(404), 권한, 급여 계산 보류·적용. 기준값은 시드(IncomeTaxFixtureTest.rate), 금액은 정답 CSV 값.
 */
class ForeignFlatServiceTest {

    private static final String ENTER = "E01";
    private static final LocalDate FIRST = LocalDate.of(2024, 1, 1);
    private static final LocalDate JAN = LocalDate.of(2026, 1, 1);
    private static final LocalDate JUL = LocalDate.of(2026, 7, 1);

    private final AuthUser user = mock(AuthUser.class);
    private PayEmpInfoStore store;
    private PayEmpInfoService service;

    @BeforeEach
    void setUp() {
        store = mock(PayEmpInfoStore.class);
        LegalRateService rates = mock(LegalRateService.class);
        when(rates.firstEffectiveFrom(IncomeTaxCalculator.FLAT_MAX_YEARS_KEY))
                .thenReturn(java.util.Optional.of(ForeignFlatTaxFixtureTest.PERIOD_FROM));
        when(rates.findEffective(anyString(), any())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            LocalDate day = inv.getArgument(1);
            return IncomeTaxFixtureTest.rate(key, day)
                    .map(v -> new LegalRateRow(key, day, null, v, "X", "시드", null));
        });
        service = new PayEmpInfoService(store, mock(PayItemStore.class), null, null, rates);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("pay1");
        when(store.employee(ENTER, 1L)).thenReturn(java.util.Optional.of(new Emp(1L, "A001", "가짜사원", JAN, null)));
    }

    private static ForeignFlat flat(long id, String kind, LocalDate from, LocalDate to) {
        return new ForeignFlat(id, 1L, kind, FIRST, null, FIRST, from, to);
    }

    @Test
    void 포기한_해의_연말까지_적용하고_다음_과세기간부터_중단한다() {
        LocalDate end = LocalDate.of(2026, 12, 31);
        LocalDate june = JUL.minusDays(1);
        ForeignFlat saved = new ForeignFlat(9, 1L, "REGULAR", FIRST, null, JAN, JAN, end, june);
        when(store.foreignFlat(ENTER, 9L)).thenReturn(java.util.Optional.of(flat(9, "REGULAR", JAN, null)),
                java.util.Optional.of(saved));
        ForeignFlat result = service.updateForeignFlat(user, 9L,
                new ForeignFlatRequest(null, FIRST, null, JAN, JAN, null, june));
        verify(store).updateForeignFlat(ENTER, saved, "pay1");
        assertThat(result.covers(JUL)).isTrue();
        assertThat(result.covers(end)).isTrue();
        assertThat(result.covers(end.plusDays(1))).isFalse();

        when(store.foreignFlats(ENTER, 1L)).thenReturn(List.of(saved));
        assertThatThrownBy(() -> service.createForeignFlat(user, 1L,
                new ForeignFlatRequest(null, FIRST, null, JAN, JUL, null)))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("포기신청서");
    }

    @Test
    void 포기서_누락으로_중도_종료하거나_제출_연도와_다른_종료일을_지정할_수_없다() {
        when(store.foreignFlat(ENTER, 9L)).thenReturn(java.util.Optional.of(flat(9, "REGULAR", JAN, null)));
        LocalDate june = JUL.minusDays(1);
        for (ForeignFlatRequest request : List.of(
                new ForeignFlatRequest(null, FIRST, null, JAN, JAN, june),
                new ForeignFlatRequest(null, FIRST, null, JAN, JAN, june, june),
                new ForeignFlatRequest(null, FIRST, null, JAN, JAN, LocalDate.of(2027, 12, 31), june),
                new ForeignFlatRequest(null, FIRST, null, JAN, JAN, null, JAN.minusDays(1)))) {
            assertThatThrownBy(() -> service.createForeignFlat(user, 1L, request))
                    .isInstanceOfSatisfying(PayrollInputException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
            assertThatThrownBy(() -> service.updateForeignFlat(user, 9L, request))
                    .isInstanceOfSatisfying(PayrollInputException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(store, never()).insertForeignFlat(anyString(), any(), anyString());
        verify(store, never()).updateForeignFlat(anyString(), any(), anyString());

        when(store.employee(ENTER, 1L)).thenReturn(java.util.Optional.of(new Emp(1L, "A001", "가짜사원", JAN, june)));
        service.updateForeignFlat(user, 9L, new ForeignFlatRequest(null, FIRST, null, FIRST, JAN, june));
        verify(store).updateForeignFlat(ENTER, flat(9, "REGULAR", JAN, june), "pay1");
    }

    @Test
    void 같은_급여_구분의_앞_신청은_새_시작일_전날로_닫는다() {
        when(store.foreignFlats(ENTER, 1L)).thenReturn(List.of(flat(1, "REGULAR", JAN, null)));
        when(store.insertForeignFlat(eq(ENTER), any(), eq("pay1"))).thenReturn(9L);
        when(store.foreignFlat(ENTER, 9L)).thenReturn(java.util.Optional.of(flat(9, "REGULAR", JUL, null)));
        service.createForeignFlat(user, 1L, new ForeignFlatRequest(null, FIRST, null, FIRST, JUL, null));
        verify(store).updateForeignFlat(ENTER, flat(1, "REGULAR", JAN, JUL.minusDays(1)), "pay1");
        verify(store).insertForeignFlat(ENTER, flat(0, "REGULAR", JUL, null), "pay1");
    }

    @Test
    void 연말에_시작해도_다음_해_신청_기한_당일까지_등록한다() {
        LocalDate from = LocalDate.of(2025, 12, 31);
        LocalDate applied = LocalDate.of(2026, 1, 10);
        when(store.insertForeignFlat(eq(ENTER), any(), eq("pay1"))).thenReturn(9L);
        when(store.foreignFlat(ENTER, 9L)).thenReturn(java.util.Optional.of(
                new ForeignFlat(9, 1L, "REGULAR", FIRST, null, applied, from, null)));
        service.createForeignFlat(user, 1L, new ForeignFlatRequest(null, FIRST, null, applied, from, null));
        verify(store).insertForeignFlat(ENTER, new ForeignFlat(0, 1L, "REGULAR", FIRST, null, applied, from, null), "pay1");
    }

    @Test
    void 신청_기한을_넘기면_소급_등록과_수정을_막는다() {
        when(store.foreignFlat(ENTER, 9L)).thenReturn(java.util.Optional.of(flat(9, "REGULAR", JUL, null)));
        for (LocalDate applied : List.of(LocalDate.of(2026, 2, 11), LocalDate.of(2026, 6, 1))) {
            ForeignFlatRequest request = new ForeignFlatRequest(null, FIRST, null, applied, JAN, null);
            assertThatThrownBy(() -> service.createForeignFlat(user, 1L, request))
                    .hasMessageContaining("2026-02-10")
                    .isInstanceOfSatisfying(PayrollInputException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
            assertThatThrownBy(() -> service.updateForeignFlat(user, 9L, request))
                    .hasMessageContaining("2026-02-10")
                    .isInstanceOfSatisfying(PayrollInputException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(store, never()).insertForeignFlat(anyString(), any(), anyString());
        verify(store, never()).updateForeignFlat(anyString(), any(), anyString());
    }

    @Test
    void 상여_기타_급여_구분은_국세청_해석_확인_전이라_받지_않는다() {
        for (String kind : List.of("BONUS", "OTHER", "ETC")) {
            assertThatThrownBy(() -> service.createForeignFlat(user, 1L, new ForeignFlatRequest(kind, FIRST, null, FIRST, JUL, null)))
                    .isInstanceOfSatisfying(PayrollInputException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(store, never()).insertForeignFlat(anyString(), any(), anyString());
    }

    @Test
    void 특례_요건에_맞지_않거나_기준값이_없으면_근거_없는_특례라_막는다() {
        List<ForeignFlatRequest> bad = List.of(
                // 개시 시한(2029-12-31, 현행 시드) 다음 날 최초 근로
                new ForeignFlatRequest("REGULAR", LocalDate.of(2030, 1, 1), null, JAN, LocalDate.of(2030, 1, 1), null),
                // 구법 5년: 2017-06-15 최초 근로는 2022 과세기간이 적용 기간 안에 끝나지 않는다
                new ForeignFlatRequest("REGULAR", LocalDate.of(2017, 6, 15), null, JAN, LocalDate.of(2022, 1, 1), null),
                // 개시 시한 기준값이 수록되기 전(2016-12-31) — 근거 미확인
                new ForeignFlatRequest("REGULAR", LocalDate.of(2016, 1, 1), null, JAN, LocalDate.of(2016, 12, 31), null),
                // 2000년부터 계속 근무(기산일 2014-01-01)라도 20년째 과세기간(2033년)을 넘기면 막는다
                new ForeignFlatRequest("REGULAR", LocalDate.of(2000, 1, 1), null, JAN, LocalDate.of(2034, 1, 1), null));
        for (ForeignFlatRequest r : bad) {
            assertThatThrownBy(() -> service.createForeignFlat(user, 1L, r))
                    .isInstanceOfSatisfying(PayrollInputException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        }
        // 기간 경계: 구법 5번째 과세기간(2021)은 등록할 수 있다
        when(store.insertForeignFlat(eq(ENTER), any(), eq("pay1"))).thenReturn(9L);
        when(store.foreignFlat(ENTER, 9L)).thenReturn(java.util.Optional.of(flat(9, "REGULAR", JAN, null)));
        service.createForeignFlat(user, 1L,
                new ForeignFlatRequest("REGULAR", LocalDate.of(2017, 6, 15), null, LocalDate.of(2021, 12, 31), LocalDate.of(2021, 12, 31), null));
        // 최초 근로일이 적용 시작일 뒤이거나 필수값이 없으면 400
        assertThatThrownBy(() -> service.createForeignFlat(user, 1L, new ForeignFlatRequest(null, JUL, null, JUL, JAN, null)))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.createForeignFlat(user, 1L, new ForeignFlatRequest(null, null, null, JAN, JAN, null)))
                .isInstanceOf(PayrollInputException.class);
        // 기준값 조회가 없는 구성에서는 등록하지 않는다
        PayEmpInfoService noRates = new PayEmpInfoService(store, mock(PayItemStore.class), null, null, null);
        assertThatThrownBy(() -> noRates.createForeignFlat(user, 1L, new ForeignFlatRequest(null, FIRST, null, FIRST, JUL, null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 경과조치_대상은_2014년_전_최초_근로일로_등록하고_재입국_근무일을_받는다() {
        when(store.insertForeignFlat(eq(ENTER), any(), eq("pay1"))).thenReturn(9L);
        when(store.foreignFlat(ENTER, 9L)).thenReturn(java.util.Optional.of(flat(9, "REGULAR", JAN, null)));
        LocalDate since2000 = LocalDate.of(2000, 1, 1);
        LocalDate reentry = LocalDate.of(2015, 3, 1);
        // 2014-01-01 당시 계속 근무: 기산일 2014-01-01 → 2026년 등록 가능(리뷰 지적 사례)
        service.createForeignFlat(user, 1L, new ForeignFlatRequest(null, since2000, null, JAN, JAN, null));
        verify(store).insertForeignFlat(ENTER, new ForeignFlat(0, 1L, "REGULAR", since2000, null, JAN, JAN, null), "pay1");
        // 재입국 근무일을 기산일로 → 2034년 등록 가능
        LocalDate y2034 = LocalDate.of(2034, 1, 1);
        service.createForeignFlat(user, 1L, new ForeignFlatRequest(null, since2000, reentry, JAN, y2034, null));
        verify(store).insertForeignFlat(ENTER, new ForeignFlat(0, 1L, "REGULAR", since2000, reentry, JAN, y2034, null), "pay1");
        // 재입국 근무일은 최초 근로가 2014년 전이고 재입국이 2014-01-01 이후·적용 시작일 이전일 때만
        for (ForeignFlatRequest r : List.of(
                new ForeignFlatRequest(null, FIRST, reentry, JAN, JAN, null),
                new ForeignFlatRequest(null, since2000, LocalDate.of(2013, 12, 31), JAN, JAN, null),
                new ForeignFlatRequest(null, since2000, JUL, JAN, JAN, null))) {
            assertThatThrownBy(() -> service.createForeignFlat(user, 1L, r))
                    .isInstanceOfSatisfying(PayrollInputException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
    }

    @Test
    void 단일세율_과세표준에는_사용자_부담_건강_고용보험료만_더한다() {
        List<PayCalcStore.InsuranceRow> rows = List.of(
                new PayCalcStore.InsuranceRow(1L, "NATIONAL_PENSION", 0, 0, 0, 100, 100, false, ""),
                new PayCalcStore.InsuranceRow(1L, "HEALTH", 0, 0, 0, 200, 210, false, ""),
                new PayCalcStore.InsuranceRow(1L, "LONG_TERM_CARE", 0, 0, 0, 30, 30, false, ""),
                new PayCalcStore.InsuranceRow(1L, "EMPLOYMENT", 0, 0, 0, 40, 65, false, ""),
                new PayCalcStore.InsuranceRow(1L, "INDUSTRIAL_ACCIDENT", 0, 0, 0, 0, 50, false, ""));
        assertThat(PayCalcService.flatEmployerPremium(rows)).isEqualTo(275L);
    }

    @Test
    void 다른_법인_사원이나_신청은_404() {
        when(store.employee(ENTER, 99L)).thenReturn(java.util.Optional.empty());
        assertThatThrownBy(() -> service.createForeignFlat(user, 99L, new ForeignFlatRequest(null, FIRST, null, FIRST, JUL, null)))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        when(store.foreignFlat(ENTER, 77L)).thenReturn(java.util.Optional.empty());
        assertThatThrownBy(() -> service.updateForeignFlat(user, 77L, new ForeignFlatRequest(null, FIRST, null, FIRST, JUL, null)))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.delete(user, Kind.FOREIGN_FLAT, 77L)).isInstanceOf(PayrollInputException.class);
        verify(store, never()).insertForeignFlat(anyString(), any(), anyString());
        verify(store, never()).updateForeignFlat(anyString(), any(), anyString());
        verify(store, never()).delete(anyString(), any(), anyLong());
    }

    @Test
    void 등록_수정은_급여_마감_권한이_필요하다() throws Exception {
        for (var m : List.of(
                PayEmpInfoController.class.getMethod("createForeignFlat", long.class, ForeignFlatRequest.class, AuthUser.class),
                PayEmpInfoController.class.getMethod("updateForeignFlat", long.class, ForeignFlatRequest.class, AuthUser.class))) {
            assertThat(m.getAnnotation(RequiresPermission.class).value()).containsExactly(Permission.PAYROLL_CLOSE);
        }
    }

    @Test
    void 급여_계산은_요건을_넘긴_신청을_간이세액표로_바꾸지_않고_보류한다() {
        LocalDate day = LocalDate.of(2026, 4, 30);
        var taxCtx = new PayCalcService.TaxContext(IncomeTaxFixtureTest.table(day), IncomeTaxFixtureTest.params(day), null, null);
        var flatCtx = new PayCalcService.FlatContext(ForeignFlatTaxFixtureTest.rule(day), null, null);
        List<PayCalcEngine.Warning> warnings = new ArrayList<>();
        // 정답 CSV 2026-04-30: 과세 2,900,000 + 비과세 100,000(배제) → 소득세 570,000 · 지방 57,000
        var tax = PayCalcService.foreignFlatTax(taxCtx, flatCtx, flat(1, "REGULAR", JAN, null), day, 3_000_000L, warnings);
        assertThat(tax.incomeTax()).isEqualTo(570_000L);
        assertThat(tax.localTax()).isEqualTo(57_000L);
        assertThat(tax.basis()).contains("조세특례제한법 제18조의2제2항");
        assertThat(warnings).isEmpty();

        var old = new ForeignFlat(2, 1L, "REGULAR", LocalDate.of(2017, 6, 15), null, FIRST, JAN, null);
        LocalDate y2022 = LocalDate.of(2022, 1, 31);
        var oldCtx = new PayCalcService.FlatContext(ForeignFlatTaxFixtureTest.rule(y2022), null, null);
        assertThat(PayCalcService.foreignFlatTax(taxCtx, oldCtx, old, y2022, 3_000_000L, warnings)).isNull();
        assertThat(warnings).extracting(PayCalcEngine.Warning::code).containsExactly("FOREIGN_FLAT_HELD");

        warnings.clear();
        var missing = new PayCalcService.FlatContext(null, "TAX_RATE_MISSING", "없음");
        assertThat(PayCalcService.foreignFlatTax(taxCtx, missing, flat(1, "REGULAR", JAN, null), day, 1L, warnings)).isNull();
        assertThat(warnings).extracting(PayCalcEngine.Warning::code).containsExactly("TAX_RATE_MISSING");
    }
}
