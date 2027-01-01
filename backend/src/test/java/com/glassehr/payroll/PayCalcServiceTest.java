package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalRateItem;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalScope;
import com.glassehr.legalrate.LegalScopeKey;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PayRunStore.Target;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.workperiod.WorkPeriodGuard;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.mockito.ArgumentCaptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 지급 항목 계산 서비스(#417): 차수 단계 검사, 다시 계산하면 결과 교체, 근태 미구독 고객사의 수기·엑셀 원장 계산,
 * 가산율·규모 기준을 legal_rate·LegalScope 에서 읽는지(값이 없으면 0 대신 경고), 무급 휴직 일할.
 * 가산율 값은 seed/legal_rate_hr_current.sql 과 같은 값(근로기준법 제56조)을 목으로 돌려준다.
 */
class PayCalcServiceTest {

    private AccidentRateStore accidentStore;

    private static final String ENTER = "C001";
    private static final YearMonth MONTH = YearMonth.of(2026, 11);
    private static final LocalDate DAY = MONTH.atEndOfMonth();

    private PayRunStore runs;
    private PayCalcStore store;
    private PayItemStore items;
    private PayEmpInfoStore empInfo;
    private PayrollInputStore inputs;
    private AppointmentService appointments;
    private LegalRateService legalRates;
    private LegalScope scope;
    private EnterSettingService settings;
    private PayCalcService service;
    private final PayItemRules itemRules = mock(PayItemRules.class);
    private final AverageWageService averages = mock(AverageWageService.class);
    private final InsuranceNoticeStore notices = mock(InsuranceNoticeStore.class);
    private IncomeTaxStore incomeTaxes;
    private AuthUser user;

    @BeforeEach
    void setUp() {
        runs = mock(PayRunStore.class);
        store = mock(PayCalcStore.class);
        items = mock(PayItemStore.class);
        empInfo = mock(PayEmpInfoStore.class);
        inputs = mock(PayrollInputStore.class);
        appointments = mock(AppointmentService.class);
        legalRates = mock(LegalRateService.class);
        scope = mock(LegalScope.class);
        settings = mock(EnterSettingService.class);
        PayItemService itemService = new PayItemService(items, legalRates);
        accidentStore = mock(AccidentRateStore.class);
        incomeTaxes = mock(IncomeTaxStore.class);
        service = new PayCalcService(runs, store, items, itemService, empInfo, inputs, appointments, legalRates,
                scope, settings, mock(WorkPeriodGuard.class), incomeTaxes, averages, accidentStore,
                notices, mock(BonusRuleStore.class), itemRules);
        // 간이세액표·소득세 legal_rate 는 시드 텍스트 그대로(IncomeTaxFixtureTest 가 정답 fixture 로 검증한 값)
        when(incomeTaxes.table(any())).thenAnswer(inv -> Optional.of(IncomeTaxFixtureTest.table(inv.getArgument(0))));
        when(incomeTaxes.ratioKeys()).thenReturn(IncomeTaxFixtureTest.ratioKeys());
        when(legalRates.findEffective(anyString(), any())).thenAnswer(inv -> IncomeTaxFixtureTest
                .rate(inv.getArgument(0), inv.getArgument(1)).map(v -> new LegalRateRow(inv.getArgument(0),
                        LocalDate.of(2024, 3, 1), null, v, "WON", "소득세법 시행령 별표 2", null)));
        family(1, 0);
        user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("hr");
        run("INPUT");
        when(runs.targets(ENTER, 1L)).thenReturn(List.of(new Target(10L, LocalDate.of(2020, 1, 1), null,
                false, false, false)));
        when(store.nextVersion(ENTER, 1L)).thenReturn(2L);
        when(settings.value(eq(ENTER), eq(EnterSettingKey.PAY_PRORATION_METHOD), any())).thenReturn(1);
        when(settings.value(eq(ENTER), eq(EnterSettingKey.PAY_MONTHLY_STD_MINUTES), any())).thenReturn(12540);
        when(empInfo.fixedItems(ENTER, null)).thenReturn(List.of());
        when(empInfo.wages(ENTER, 10L)).thenReturn(List.of(new PayEmpInfoStore.Wage(1L, 10L, "MONTHLY", 2_508_000L,
                LocalDate.of(2020, 1, 1), null, null, null)));
        when(appointments.leavePeriods(eq(ENTER), any(), any())).thenReturn(List.of());
        // 4대보험(#418)은 PayCalcInsuranceTest 에서 본다. 여기서는 적용 제외 신고로 두어 지급·세액 경고만 보게 한다.
        var insuranceRows = java.util.stream.Stream.of("NATIONAL_PENSION", "HEALTH",
                "LONG_TERM_CARE", "EMPLOYMENT").map(k -> new PayEmpInfoStore.Insurance(1L, 10L, k, "EXEMPT", null,
                LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 1), null, "테스트")).toList();
        when(empInfo.insurances(ENTER, null)).thenReturn(insuranceRows);
        when(empInfo.insurances(ENTER, 10L)).thenReturn(insuranceRows);
        rate(LegalRateItem.OVERTIME_PREMIUM_RATE, "50");
        rate(LegalRateItem.NIGHT_PREMIUM_RATE, "50");
        rate(LegalRateItem.HOLIDAY_PREMIUM_RATE, "50");
        rate(LegalRateItem.HOLIDAY_EXCESS_PREMIUM_RATE, "100");
        when(scope.applies(LegalScopeKey.OVERTIME_PREMIUM, ENTER, DAY)).thenReturn(true);
        when(items.list(ENTER)).thenReturn(List.of(
                item("BASE", "WAGE", null, true, true),
                item("OT_PAY", "PREMIUM", "OVERTIME_MIN", false, false),
                item("BONUS_X", "INPUT", null, false, false)));
    }

    @Test
    void 단일세율은_당월_비과세와_사용자부담분을_신고에만_더하고_소급분은_구분을_유지한다() {
        단일세율_소급_준비(0);
        service.calculate(user, 1L);

        var result = saved();
        assertThat(result.taxable()).isEqualTo(2_508_000L + 30_000);
        assertThat(result.nontax()).isEqualTo(120_000);
        assertThat(result.gross()).isEqualTo(2_658_000);
        verify(store).saveReportAmounts(ENTER, 1L, 10L, 2_508_000L + 100_000 + 410 + 230 + 30_000, 20_000);
    }

    @Test
    void 단일세율은_건강보험_기준금액이_없으면_세액과_소급분을_포함한_신고금액을_보류한다() {
        단일세율_소급_준비(20_000);
        when(settings.value(ENTER, EnterSettingKey.PAY_INSURANCE_NOTICE_MODE, DAY)).thenReturn(0);
        when(empInfo.insurances(ENTER, null)).thenReturn(List.of(new PayEmpInfoStore.Insurance(
                1L, 10L, "HEALTH", "ACQUIRED", null, MONTH.atDay(1), MONTH.atDay(1), null, "테스트")));

        service.calculate(user, 1L);

        assertThat(saved().warnings()).extracting(PayCalcEngine.Warning::code)
                .contains("INSURANCE_BASE_MISSING", "FOREIGN_FLAT_HELD");
        assertThat(savedTax()).isNull();
        verify(store, never()).saveReportAmounts(anyString(), anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void 단일세율은_고용보험_요율이_없으면_세액과_신고금액을_보류한다() {
        단일세율_소급_준비(0);
        when(settings.value(ENTER, EnterSettingKey.PAY_INSURANCE_NOTICE_MODE, DAY)).thenReturn(0);
        when(empInfo.insurances(ENTER, null)).thenReturn(List.of(new PayEmpInfoStore.Insurance(
                1L, 10L, "HEALTH", "EXEMPT", null, MONTH.atDay(1), MONTH.atDay(1), null, "테스트")));

        service.calculate(user, 1L);

        assertThat(saved().warnings()).extracting(PayCalcEngine.Warning::code)
                .contains("INSURANCE_RATE_MISSING", "FOREIGN_FLAT_HELD");
        assertThat(savedTax()).isNull();
        verify(store, never()).saveReportAmounts(anyString(), anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void 단일세율은_고용보험_고지만_누락돼도_세액과_신고금액을_보류한다() {
        단일세율_소급_준비(0);
        when(empInfo.insurances(ENTER, null)).thenReturn(List.of(new PayEmpInfoStore.Insurance(
                1L, 10L, "EMPLOYMENT", "ACQUIRED", 2_508_000L, MONTH.atDay(1), MONTH.atDay(1), null, "테스트")));
        when(notices.byEmployee(ENTER, MONTH)).thenReturn(Map.of(10L, Map.of("HEALTH", new long[]{400, 410})));

        service.calculate(user, 1L);

        assertThat(saved().warnings()).extracting(PayCalcEngine.Warning::code).contains("FOREIGN_FLAT_HELD");
        assertThat(savedTax()).isNull();
        verify(store, never()).saveReportAmounts(anyString(), anyLong(), anyLong(), anyLong(), anyLong());
    }

    @Test
    void 단일세율은_건강보험_고지_0원과_고용보험_적용제외를_미산정으로_보지_않는다() {
        단일세율_소급_준비(0);
        when(empInfo.insurances(ENTER, null)).thenReturn(List.of(new PayEmpInfoStore.Insurance(
                1L, 10L, "EMPLOYMENT", "EXEMPT", null, MONTH.atDay(1), MONTH.atDay(1), null, "테스트")));
        when(notices.byEmployee(ENTER, MONTH)).thenReturn(Map.of(10L, Map.of("HEALTH", new long[]{0, 0})));

        service.calculate(user, 1L);

        assertThat(savedTax()).isNotNull();
        verify(store).saveReportAmounts(ENTER, 1L, 10L, 2_638_000L, 20_000);
    }

    @Test
    void 월중_퇴직일까지_유효한_단일세율을_마지막_급여와_신고에_적용한다() {
        LocalDate retire = MONTH.atDay(15);
        when(runs.targets(ENTER, 1L)).thenReturn(List.of(new Target(10L, LocalDate.of(2020, 1, 1), retire,
                false, false, false)));
        단일세율_소급_준비(0, retire);
        service.calculate(user, 1L);

        long base = 2_508_000L / 2 + 100_000 + 410 + 230;
        var expected = IncomeTaxCalculator.foreignFlat(IncomeTaxFixtureTest.params(LocalDate.of(2026, 12, 10)),
                ForeignFlatTaxFixtureTest.rule(DAY), base);
        var tax = savedTax();
        assertThat(tax.incomeTax()).isEqualTo(expected.incomeTax());
        assertThat(tax.localTax()).isEqualTo(expected.localTax());
        verify(store).saveReportAmounts(ENTER, 1L, 10L, base + 30_000, 20_000);
    }

    @Test
    void 지급월과_귀속월_모두_단일세율이면_비과세_소급분도_과세로_신고한다() {
        단일세율_소급_준비(20_000);
        service.calculate(user, 1L);

        assertThat(saved().nontax()).isEqualTo(120_000);
        verify(store).saveReportAmounts(ENTER, 1L, 10L, 2_658_000L + 410 + 230, 0);
    }

    @Test
    void 지급월이_일반이면_특례_귀속월의_소급분만_과세로_옮긴다() {
        단일세율_소급_준비(12_000);
        when(empInfo.foreignFlats(ENTER, null)).thenReturn(List.of());
        service.calculate(user, 1L);

        assertThat(saved().nontax()).isEqualTo(120_000);
        verify(store).saveReportAmounts(ENTER, 1L, 10L, 2_508_000L + 30_000 + 12_000, 108_000);
    }

    private void 단일세율_소급_준비(long flatRetro) {
        단일세율_소급_준비(flatRetro, null);
    }

    private void 단일세율_소급_준비(long flatRetro, LocalDate end) {
        var first = LocalDate.of(2024, 1, 1);
        when(empInfo.foreignFlats(ENTER, null)).thenReturn(List.of(
                new PayEmpInfoStore.ForeignFlat(1, 10L, "REGULAR", first, null, first, first, end)));
        when(legalRates.firstEffectiveFrom(IncomeTaxCalculator.FLAT_MAX_YEARS_KEY))
                .thenReturn(Optional.of(ForeignFlatTaxFixtureTest.PERIOD_FROM));
        when(settings.value(ENTER, EnterSettingKey.PAY_INSURANCE_NOTICE_MODE, DAY)).thenReturn(1);
        when(notices.byEmployee(ENTER, MONTH)).thenReturn(Map.of(10L, Map.of(
                "HEALTH", new long[]{400, 410}, "EMPLOYMENT", new long[]{200, 230})));
        when(items.list(ENTER)).thenReturn(List.of(item("BASE", "WAGE", null, true, true),
                new PayItemStore.Row(2, "A", "수당", "PAY", "NONTAX", "K", false, false, false, true,
                        first, null, "INPUT", null, null, false),
                item("RT", "INPUT", null, false, false), item("RN", "INPUT", null, false, false)));
        when(items.nontaxKind("K")).thenReturn(Optional.of(
                new PayItemStore.NontaxKind("K", "수당", "테스트", null, null)));
        PayRetroStore retro = mock(PayRetroStore.class);
        service.setRetroStore(retro);
        when(retro.forRun(ENTER, 1L)).thenReturn(Map.of(10L, new PayRetroStore.RunRetro(30_000, 20_000, 0, 0, flatRetro)));
        when(retro.setting(ENTER)).thenReturn(Optional.of(new PayRetroStore.Setting("RT", "RN")));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(200L, "A", 100_000L, null, "MANUAL"),
                ledger(201L, "RT", 30_000L, null, "RETRO"), ledger(202L, "RN", 20_000L, null, "RETRO")));
    }

    @Test
    void 작업은_계산_결과를_저장한_인원만_센다() {
        PayRunService stages = mock(PayRunService.class);
        when(stages.lockRun(ENTER, 1L)).thenAnswer(inv -> runs.find(ENTER, 1L).orElseThrow());
        PayRunJobs jobs = new PayRunJobs(runs, service, stages,
                new TransactionTemplate(mock(PlatformTransactionManager.class)), Runnable::run);
        var job = jobs.start(user, 1L, PayRunJobs.Operation.CALCULATE);
        assertThat(job.status()).isEqualTo(PayRunJobs.Status.DONE);
        assertThat(job.processed()).isEqualTo(1);
        assertThat(job.total()).isEqualTo(1);
        org.mockito.Mockito.doThrow(new IllegalStateException()).when(store).insertDeductions(eq(ENTER), eq(1L), any());
        var failed = jobs.start(user, 1L, PayRunJobs.Operation.CALCULATE);
        assertThat(failed.status()).isEqualTo(PayRunJobs.Status.FAILED);
        assertThat(failed.processed()).isZero();
        assertThat(failed.total()).isEqualTo(1);
    }

    @Test
    void 사용중지_항목은_신청서_취소_정산만_계산한다() {
        when(items.list(ENTER)).thenReturn(List.of(item("BASE", "WAGE", null, true, true),
                new PayItemStore.Row(2, "BONUS_X", "상여", "PAY", "TAXABLE", null, false, false,
                        false, false, DAY, null)));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(101L, "BONUS_X", -30_000L, null, "REQUEST"),
                ledger(102L, "BONUS_X", 50_000L, null, "MANUAL")));
        service.calculate(user, 1L);
        assertThat(amount(saved(), "BONUS_X")).isEqualTo(-30_000L);
    }

    @Test
    void 근태_미구독_고객사도_수기_엑셀_원장으로_계산하고_이전_결과를_바꾼다() {
        // 근태 마감 없이 엑셀(FILE)로 넣은 연장 분 60분, 수기(MANUAL)로 넣은 금액 행
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(100L, "OVERTIME_MIN", null, 60L, "FILE"),
                ledger(101L, "BONUS_X", 30_000L, null, "MANUAL")));

        service.calculate(user, 1L);

        PayCalcEngine.Result r = saved();
        assertThat(r.warnings()).isEmpty();
        assertThat(amount(r, "BASE")).isEqualTo(2_508_000L);
        // legal-fixtures payroll-overtime-premium.csv night_overtime_30: 60분 → 18000원
        assertThat(amount(r, "OT_PAY")).isEqualTo(18_000L);
        assertThat(amount(r, "BONUS_X")).isEqualTo(30_000L);
        var order = inOrder(store);
        // 다음 버전은 이전 결과를 지우기 전에 구한다(지운 뒤면 늘 1)
        order.verify(store).nextVersion(ENTER, 1L);
        order.verify(store).deleteRun(ENTER, 1L);
        order.verify(store).insert(eq(ENTER), eq(1L), any(), any(), any(), eq(2L), eq("hr"));
    }

    @Test
    void 차수_금액_조정은_다시_계산해도_계산값_대신_쓰이고_세액은_조정_금액_기준() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        when(empInfo.wages(ENTER, 10L)).thenReturn(List.of(new PayEmpInfoStore.Wage(1L, 10L, "MONTHLY", 2_000_000L,
                LocalDate.of(2020, 1, 1), null, null, null)));
        family(11, 0);
        PayRunAdjustStore adjusts = mock(PayRunAdjustStore.class);
        when(adjusts.list(ENTER, 1L)).thenReturn(List.of(
                new PayRunAdjustStore.Row(10L, "BASE", 3_140_000L, "계약 연봉 변경 소급", "hr", null),
                new PayRunAdjustStore.Row(10L, "BONUS_X", 0L, "이번 달 지급 안 함", "hr", null)));
        service.setAdjusts(adjusts);

        service.calculate(user, 1L);

        PayCalcEngine.Result r = saved();
        assertThat(amount(r, "BASE")).isEqualTo(3_140_000L);
        assertThat(r.lines()).filteredOn(l -> l.code().equals("BASE")).singleElement()
                .satisfies(l -> assertThat(l.basis()).contains("담당자 조정"));
        assertThat(amount(r, "BONUS_X")).isZero();
        // 과세 합계가 조정 금액 기준 → 월 3,140,000원 가족 11명 세액(fixture 3,200원)
        assertThat(savedTax().incomeTax()).isEqualTo(3_200L);
        assertThat(r.warnings()).filteredOn(w -> w.code().equals("ITEM_ADJUSTED")).hasSize(2)
                .allSatisfy(w -> assertThat(w.note()).isTrue());
    }

    @Test
    void 소급분이_반영된_지급_항목은_저장과_결과_삭제_전에_거부한다() {
        run("CALCULATED");
        var writer = mock(PayrollInputWriter.class);
        var adjusts = mock(PayRunAdjustStore.class);
        var retro = mock(PayRetroStore.class);
        service.setInputWriter(writer);
        service.setAdjusts(adjusts);
        service.setRetroStore(retro);
        when(retro.forRun(ENTER, 1L)).thenReturn(Map.of(10L, new PayRetroStore.RunRetro(20_000, 0, 0, 0)));
        when(retro.setting(ENTER)).thenReturn(Optional.of(new PayRetroStore.Setting("BASE", "BONUS_X")));

        assertThatThrownBy(() -> service.saveAdjustment(user, 1L,
                new PayCalcService.AdjustRequest(10L, "BASE", 15_000L, "정정")))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("소급분");
        org.mockito.Mockito.verifyNoInteractions(adjusts, writer);
        verify(store, never()).deleteRun(ENTER, 1L);

        // 비과세 소급분이 없으면 설정에 등록된 항목도 조정할 수 있다.
        service.saveAdjustment(user, 1L, new PayCalcService.AdjustRequest(10L, "BONUS_X", 15_000L, "정정"));
        verify(adjusts).upsert(ENTER, 1L, 10L, "BONUS_X", 15_000L, "정정", "hr");
    }

    @Test
    void 자격_없이_별도_정산만_있는_보험은_원장_저장과_결과_삭제_전에_거부한다() {
        run("CALCULATED");
        var writer = mock(PayrollInputWriter.class);
        service.setInputWriter(writer);
        var rows = new ArrayList<PayCalcStore.InsuranceRow>();
        var source = new InsuranceAdjustment(1L, 10L, "GENERAL", "HEALTH", "EMPLOYEE", 20_000L,
                List.of(new InsuranceAdjustment.Payment(MONTH, 20_000L, false)), 0, 0);
        InsuranceAdjustment.apply(List.of(source), MONTH, false, java.util.Set.of(), rows, new ArrayList<>());
        when(store.insurances(ENTER, 1L)).thenReturn(rows);
        when(empInfo.insurances(ENTER, 10L)).thenReturn(List.of());

        assertThatThrownBy(() -> service.saveAdjustment(user, 1L,
                new PayCalcService.AdjustRequest(10L, "HEALTH", 15_000L, "정정")))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("자격 이력");
        org.mockito.Mockito.verifyNoInteractions(writer);
        verify(store, never()).deleteRun(ENTER, 1L);
    }

    @Test
    void 휴직이_없는_공단_고지_방식은_자격_이력_없이도_원장_정산을_반영한다() {
        run("CALCULATED");
        var writer = mock(PayrollInputWriter.class);
        service.setInputWriter(writer);
        when(settings.value(ENTER, EnterSettingKey.PAY_INSURANCE_NOTICE_MODE, DAY)).thenReturn(1);
        when(empInfo.insurances(ENTER, 10L)).thenReturn(List.of());
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(new PayCalcStore.InsuranceRow(10L, "HEALTH",
                0, 0, 20_000, 20_000, 0, false, InsuranceAdjustment.SETTLEMENT_ONLY)));
        when(store.employeeAdjustmentPosted(ENTER, 1L, 10L, "HEALTH")).thenReturn(20_000L);

        service.saveAdjustment(user, 1L, new PayCalcService.AdjustRequest(10L, "HEALTH", 15_000L, "정정"));
        verify(writer).put(eq(ENTER), eq(10L), eq(MONTH), eq(PayrollInputItem.HEALTH_SETTLE),
                eq(-5_000L), eq(PayrollInputSource.MANUAL), eq(PayrollInputStore.month(MONTH)), any(), eq("hr"));
    }

    @Test
    void 보험_공제_조정은_보험료를_덮지_않고_차액만큼_수기_정산_금액을_더해_넣는다() {
        PayrollInputWriter writer = mock(PayrollInputWriter.class);
        service.setInputWriter(writer);
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(new PayCalcStore.InsuranceRow(10L, "HEALTH", 3_000_000L,
                100_000L, 5_000L, 105_000L, 100_000L, false, "기준")));
        // 같은 달 수기 정산 5,000원이 이미 있다 → 원하는 공제 90,000원이면 5,000 + (90,000 − 105,000) = −10,000원으로 바꾼다
        when(inputs.list(ENTER, MONTH, 10L, false)).thenReturn(List.of(
                new PayrollInputStore.Row(7L, 10L, PayrollInputStore.month(MONTH), "HEALTH_SETTLE", 5_000L, null, null,
                        "MANUAL", PayrollInputStore.month(MONTH), "이전 정산", "ACTIVE", "hr", null, null, null, null)));
        var view = service.saveAdjustment(user, 1L, new PayCalcService.AdjustRequest(10L, "HEALTH", 90_000L, "고지서와 맞춤"));
        assertThat(view.itemName()).isEqualTo("건강보험");
        org.mockito.Mockito.verify(writer).put(eq(ENTER), eq(10L), eq(MONTH), eq(PayrollInputItem.HEALTH_SETTLE),
                eq(-10_000L), eq(PayrollInputSource.MANUAL), eq(PayrollInputStore.month(MONTH)),
                org.mockito.ArgumentMatchers.contains("고지서와 맞춤"), eq("hr"));
    }

    @Test
    void 공단_고지_우선이면_휴직_정산_이동이_없어도_보험_공제_조정을_막는다() {
        PayrollInputWriter writer = mock(PayrollInputWriter.class);
        service.setInputWriter(writer);
        // 고지에 정산분 10,000원이 포함된 경우 수기 5,000원을 더해도 대사 후 공제액은 그대로다.
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(new PayCalcStore.InsuranceRow(10L, "HEALTH", 0L,
                100_000L, 0L, 100_000L, 100_000L, false, "공단 고지 금액 우선")));
        when(store.leaveEmployeeMovements(ENTER, 1L, 10L, "HEALTH")).thenReturn(List.of());

        assertThatThrownBy(() -> service.saveAdjustment(user, 1L,
                new PayCalcService.AdjustRequest(10L, "HEALTH", 105_000L, "추가 정산")))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("급여 입력 원장");
        org.mockito.Mockito.verifyNoInteractions(writer);
        verify(store, never()).deleteRun(ENTER, 1L);
    }

    @Test
    void 보험_조정은_복직_분납_자동_정산분이_원장_정산으로_소비되는_것까지_고려해_넣는다() {
        PayrollInputWriter writer = mock(PayrollInputWriter.class);
        service.setInputWriter(writer);
        // 정기 보험료 100,000원 + 자동 분납 10,000원(원장 정산 0) = 공제 110,000원
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(new PayCalcStore.InsuranceRow(10L, "HEALTH", 3_000_000L,
                100_000L, 10_000L, 110_000L, 100_000L, false, "기준 · 복직 정산")));
        when(store.leaveEmployeeMovements(ENTER, 1L, 10L, "HEALTH")).thenReturn(List.of(new long[] {10_000L, 0L, 0L}));
        when(inputs.list(ENTER, MONTH, 10L, false)).thenReturn(List.of());
        service.saveAdjustment(user, 1L, new PayCalcService.AdjustRequest(10L, "HEALTH", 115_000L, "고지서와 맞춤"));
        // 원장 15,000원이면 분납 10,000원을 기반영분으로 소비하고 자동 가산 0 → 최종 115,000원
        org.mockito.Mockito.verify(writer).put(eq(ENTER), eq(10L), eq(MONTH), eq(PayrollInputItem.HEALTH_SETTLE),
                eq(15_000L), eq(PayrollInputSource.MANUAL), eq(PayrollInputStore.month(MONTH)), any(), eq("hr"));
        org.mockito.Mockito.verify(store).deleteRun(ENTER, 1L);
    }

    @Test
    void 복직_분납과_별도_정산이_겹치면_별도_전기액을_빼고_원장을_역산한다() {
        PayrollInputWriter writer = mock(PayrollInputWriter.class);
        service.setInputWriter(writer);
        when(store.insurances(ENTER, 1L)).thenReturn(List.of(new PayCalcStore.InsuranceRow(10L, "HEALTH", 3_000_000L,
                100_000L, 30_000L, 130_000L, 100_000L, false, "기준 · 복직 정산")));
        when(store.leaveEmployeeMovements(ENTER, 1L, 10L, "HEALTH")).thenReturn(List.of(new long[] {10_000L, 0L, 0L}));
        when(store.employeeAdjustmentPosted(ENTER, 1L, 10L, "HEALTH")).thenReturn(20_000L);

        service.saveAdjustment(user, 1L, new PayCalcService.AdjustRequest(10L, "HEALTH", 115_000L, "공제 조정"));

        // 정기 100,000 + 원장 (−15,000) + 자동 분납 10,000 + 별도 정산 20,000 = 115,000
        verify(writer).put(eq(ENTER), eq(10L), eq(MONTH), eq(PayrollInputItem.HEALTH_SETTLE),
                eq(-15_000L), eq(PayrollInputSource.MANUAL), eq(PayrollInputStore.month(MONTH)), any(), eq("hr"));
    }

    @Test
    void 분납_대사_후_정산_금액이_목표가_되는_원장_정산액() {
        List<long[]> moves = List.<long[]>of(new long[] {10_000L, 0L, 0L});
        assertThat(PayCalcService.settleForTarget(15_000L, moves)).isEqualTo(15_000L);
        // 줄이는 조정: 원장 −5,000원 + 자동 10,000원 = 5,000원
        assertThat(PayCalcService.settleForTarget(5_000L, moves)).isEqualTo(-5_000L);
        assertThat(PayCalcService.settleForTarget(10_000L, moves)).isEqualTo(0L);
        // 고지 포함 3,000원: 원장 중 3,000원 초과분만 기반영분(최대 7,000원)으로 소비된다
        List<long[]> withNotice = List.<long[]>of(new long[] {10_000L, 3_000L, 0L});
        assertThat(PayCalcService.settleForTarget(9_000L, withNotice)).isEqualTo(2_000L);
        assertThat(PayCalcService.settleForTarget(11_000L, withNotice)).isEqualTo(11_000L);
        assertThat(PayCalcService.settleForTarget(8_000L, List.of())).isEqualTo(8_000L);
    }

    @Test
    void 계산된_차수의_금액_조정_저장과_삭제는_같은_트랜잭션에서_계산을_무효화한다() {
        run("CALCULATED");
        PayrollInputWriter writer = mock(PayrollInputWriter.class);
        PayRunAdjustStore adjusts = mock(PayRunAdjustStore.class);
        service.setInputWriter(writer);
        service.setAdjusts(adjusts);
        when(adjusts.delete(ENTER, 1L, 10L, "BASE")).thenReturn(1);

        service.saveAdjustment(user, 1L, new PayCalcService.AdjustRequest(10L, "BASE", 3_000_000L, "소급"));
        service.deleteAdjustment(user, 1L, 10L, "BASE");

        org.mockito.Mockito.verify(writer, org.mockito.Mockito.times(2)).invalidate(ENTER, MONTH, "hr");
        org.mockito.Mockito.verify(store, org.mockito.Mockito.times(2)).deleteRun(ENTER, 1L);
    }

    @Test
    void 과세_금액과_공제대상_가족_수로_소득세와_지방소득세를_저장한다() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        when(empInfo.wages(ENTER, 10L)).thenReturn(List.of(new PayEmpInfoStore.Wage(1L, 10L, "MONTHLY", 3_140_000L,
                LocalDate.of(2020, 1, 1), null, null, null)));
        family(11, 0);

        service.calculate(user, 1L);

        // legal-fixtures payroll-income-tax.csv: 월 3,140,000원 가족 11명 → 소득세 3,200원·지방소득세 320원(2026-03-01 판)
        IncomeTaxCalculator.Tax tax = savedTax();
        assertThat(tax.incomeTax()).isEqualTo(3_200L);
        assertThat(tax.localTax()).isEqualTo(320L);
        assertThat(saved().warnings()).noneMatch(w -> w.code().startsWith("TAX_"));
    }

    @Test
    void 세액표와_자녀_공제는_귀속월이_아니라_지급일_기준() {
        when(empInfo.wages(ENTER, 10L)).thenReturn(List.of(new PayEmpInfoStore.Wage(1L, 10L, "MONTHLY", 2_080_000L,
                LocalDate.of(2020, 1, 1), null, null, null)));
        when(inputs.list(eq(ENTER), any(), eq(null), eq(false))).thenReturn(List.of());
        family(2, 1);
        // 2월 귀속분을 3월 1일(2026.2.27. 개정 시행일 당일)에 지급 → 새 자녀 공제. fixture: 2026-03-01 → 0원, 2026-02-28 → 3,900원
        run("INPUT", YearMonth.of(2026, 2), LocalDate.of(2026, 3, 1));
        service.calculate(user, 1L);
        assertThat(savedTax().incomeTax()).isZero();

        org.mockito.Mockito.clearInvocations(store);
        run("INPUT", YearMonth.of(2026, 2), LocalDate.of(2026, 2, 28));
        service.calculate(user, 1L);
        assertThat(savedTax().incomeTax()).isEqualTo(3_900L);
        assertThat(savedTax().localTax()).isEqualTo(390L);
    }

    @Test
    void 공제대상_가족_정보가_없으면_세액은_비우고_경고() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        when(empInfo.taxFamilies(ENTER, null)).thenReturn(List.of());

        service.calculate(user, 1L);

        assertThat(savedTax()).isNull();
        assertThat(saved().warnings()).anyMatch(w -> w.code().equals("TAX_FAMILY_MISSING"));
    }

    @Test
    void 지급일에_간이세액표가_없으면_세액은_비우고_경고() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        org.mockito.Mockito.doReturn(Optional.empty()).when(incomeTaxes).table(any());

        service.calculate(user, 1L);

        assertThat(savedTax()).isNull();
        assertThat(saved().warnings()).anyMatch(w -> w.code().equals("TAX_TABLE_MISSING"));
    }

    @Test
    void 법령_선택지에_없는_원천징수_비율이면_세액은_비우고_경고() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        when(empInfo.taxFamilies(ENTER, null)).thenReturn(List.of(new PayEmpInfoStore.TaxFamily(1L, 10L, 1, 0, 90,
                LocalDate.of(2020, 1, 1), null)));

        service.calculate(user, 1L);

        assertThat(savedTax()).isNull();
        assertThat(saved().warnings()).anyMatch(w -> w.code().equals("TAX_RATIO_INVALID"));
    }

    @Test
    void 원장_입력이_없으면_0으로_보고_경고가_아닌_확인_사항으로_남긴다() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());

        service.calculate(user, 1L);

        PayCalcEngine.Result r = saved();
        assertThat(r.lines()).extracting(PayCalcEngine.Line::code).containsExactly("BASE");
        assertThat(r.warnings()).filteredOn(PayCalcEngine.Warning::note)
                .extracting(PayCalcEngine.Warning::itemCode).contains("OT_PAY", "BONUS_X");
    }

    @Test
    void 규모_미적용이면_연장근로는_100퍼센트() {
        when(scope.applies(LegalScopeKey.OVERTIME_PREMIUM, ENTER, DAY)).thenReturn(false);
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(ledger(100L, "OVERTIME_MIN", null, 60L,
                "FILE")));

        service.calculate(user, 1L);

        // legal-fixtures night_overtime_4: 4명 사업장 60분 → 12000원
        assertThat(amount(saved(), "OT_PAY")).isEqualTo(12_000L);
    }

    @Test
    void 가산율_legal_rate가_없으면_가산수당은_계산하지_않고_경고() {
        when(legalRates.getEffective(LegalRateItem.NIGHT_PREMIUM_RATE, DAY))
                .thenThrow(mock(LegalRateException.class));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(ledger(100L, "OVERTIME_MIN", null, 60L,
                "FILE")));

        service.calculate(user, 1L);

        PayCalcEngine.Result r = saved();
        assertThat(r.lines()).extracting(PayCalcEngine.Line::code).doesNotContain("OT_PAY");
        assertThat(r.warnings()).anyMatch(w -> "OT_PAY".equals(w.itemCode()) && w.code().equals("RATE_MISSING"));
    }

    @Test
    void 휴직_고지에_포함된_정산은_전기하되_다시_공제하지_않는다() {
        when(store.insuranceLeaves(ENTER, MONTH)).thenReturn(List.of(
                new LeaveSettlement.Leave(10L, 5L, "NATIONAL_PENSION", MONTH.atDay(1), null, false, null)));
        when(notices.byEmployee(ENTER, MONTH)).thenReturn(Map.of(10L, Map.of("HEALTH", new long[]{410, 0})));
        var payment = new InsuranceAdjustment.Payment(MONTH, 110, true);
        var source = new InsuranceAdjustment(1, 10L, "ANNUAL", "HEALTH", "EMPLOYEE", 110, List.of(payment), 0, 0);
        when(store.adjustments(ENTER, MONTH)).thenReturn(List.of(source));

        service.calculate(user, 1L);

        verify(store).insertAdjustments(ENTER, 1L, List.of(new InsuranceAdjustment.Posting(source, payment)));
        verify(store).insertInsurances(eq(ENTER), eq(1L), org.mockito.ArgumentMatchers.argThat(rows ->
                rows.stream().anyMatch(row -> row.insurance().equals("HEALTH") && row.employeeAmount() == 410)));
    }

    @Test
    void 무급_휴직_기간은_달력_일수_일할에서_뺀다() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        // 11월 21일부터 휴직(복귀 예정 12월) → 11월 지급 20일 / 30일
        when(appointments.leavePeriods(eq(ENTER), any(), any())).thenReturn(List.of(new LeavePeriodView(10L, 5L,
                LocalDate.of(2026, 11, 21), LocalDate.of(2027, 2, 28), null, null, "개인 사유", "PERSONAL")));

        service.calculate(user, 1L);

        // 2,508,000 × 20 / 30 = 1,672,000
        PayCalcEngine.Result result = saved();
        assertThat(amount(result, "BASE")).isEqualTo(1_672_000L);
        assertThat(result.warnings()).anyMatch(w -> w.code().equals("LEAVE_PAY_UNKNOWN"));
    }

    @Test
    void 육아휴직_처리방식으로_월전체_무급을_표시하고_겹친_날은_한번만_뺀다() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        when(store.parentalLeaveCodes(ENTER)).thenReturn(List.of("CUSTOM"));
        when(appointments.leavePeriods(eq(ENTER), any(), any())).thenReturn(List.of(
                new LeavePeriodView(10L, 5L, LocalDate.of(2026, 10, 29), null, LocalDate.of(2026, 11, 15),
                        null, null, "CUSTOM"),
                new LeavePeriodView(10L, 6L, LocalDate.of(2026, 11, 15), null, null, null, null, "CUSTOM")));
        service.calculate(user, 1L);
        PayCalcEngine.Result result = saved();
        assertThat(amount(result, "BASE")).isZero();
        assertThat(result.warnings()).anyMatch(w -> w.code().equals("UNPAID_LEAVE_MONTH") && w.note());
    }

    @Test
    void 연봉은_12로_나눠_원_미만_절사() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        when(empInfo.wages(ENTER, 10L)).thenReturn(List.of(new PayEmpInfoStore.Wage(1L, 10L, "ANNUAL", 30_000_005L,
                LocalDate.of(2020, 1, 1), null, null, null)));

        service.calculate(user, 1L);

        assertThat(amount(saved(), "BASE")).isEqualTo(2_500_000L);
    }

    @Test
    void 확정_뒤에는_다시_계산을_거부한다() {
        run("CONFIRMED");

        assertThatThrownBy(() -> service.calculate(user, 1L)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("다시 계산할 수 없어요");
        verify(store, never()).deleteRun(anyString(), anyLong());
    }

    @Test
    void 계산_단계에서는_다시_계산할_수_있다() {
        run("CALCULATED");
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());

        service.calculate(user, 1L);

        verify(store, times(1)).deleteRun(ENTER, 1L);
    }

    @Test
    void 다른_법인_차수는_404() {
        when(runs.find(ENTER, 99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.calculate(user, 99L)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("찾을 수 없어요");
    }

    @Test
    void 상여와_기타_차수는_월_보험료를_저장하기_전에_거부한다() {
        for (String kind : List.of("BONUS", "OTHER")) {
            Run run = new Run(2L, MONTH, 2, kind, kind, DAY, "INTERNAL", "INPUT", null, DAY.atStartOfDay());
            when(runs.find(ENTER, 2L)).thenReturn(Optional.of(run));
            when(runs.lock(ENTER, 2L)).thenReturn(Optional.of(run));
            assertThatThrownBy(() -> service.calculate(user, 2L)).isInstanceOf(PayrollInputException.class)
                    .hasMessageContaining("상여·기타");
        }
        verify(store, never()).insertInsurances(anyString(), anyLong(), any());
    }

    @Test
    void recalculationReplacesRecoveryWithoutRepeatingTheCharge() {
        var debt = new DeductionCarry.Debt(10, 9, "1", DAY.minusMonths(1), "A", "일반", 101, 0, 2, 50);
        when(store.debts(ENTER, MONTH)).thenReturn(List.of(debt));
        when(items.list(ENTER)).thenReturn(List.of(item("BASE", "WAGE", null, true, true),
                new PayItemStore.Row(2, "A", "일반", "DEDUCT", "TAXABLE", null,
                        false, false, false, true, DAY, null)));
        service.calculate(user, 1);
        run("CALCULATED");
        service.calculate(user, 1);
        var order = inOrder(store);
        for (int i = 0; i < 2; i++) {
            order.verify(store).deleteRun(ENTER, 1);
            order.verify(store).recover(ENTER, 1, new DeductionCarry.Movement(debt, 0, 50, 1));
            order.verify(store).insertDeductions(eq(ENTER), eq(1L), org.mockito.ArgumentMatchers.argThat(rows ->
                    rows.size() == 1 && rows.get(0).itemCode().equals("A") && rows.get(0).amount() == 50));
        }
    }

    @Test
    void deferUsesSessionCompanyAndCurrentVersionOnly() {
        run("CALCULATED");
        when(store.results(ENTER, 1L)).thenReturn(List.of(new PayCalcStore.ResultRow(10, 80, 80, 0, 0, 2,
                "hr", LocalDateTime.now(), 10L, 5L, "세금")));
        when(store.deductions(ENTER, 1L)).thenReturn(List.of(
                new PayCalcStore.DeductRow(10, "A", "일반", 90, "근거", List.of())));
        when(items.list(ENTER)).thenReturn(List.of(new PayItemStore.Row(1, "A", "일반", "DEDUCT", "TAXABLE",
                null, false, false, false, true, DAY, null)));
        assertThatThrownBy(() -> service.defer(user, 1, 11, 2)).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.defer(user, 1, 10, 1)).hasMessageContaining("바뀌었어요");
        when(user.enterCd()).thenReturn("OTHER");
        assertThatThrownBy(() -> service.defer(user, 1, 10, 2)).hasMessageContaining("차수를 찾을 수 없어요");
        verify(store, never()).defer(anyString(), anyLong(), anyLong(), any(), any());
        when(user.enterCd()).thenReturn(ENTER);
        service.defer(user, 1, 10, 2);
        verify(store).defer(ENTER, 1, 10, DAY, new DeductionCarry.Reduction("A", 25, 1));
        run("CONFIRMED");
        assertThatThrownBy(() -> service.defer(user, 1, 10, 2)).hasMessageContaining("확정 전");
    }

    private void run(String stage) {
        run(stage, MONTH, LocalDate.of(2026, 12, 10));
    }

    private void run(String stage, YearMonth month, LocalDate payDate) {
        Run run = new Run(1L, month, 1, "REGULAR", "정기", payDate, "INTERNAL", stage, null,
                LocalDateTime.of(2026, 11, 30, 9, 0));
        when(runs.find(ENTER, 1L)).thenReturn(Optional.of(run));
        when(runs.lock(ENTER, 1L)).thenReturn(Optional.of(run));
    }

    private void family(int familyCount, int children) {
        when(empInfo.taxFamilies(ENTER, null)).thenReturn(List.of(new PayEmpInfoStore.TaxFamily(1L, 10L, familyCount,
                children, null, LocalDate.of(2020, 1, 1), null)));
    }

    private IncomeTaxCalculator.Tax savedTax() {
        ArgumentCaptor<IncomeTaxCalculator.Tax> c = ArgumentCaptor.forClass(IncomeTaxCalculator.Tax.class);
        verify(store).insert(eq(ENTER), eq(1L), any(), any(), c.capture(), anyLong(), anyString());
        return c.getValue();
    }

    private void rate(LegalRateItem item, String value) {
        when(legalRates.getEffective(eq(item), any())).thenReturn(new LegalRateRow(item.name(), LocalDate.of(2018, 3, 20),
                null, new BigDecimal(value), "PERCENT", "근로기준법 제56조", null));
    }

    private static PayItemStore.Row item(String code, String method, String premium, boolean ordinary,
            boolean prorate) {
        return new PayItemStore.Row(1L, code, code, "PAY", "TAXABLE", null, false, ordinary, false, true,
                LocalDate.of(2020, 1, 1), null, method, null, premium, prorate);
    }

    private static PayrollInputStore.Row ledger(long id, String code, Long amount, Long quantity, String source) {
        return new PayrollInputStore.Row(id, 10L, "202611", code, amount, quantity, quantity == null ? null : "MINUTE",
                source, "ref-" + id, null, "ACTIVE", "hr", LocalDateTime.of(2026, 11, 30, 9, 0), null, null, null);
    }

    @Test
    void 법령_기준값이_없으면_회사_임시_기준값으로_계산하고_확인_사항을_남긴다() throws Exception {
        var social = SocialInsuranceFixtureTest.seedRates();
        when(legalRates.findEffective(anyString(), any())).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            LocalDate day = inv.getArgument(1);
            Optional<BigDecimal> v = IncomeTaxFixtureTest.rate(key, day);
            if (v.isEmpty() && !key.equals("HEALTH_PREMIUM_TRUNC_UNIT")) {
                v = SocialInsuranceFixtureTest.lookup(social, day).apply(key);
            }
            return v.map(x -> new LegalRateRow(key, LocalDate.of(2024, 1, 1), null, x, "WON", "시드", null));
        });
        when(empInfo.insurances(ENTER, null)).thenReturn(List.of(new PayEmpInfoStore.Insurance(1L, 10L, "HEALTH", "ACQUIRED",
                2_508_000L, LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 1), null, "테스트")));
        RateOverrideStore overrides = mock(RateOverrideStore.class);
        when(overrides.effective(ENTER, "HEALTH_PREMIUM_TRUNC_UNIT", DAY)).thenReturn(Optional.of(BigDecimal.TEN));
        service.setRateOverrides(overrides);

        service.calculate(user, 1L);

        assertThat(saved().warnings()).anyMatch(w -> w.code().equals("RATE_OVERRIDE_USED") && w.note());
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<PayCalcStore.InsuranceRow>> rows = ArgumentCaptor.forClass(List.class);
        verify(store).insertInsurances(eq(ENTER), eq(1L), rows.capture());
        assertThat(rows.getValue()).extracting(PayCalcStore.InsuranceRow::insurance).contains("HEALTH");
        // 법령 값이 있는 키는 회사 값을 찾지도 않는다
        verify(overrides, never()).effective(ENTER, "HEALTH_EMPLOYEE_RATE", DAY);
    }

    private PayCalcEngine.Result saved() {
        ArgumentCaptor<PayCalcEngine.Result> c = ArgumentCaptor.forClass(PayCalcEngine.Result.class);
        verify(store).insert(eq(ENTER), eq(1L), c.capture(), any(), any(), anyLong(), anyString());
        return c.getValue();
    }

    private static long amount(PayCalcEngine.Result r, String code) {
        return new ArrayList<>(r.lines()).stream().filter(l -> l.code().equals(code)).findFirst().orElseThrow()
                .amount();
    }

    @Test
    void 소급_두달의_연간_잔여한도를_순서대로_배분하고_재반영해도_중복하지_않는다() {
        family(11, 0);
        var retro = mock(PayRetroStore.class);
        var preview = new PayRetroService(runs, store, service, retro, items, null, inputs, null);
        var start = MONTH.minusMonths(2);
        var req = new PayRetroService.Request(start.atDay(1), MONTH.minusMonths(1),
                List.of(new PayRetroService.EmpWage(10L, "MONTHLY", 600_000L)), "인상");
        when(retro.setting(ENTER)).thenReturn(Optional.of(new PayRetroStore.Setting("RT", "RN")));
        when(retro.prior(eq(ENTER), eq(10L), anyString(), eq(1L)))
                .thenReturn(new PayRetroStore.Prior(Map.of(), 0, 0));
        when(items.list(ENTER)).thenReturn(List.of(
                new PayItemStore.Row(1, "A", "수당", "PAY", "NONTAX", "K", false, false, false, true,
                        start.atDay(1), null, "WAGE", null, null, false),
                item("BASE", "INPUT", null, false, false),
                item("RT", "INPUT", null, false, false), item("RN", "INPUT", null, false, false)));
        // 한도 배분 검증용 가상 종류와 기준값
        when(items.nontaxKind("K")).thenReturn(Optional.of(
                new PayItemStore.NontaxKind("K", "수당", "테스트", "LIMIT", "YEAR")));
        when(legalRates.getEffective(eq("LIMIT"), any())).thenReturn(new LegalRateRow("LIMIT", start.atDay(1),
                null, BigDecimal.valueOf(1_000_000), "WON", "테스트", null));
        var originals = new java.util.ArrayList<Run>();
        var jan = YearMonth.of(2026, 1);
        var dec = YearMonth.of(2026, 12);
        for (long id : List.of(2L, 3L)) {
            var month = start.plusMonths(id - 2);
            originals.add(new Run(id, month, 1, "REGULAR", "정기", month.atEndOfMonth(), "INTERNAL", "PAID",
                    null, month.atDay(1).atStartOfDay()));
            var targets = runs.targets(ENTER, 1L);
            when(runs.targets(ENTER, id)).thenReturn(targets);
            // 과세 기본급을 간이세액표 범위에 둔다(payroll-income-tax.csv 가족 11명 사례).
            when(inputs.list(ENTER, month, null, false)).thenReturn(List.of(
                    ledger(id, "BASE", 3_140_000L, null, "MANUAL")));
            when(store.items(ENTER, id)).thenReturn(List.of(
                    new PayCalcStore.ItemRow(10L, "BASE", "기본급", 1, 3_140_000, null, 3_140_000, 0, null, null),
                    new PayCalcStore.ItemRow(10L, "A", "수당", 0, 300_000, null, 0, 300_000, "K", null)));
            when(store.results(ENTER, id)).thenReturn(List.of(new PayCalcStore.ResultRow(
                    10L, 3_440_000, 3_140_000, 300_000, 0, 1, "hr", month.atEndOfMonth().atStartOfDay(),
                    3_200L, 320L, "테스트")));
            when(store.usedNontax(ENTER, 10L, "K", id, jan, dec)).thenReturn(300_000L);
        }
        when(runs.list(ENTER, start, req.toMonth())).thenReturn(originals);
        var first = preview.preview(user, 1L, req);
        assertThat(first.blockers()).isEmpty();
        assertThat(first.rows()).extracting(PayRetroService.EmpMonth::nontaxDiff).containsExactly(300_000L, 100_000L);
        assertThat(first.rows()).extracting(PayRetroService.EmpMonth::taxableDiff).containsExactly(0L, 200_000L);

        assertThat(first.rows().get(1).incomeTaxDiff()).isPositive();
        when(retro.activeNontax(ENTER, 1L)).thenReturn(List.of(
                new PayRetroStore.ActiveNontax(2L, 10L, "K", 300_000L),
                new PayRetroStore.ActiveNontax(3L, 10L, "K", 100_000L)));
        when(store.usedNontax(ENTER, 10L, "K", 2L, jan, dec)).thenReturn(400_000L);
        when(store.usedNontax(ENTER, 10L, "K", 3L, jan, dec)).thenReturn(600_000L);
        assertThat(preview.preview(user, 1L, req)).isEqualTo(first);
    }

    @Test
    void 소급_재산정은_임금만_바꿔_다시_계산하고_저장하지_않는다() {
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        family(11, 0);
        run("CONFIRMED");
        Run confirmed = runs.find(ENTER, 1L).orElseThrow();

        var sims = service.simulate(user, confirmed, Map.of(10L, new PayEmpInfoStore.Wage(0L, 10L, "MONTHLY",
                3_140_000L, MONTH.atDay(1), null, null, null)), Map.of());

        // legal-fixtures payroll-income-tax.csv: 월 3,140,000원 가족 11명 → 소득세 3,200원·지방소득세 320원(2026-03-01 판)
        assertThat(amount(sims.get(10L).result(), "BASE")).isEqualTo(3_140_000L);
        assertThat(sims.get(10L).tax().incomeTax()).isEqualTo(3_200L);
        assertThat(sims.get(10L).tax().localTax()).isEqualTo(320L);
        verify(store, never()).deleteRun(anyString(), anyLong());
        verify(store, never()).insert(anyString(), anyLong(), any(), any(), any(), anyLong(), anyString());
    }

    @Test
    void 반영_후_비과세_소급분이_제외되면_지급_계산도_막는다() {
        var versions = List.of(item("RETRO_N", "INPUT", null, false, false));
        when(items.list(ENTER)).thenReturn(versions);
        PayRetroStore retro = mock(PayRetroStore.class);
        service.setRetroStore(retro);
        when(retro.forRun(ENTER, 1L)).thenReturn(Map.of(10L, new PayRetroStore.RunRetro(0, 20_000L, 0, 0)));
        when(retro.setting(ENTER)).thenReturn(Optional.of(new PayRetroStore.Setting("RETRO_T", "RETRO_N")));
        var rule = new PayItemRules.Rule(PayItemRules.Kind.OMIT, null, 10L, null, DAY, DAY, "제외");
        var entry = new PayItemRules.Entry(1L, 1L, rule, null, "hr", null, null, null);
        when(itemRules.prepare(ENTER, DAY, versions)).thenReturn(Map.of("RETRO_N",
                List.of(new PayItemRules.Match(entry, java.util.Set.of(10L)))));
        assertThatThrownBy(() -> service.calculate(user, 1L)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("RETRO_N").hasMessageContaining("사원 예외");
    }

    @Test
    void 소급분은_이달_과세_기준에서_빼고_귀속월별_세액_차액을_더하며_비과세_소급분은_비과세로_둔다() {
        when(items.list(ENTER)).thenReturn(List.of(item("BASE", "WAGE", null, true, true),
                item("RETRO_T", "INPUT", null, false, false), item("RETRO_N", "INPUT", null, false, false)));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of());
        service.calculate(user, 1L);
        IncomeTaxCalculator.Tax plain = savedTax();

        org.mockito.Mockito.clearInvocations(store);
        PayRetroStore retro = mock(PayRetroStore.class);
        service.setRetroStore(retro);
        when(retro.forRun(ENTER, 1L)).thenReturn(Map.of(10L, new PayRetroStore.RunRetro(100_000L, 20_000L, 5_000L, 500L)));
        when(retro.setting(ENTER)).thenReturn(Optional.of(new PayRetroStore.Setting("RETRO_T", "RETRO_N")));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(201L, "RETRO_T", 100_000L, null, "RETRO"), ledger(202L, "RETRO_N", 20_000L, null, "RETRO")));
        service.calculate(user, 1L);

        PayCalcEngine.Result r = saved();
        assertThat(r.gross()).isEqualTo(2_508_000L + 120_000L);
        assertThat(r.nontax()).isEqualTo(20_000L);
        assertThat(r.taxable()).isEqualTo(2_508_000L + 100_000L);
        IncomeTaxCalculator.Tax tax = savedTax();
        assertThat(tax.incomeTax()).isEqualTo(plain.incomeTax() + 5_000L);
        assertThat(tax.localTax()).isEqualTo(plain.localTax() + 500L);
    }

    @Test
    void 이전달_퇴직자는_퇴직시_임금으로_연차수당만_지급한다() {
        LocalDate retire = MONTH.atDay(1).minusDays(1);
        LocalDate hire = LocalDate.of(2020, 1, 1);
        when(runs.targets(ENTER, 1L)).thenReturn(List.of(new Target(10L, hire, retire, false, false, false)));
        when(empInfo.wages(ENTER, 10L)).thenReturn(List.of(new PayEmpInfoStore.Wage(1L, 10L, "MONTHLY",
                2_508_000L, hire, retire, null, null)));
        when(settings.value(ENTER, EnterSettingKey.PAY_ANNUAL_LEAVE_DAILY_WAGE, DAY)).thenReturn(1);
        when(settings.value(ENTER, EnterSettingKey.PAY_DAILY_STD_MINUTES, DAY)).thenReturn(480);
        when(items.list(ENTER)).thenReturn(List.of(item("BASE", "WAGE", null, true, true),
                item("BONUS_X", "INPUT", null, false, false),
                item("LEAVE", "PREMIUM", "ANNUAL_LEAVE_UNUSED_DAY", false, false)));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(100L, "ANNUAL_LEAVE_UNUSED_DAY", null, 1L, "ATTENDANCE"),
                ledger(101L, "BONUS_X", 30000L, null, "MANUAL")));

        service.calculate(user, 1L);

        var result = saved();
        assertThat(result.lines()).extracting(PayCalcEngine.Line::code).containsExactly("LEAVE");
        assertThat(result.gross()).isEqualTo(96_000L);
    }

    @Test
    void 퇴직월_산입_임금만_전달하고_연차수당을_계산한다() {
        when(runs.targets(ENTER, 1L)).thenReturn(List.of(new Target(10L, LocalDate.of(2020, 1, 1), DAY,
                false, false, false)));
        when(settings.value(ENTER, EnterSettingKey.PAY_ANNUAL_LEAVE_DAILY_WAGE, DAY)).thenReturn(2);
        when(settings.value(ENTER, EnterSettingKey.PAY_DAILY_STD_MINUTES, DAY)).thenReturn(480);
        when(items.list(ENTER)).thenReturn(List.of(
                new PayItemStore.Row(1L, "BASE", "BASE", "PAY", "TAXABLE", null, false, true, true, true,
                        LocalDate.of(2020, 1, 1), null, "WAGE", null, null, true),
                item("BONUS_X", "INPUT", null, false, false),
                item("LEAVE", "PREMIUM", "ANNUAL_LEAVE_UNUSED_DAY", false, false)));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(100L, "ANNUAL_LEAVE_UNUSED_DAY", null, 1L, "ATTENDANCE"),
                ledger(101L, "BONUS_X", 30000L, null, "MANUAL")));
        when(averages.propose(ENTER, 10L, DAY.plusDays(1))).thenReturn(
                new AverageWageService.Proposal(null, List.of(), List.of(), List.of(), List.of()));
        var average = mock(AverageWageCalculator.Result.class);
        when(average.averageDaily()).thenReturn(BigDecimal.valueOf(120000));
        var current = ArgumentCaptor.forClass(PayCalcStore.WageResultRow.class);
        when(averages.calculate(eq(ENTER), eq(10L), any(), current.capture())).thenReturn(average);

        service.calculate(user, 1L);

        assertThat(current.getValue().wage()).isEqualTo(2_508_000L);
        assertThat(amount(saved(), "LEAVE")).isEqualTo(120000L);
    }

    private void midMonthRetirement() {
        LocalDate end = MONTH.atDay(15);
        LocalDate occ = end.plusDays(1);
        when(runs.targets(ENTER, 1L)).thenReturn(List.of(new Target(10L, LocalDate.of(2020, 1, 1), end,
                false, false, false)));
        when(settings.value(ENTER, EnterSettingKey.PAY_ANNUAL_LEAVE_DAILY_WAGE, DAY)).thenReturn(2);
        when(settings.value(ENTER, EnterSettingKey.PAY_DAILY_STD_MINUTES, DAY)).thenReturn(480);
        when(items.list(ENTER)).thenReturn(List.of(item("BASE", "WAGE", null, true, true),
                item("LEAVE", "PREMIUM", "ANNUAL_LEAVE_UNUSED_DAY", false, false)));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(100L, "ANNUAL_LEAVE_UNUSED_DAY", null, 1L, "ATTENDANCE")));
        var period = new AverageWageCalculator.Period(occ, occ.minusMonths(3), end, false);
        when(averages.propose(ENTER, 10L, occ)).thenReturn(
                new AverageWageService.Proposal(period, List.of(), List.of(), List.of(), List.of()));
        when(store.leavePayments(ENTER, 10L, occ.minusYears(1), end)).thenReturn(
                List.of(new PayCalcStore.LeavePayment(9L, occ.minusMonths(6), 368000L)));
    }

    @Test
    void 월중퇴직_직접입력한_기간임금과_과거_소멸수당을_전달한다() {
        midMonthRetirement();
        var input = new PayCalcService.AverageInput(List.of(
                new PayCalcService.ManualWage(LocalDate.of(2026, 8, 16), MONTH.atDay(15), 11040000L)),
                Map.of(9L, false));
        when(averages.calculate(eq(ENTER), eq(10L), any(), any())).thenAnswer(inv -> {
            AverageWageService.Request req = inv.getArgument(2);
            return AverageWageCalculator.calculate(new AverageWageCalculator.Input(req.occurrenceDate(),
                    LocalDate.of(2020, 1, 1), 3, req.manualWages(), req.bonuses(), req.leavePays(),
                    req.exclusions(), null));
        });
        service.calculate(user, 1L, Map.of(10L, input));
        assertThat(amount(saved(), "LEAVE")).isEqualTo(121000L);
    }

    @Test
    void 과거_연차수당_발생사유가_미확인이면_보류한다() {
        midMonthRetirement();
        service.calculate(user, 1L);
        assertThat(saved().warnings()).anyMatch(w -> w.message().contains("차수 9"));
        verify(averages, never()).calculate(anyString(), anyLong(), any(), any());
    }

    @Test
    void 지난달_퇴직자는_같은_항목의_신청서_정산만_환수한다() {
        when(runs.targets(ENTER, 1L)).thenReturn(List.of(new Target(10L, LocalDate.of(2020, 1, 1),
                MONTH.atDay(1).minusDays(1), false, false, false)));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                ledger(101L, "BONUS_X", -30_000L, null, "REQUEST"),
                ledger(102L, "BONUS_X", 50_000L, null, "MANUAL"),
                ledger(103L, "BONUS_X", 10_000L, null, "REQUEST")));
        service.calculate(user, 1L);
        var result = saved();
        assertThat(result.gross()).isEqualTo(-30_000L);
        assertThat(result.lines()).singleElement().satisfies(line -> {
            assertThat(line.code()).isEqualTo("BONUS_X");
            assertThat(line.inputIds()).containsExactly(101L);
        });
    }

    @Test
    void 지난달_퇴직자에게_양식_승인액을_지급하고_수기_입력은_제외한다() {
        when(runs.targets(ENTER, 1L)).thenReturn(List.of(new Target(10L, LocalDate.of(2020, 1, 1),
                MONTH.atDay(1).minusDays(1), false, false, false)));
        when(inputs.list(ENTER, MONTH, null, false)).thenReturn(List.of(
                new PayrollInputStore.Row(101L, 10L, "202611", "BONUS_X", 30_000L, null, null,
                        "REQUEST", "FORM:42", null, "ACTIVE", "hr", LocalDateTime.of(2026, 11, 1, 9, 0),
                        null, null, null),
                ledger(102L, "BONUS_X", 50_000L, null, "MANUAL")));
        service.calculate(user, 1L);
        var result = saved();
        assertThat(result.gross()).isEqualTo(30_000L);
        assertThat(result.lines()).singleElement().satisfies(line ->
                assertThat(line.inputIds()).containsExactly(101L));
    }
}
