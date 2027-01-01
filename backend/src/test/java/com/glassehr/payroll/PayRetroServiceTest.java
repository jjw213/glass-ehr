package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.payroll.PayCalcStore.ItemRow;
import com.glassehr.payroll.PayCalcStore.ResultRow;
import com.glassehr.payroll.PayRetroService.EmpWage;
import com.glassehr.payroll.PayRetroService.Request;
import com.glassehr.payroll.PayRunStore.Run;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 임금 인상 소급(#511, 설계 10장·DECISIONS #510): 확정본만 재산정, 차액 = 재산정 − (기지급 + 이미 지급한 소급분),
 * 귀속월별 세액 차액, 외부 결과 달은 수기 안내, 귀속연도가 다르면 409, 수기 소급 조정·다른 차수 반영과 중복 차단,
 * 같은 건 재반영은 교체, 취소는 이 건 행만. 세액 숫자는 모의 계산 결과의 차이만 본다(법정 세액표 값 아님).
 */
class PayRetroServiceTest {

    private static final String ENTER = "C001";
    private static final LocalDate RAISE = LocalDate.of(2026, 9, 1);

    private final WorkPeriodGuard guard = mock(WorkPeriodGuard.class);
    private PayRunStore runs;
    private PayCalcStore results;
    private PayCalcService calc;
    private PayRetroStore store;
    private PayrollInputWriter writer;
    private PayrollInputStore inputs;
    private PayRetroService service;
    private PayItemStore payItems;
    private AuthUser user;
    private final Run target = run(9L, YearMonth.of(2026, 11), "REGULAR", "INTERNAL", "INPUT");
    private final Run sep = run(1L, YearMonth.of(2026, 9), "REGULAR", "INTERNAL", "PAID");
    private final Run oct = run(2L, YearMonth.of(2026, 10), "REGULAR", "INTERNAL", "CONFIRMED");

    @BeforeEach
    void setUp() {
        runs = mock(PayRunStore.class);
        results = mock(PayCalcStore.class);
        calc = mock(PayCalcService.class);
        store = mock(PayRetroStore.class);
        writer = mock(PayrollInputWriter.class);
        inputs = mock(PayrollInputStore.class);
        payItems = mock(PayItemStore.class);
        when(payItems.list(ENTER)).thenReturn(List.of(
                new PayItemStore.Row(1L, "RETRO_T", "과세", "PAY", "TAXABLE", null, true, false, false, true, RAISE, null),
                new PayItemStore.Row(2L, "RETRO_N", "비과세", "PAY", "TAXABLE", null, true, false, false, true, RAISE, null)));
        when(calc.itemDecisions(eq(ENTER), eq(target.payMonth().atEndOfMonth()), anyList()))
                .thenReturn(empId -> Map.of());
        service = new PayRetroService(runs, results, calc, store, payItems, writer, inputs,
                new PayRunService(runs, null, guard, null, null, null, inputs, null));
        user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("hr");
        when(runs.find(ENTER, 9L)).thenReturn(Optional.of(target));
        when(runs.lock(ENTER, 9L)).thenReturn(Optional.of(target));
        when(runs.targets(ENTER, 9L)).thenReturn(List.of(new PayRunStore.Target(10L, RAISE, null, false, false, false)));
        when(store.lockSetting(ENTER)).thenReturn(Optional.of(new PayRetroStore.Setting("RETRO_T", "RETRO_N")));
        when(store.setting(ENTER)).thenReturn(Optional.of(new PayRetroStore.Setting("RETRO_T", "RETRO_N")));
        when(store.prior(eq(ENTER), anyLong(), anyString(), anyLong()))
                .thenReturn(new PayRetroStore.Prior(Map.of(), 0, 0));
        when(store.manualConflicts(eq(ENTER), anyLong(), anyString(), anyList())).thenReturn(List.of());
        when(store.openRunsWith(eq(ENTER), anyLong(), anyString(), anyLong())).thenReturn(List.of());
        when(store.insertBatch(eq(ENTER), eq(9L), any(), any(), anyString(), anyString())).thenReturn(77L);
        when(store.lockBatch(ENTER, 77L)).thenReturn(Optional.of(batch("APPLIED")));
        when(runs.list(eq(ENTER), any(), any())).thenReturn(List.of(sep, oct));
        // 확정본: 기본급 3,000,000 · 식대 200,000(비과세 한도 200,000 다 씀), 소득세 50,000·지방 5,000
        for (Run r : List.of(sep, oct)) {
            when(results.items(ENTER, r.runId())).thenReturn(List.of(
                    new ItemRow(10L, "BASE", "기본급", 0, 3_000_000L, null, 3_000_000L, 0, null, null),
                    new ItemRow(10L, "MEAL", "식대", 1, 200_000L, null, 0, 200_000L, "MEAL", null)));
            when(results.results(ENTER, r.runId())).thenReturn(List.of(new ResultRow(10L, 3_200_000L, 3_000_000L,
                    200_000L, 0, 1L, "hr", LocalDateTime.of(2026, 10, 25, 9, 0), 50_000L, 5_000L, "간이세액표")));
            // 재산정: 기본급 3,300,000 → 통상임금 연동 수당 없음, 식대는 한도 그대로(비과세 차액 0), 소득세 62,000·지방 6,200
            when(calc.simulate(eq(user), eq(r), any(), any())).thenReturn(Map.of(10L, new PayCalcService.Sim(
                    new PayCalcEngine.Result(10L, List.of(line("BASE", 3_300_000L, 3_300_000L, 0),
                            line("MEAL", 200_000L, 0, 200_000L)), List.of(), 3_500_000L, 3_300_000L, 200_000L),
                    new IncomeTaxCalculator.Tax(62_000L, 6_200L, "간이세액표"))));
        }
    }

    @Test
    void 수당_재산정_실패는_합계가_양수여도_차액에서_빼고_반영을_막는다() {
        var paid = new java.util.ArrayList<>(results.items(ENTER, sep.runId()));
        paid.add(new ItemRow(10L, "LEAVE", "연차수당", 2, 100_000L, null, 100_000L, 0, null, null));
        when(results.items(ENTER, sep.runId())).thenReturn(paid);
        var failure = new PayCalcEngine.Warning("LEAVE", "AVERAGE_WAGE_UNAVAILABLE", "평균임금 계산 실패");
        when(calc.simulate(eq(user), eq(sep), any(), any())).thenReturn(Map.of(10L, new PayCalcService.Sim(
                new PayCalcEngine.Result(10L, List.of(line("BASE", 3_300_000L, 3_300_000L, 0),
                        line("MEAL", 200_000L, 0, 200_000L)), List.of(failure), 3_500_000L, 3_300_000L, 200_000L),
                new IncomeTaxCalculator.Tax(62_000L, 6_200L, "간이세액표"))));
        var req = request(oct.payMonth());
        var preview = service.preview(user, 9L, req);
        assertThat(preview.rows()).extracting(PayRetroService.EmpMonth::origMonth).containsExactly("202610");
        assertThat(preview.blockers()).singleElement().asString().contains("2026-09", "사원 10", "LEAVE", "평균임금");
        assertThatThrownBy(() -> service.apply(user, 9L, req)).hasMessageContaining("재산정 실패");
        verify(store, never()).insertBatch(any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 지급월_제외와_사원_금액_예외는_원장_기록_전에_막는다() {
        var req = request(oct.payMonth());
        for (var decision : List.of(new PayItemRules.Decision(null, "포함 조건 미충족"),
                new PayItemRules.Decision(100L, "사원 예외 금액 지정"))) {
            when(calc.itemDecisions(eq(ENTER), eq(target.payMonth().atEndOfMonth()), anyList()))
                    .thenReturn(empId -> empId == 10L ? Map.of("RETRO_T", decision) : Map.of());
            assertThat(service.preview(user, 9L, req).blockers()).singleElement().asString()
                    .contains("2026-11", "사원 10", "RETRO_T", decision.basis());
            assertThatThrownBy(() -> service.apply(user, 9L, req)).hasMessageContaining(decision.basis());
        }
        verify(store, never()).insertBatch(any(), anyLong(), any(), any(), any(), any());
        verify(writer, never()).putPayItem(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 반영_중인_내역이_있으면_항목_변경만_막는다() {
        when(store.hasActiveLines(ENTER)).thenReturn(true);
        var changed = new PayRetroService.SettingView("RETRO_N", "RETRO_T");
        assertThatThrownBy(() -> service.saveSetting(user, changed))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("반영 중인 소급");
        verify(store, never()).saveSetting(any(), any(), any());
        var same = new PayRetroService.SettingView("RETRO_T", "RETRO_N");
        assertThat(service.saveSetting(user, same)).isEqualTo(same);
        when(store.hasActiveLines(ENTER)).thenReturn(false);
        assertThat(service.saveSetting(user, changed)).isEqualTo(changed);
    }

    @Test
    void 지급_대상에서_빠졌거나_다른_정산으로_포함된_과거_퇴직자는_반영을_막는다() {
        var req = request(YearMonth.of(2026, 9));
        when(runs.targets(ENTER, 9L)).thenReturn(List.of());
        assertThat(service.preview(user, 9L, req).blockers()).anyMatch(b -> b.contains("지급 차수 대상자"));
        assertThatThrownBy(() -> service.apply(user, 9L, req)).hasMessageContaining("지급 차수 대상자");
        LocalDate first = target.payMonth().atDay(1);
        when(runs.targets(ENTER, 9L)).thenReturn(List.of(
                new PayRunStore.Target(10L, RAISE, first.minusDays(1), false, false, false)));
        assertThatThrownBy(() -> service.apply(user, 9L, req)).hasMessageContaining("퇴직");
        verify(store, never()).insertBatch(any(), anyLong(), any(), any(), any(), any());
        verify(writer, never()).putPayItem(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
        when(runs.targets(ENTER, 9L)).thenReturn(List.of(
                new PayRunStore.Target(10L, RAISE, first, false, true, false)));
        assertThat(service.preview(user, 9L, req).blockers()).isEmpty();
    }

    @Test
    void 소급분_항목_후보는_지급_원장금액_항목만_코드별_하나() {
        java.time.LocalDate d = java.time.LocalDate.of(2026, 1, 1);
        when(payItems.list(ENTER)).thenReturn(List.of(
                new PayItemStore.Row(1L, "RETRO_T", "소급분", "PAY", "TAXABLE", null, true, false, false, true, d, null),
                new PayItemStore.Row(2L, "RETRO_T", "소급분(과세)", "PAY", "TAXABLE", null, true, false, false, true,
                        d.plusMonths(6), null),
                new PayItemStore.Row(3L, "BASE", "기본급", "PAY", "TAXABLE", null, true, true, true, true, d, null,
                        "WAGE", null, null, true),
                new PayItemStore.Row(4L, "UNION", "조합비", "DEDUCT", "TAXABLE", null, false, false, false, true, d, null)));

        assertThat(service.settingItems(user)).extracting(PayRetroService.ItemOption::itemName)
                .containsExactly("소급분(과세)");
    }

    @Test
    void 확정본마다_항목별_차액과_귀속월_세액_차액을_구한다() {
        var p = service.preview(user, 9L, request(YearMonth.of(2026, 10)));

        assertThat(p.blockers()).isEmpty();
        assertThat(p.rows()).hasSize(2);
        var m = p.rows().get(0);
        assertThat(m.origMonth()).isEqualTo("202609");
        assertThat(m.items()).singleElement().satisfies(i -> {
            assertThat(i.itemCode()).isEqualTo("BASE");
            assertThat(i.paid()).isEqualTo(3_000_000L);
            assertThat(i.recalculated()).isEqualTo(3_300_000L);
            assertThat(i.diff()).isEqualTo(300_000L);
        });
        assertThat(m.taxableDiff()).isEqualTo(300_000L);
        assertThat(m.nontaxDiff()).isZero();
        assertThat(m.incomeTaxDiff()).isEqualTo(12_000L);
        assertThat(m.localTaxDiff()).isEqualTo(1_200L);
        assertThat(p.totalPay()).isEqualTo(600_000L);
        assertThat(p.totalIncomeTax()).isEqualTo(24_000L);
        // 확정본은 저장하지 않는 모의 계산으로만 다시 계산한다
        verify(results, never()).deleteRun(anyString(), anyLong());
    }

    @Test
    void 이미_지급한_같은_달_소급분은_기지급액에_넣는다() {
        when(store.prior(ENTER, 10L, "202609", 9L)).thenReturn(new PayRetroStore.Prior(
                Map.of("BASE", new long[] {100_000L, 100_000L, 0L}), 4_000L, 400L));

        var m = service.preview(user, 9L, request(YearMonth.of(2026, 9))).rows().get(0);

        assertThat(m.items().get(0).paid()).isEqualTo(3_100_000L);
        assertThat(m.items().get(0).diff()).isEqualTo(200_000L);
        assertThat(m.taxableDiff()).isEqualTo(200_000L);
        assertThat(m.incomeTaxDiff()).isEqualTo(8_000L);
        assertThat(m.localTaxDiff()).isEqualTo(800L);
    }

    @Test
    void 확정본에_비과세가_없던_항목은_재산정_종류를_기록한다() {
        var diffs = PayRetroService.diffs(List.of(new ItemRow(10L, "OT", "연장", 0, 0, null, 0, 0, null, null)),
                List.of(line("OT", 20, 0, 20)), new PayRetroStore.Prior(Map.of(), 0, 0),
                java.util.Set.of("RETRO_T", "RETRO_N"), Map.of("OT", "K"));
        assertThat(diffs).extracting(PayRetroService.ItemDiff::nontaxKind).containsExactly("K");
    }

    @Test
    void 비과세는_원래_귀속월_한도로_다시_판정한_차액을_쓴다() {
        // 식대 한도가 남아 있던 달: 재산정 후 비과세가 늘고 과세는 줄었다(엔진이 귀속월 한도로 나눈 결과)
        when(calc.simulate(eq(user), eq(sep), any(), any())).thenReturn(Map.of(10L, new PayCalcService.Sim(
                new PayCalcEngine.Result(10L, List.of(line("BASE", 3_300_000L, 3_300_000L, 0),
                        line("MEAL", 250_000L, 30_000L, 220_000L)), List.of(), 3_550_000L, 3_330_000L, 220_000L),
                new IncomeTaxCalculator.Tax(63_000L, 6_300L, "간이세액표"))));

        var m = service.preview(user, 9L, request(YearMonth.of(2026, 9))).rows().get(0);

        assertThat(m.items()).extracting(PayRetroService.ItemDiff::itemCode).containsExactly("BASE", "MEAL");
        assertThat(m.taxableDiff()).isEqualTo(330_000L);
        assertThat(m.nontaxDiff()).isEqualTo(20_000L);
    }

    @Test
    void 귀속월_단일세율은_일반_비과세_차액과_신고_전환액을_함께_저장한다() {
        when(calc.simulate(eq(user), eq(sep), any(), any())).thenReturn(Map.of(10L, new PayCalcService.Sim(
                new PayCalcEngine.Result(10L, List.of(line("BASE", 3_000_000L, 3_000_000L, 0),
                        line("MEAL", 220_000L, 0, 220_000L)), List.of(), 3_220_000L, 3_000_000L, 220_000L),
                new IncomeTaxCalculator.Tax(63_000L, 6_300L, "단일세율"), Map.of(), true)));

        service.apply(user, 9L, request(sep.payMonth()));

        verify(store).insertLine(eq(ENTER), org.mockito.ArgumentMatchers.argThat(l ->
                l.taxableDiff() == 0 && l.nontaxDiff() == 20_000 && l.flatNontaxDiff() == 20_000), anyList());
    }

    @Test
    void 외부_결과_달은_자동_재산정하지_않고_수기_처리를_안내한다() {
        Run ext = run(3L, YearMonth.of(2026, 10), "REGULAR", "EXTERNAL", "CONFIRMED");
        when(runs.list(ENTER, YearMonth.of(2026, 9), YearMonth.of(2026, 10))).thenReturn(List.of(sep, ext));

        var p = service.preview(user, 9L, request(YearMonth.of(2026, 10)));

        assertThat(p.rows()).extracting(PayRetroService.EmpMonth::origMonth).containsExactly("202609");
        assertThat(p.notes()).anyMatch(n -> n.contains("외부 결과") && n.contains("수기"));
        verify(calc, never()).simulate(any(), eq(ext), any(), any());
    }

    @Test
    void 귀속연도가_다른_소급은_409() {
        Run jan = run(9L, YearMonth.of(2027, 1), "REGULAR", "INTERNAL", "INPUT");
        when(runs.find(ENTER, 9L)).thenReturn(Optional.of(jan));

        assertThatThrownBy(() -> service.preview(user, 9L, request(YearMonth.of(2026, 10))))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("귀속연도");
    }

    @Test
    void 기타_차수와_확정된_차수에는_반영하지_않는다() {
        when(runs.find(ENTER, 9L)).thenReturn(Optional.of(run(9L, YearMonth.of(2026, 11), "OTHER", "INTERNAL", "INPUT")));
        assertThatThrownBy(() -> service.preview(user, 9L, request(YearMonth.of(2026, 10))))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("정기 차수");
        when(runs.find(ENTER, 9L)).thenReturn(Optional.of(run(9L, YearMonth.of(2026, 11), "REGULAR", "INTERNAL",
                "CONFIRMED")));
        assertThatThrownBy(() -> service.preview(user, 9L, request(YearMonth.of(2026, 10))))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("CONFIRMED");
    }

    @Test
    void 월_중간_인상일과_소급분_항목_미설정은_막는다() {
        assertThatThrownBy(() -> service.preview(user, 9L, new Request(LocalDate.of(2026, 9, 15),
                YearMonth.of(2026, 10), List.of(new EmpWage(10L, "MONTHLY", 3_300_000L)), "인상")))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("1일");
        when(store.setting(ENTER)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.preview(user, 9L, request(YearMonth.of(2026, 10))))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("소급분(과세)");
    }

    @Test
    void 같은_달_항목에_수기_소급_조정이_있으면_반영을_막는다() {
        when(store.manualConflicts(ENTER, 10L, "202609", List.of("BASE"))).thenReturn(List.of("202610 BASE"));

        assertThat(service.preview(user, 9L, request(YearMonth.of(2026, 10))).blockers())
                .anyMatch(b -> b.contains("수기 소급 조정") && b.contains("202610 BASE"));
        assertThatThrownBy(() -> service.apply(user, 9L, request(YearMonth.of(2026, 10))))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("수기 소급 조정");
        verify(store, never()).insertBatch(any(), anyLong(), any(), any(), any(), any());
        verify(writer, never()).putPayItem(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 다른_미확정_차수에_반영_중이면_막는다() {
        when(store.openRunsWith(ENTER, 10L, "202610", 9L)).thenReturn(List.of(8L));

        assertThatThrownBy(() -> service.apply(user, 9L, request(YearMonth.of(2026, 10))))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("다른 미확정 차수(8)");
    }

    @Test
    void 반영은_같은_건의_이전_반영을_교체하고_귀속월별_합계를_RETRO_원장에_넣는다() {
        service.apply(user, 9L, request(YearMonth.of(2026, 10)));

        var order = inOrder(guard, runs, store, writer);
        order.verify(guard).lockStage(ENTER, WorkPeriodKind.PAYROLL_MONTH, target.payMonth());
        order.verify(runs).lock(ENTER, 9L);
        order.verify(store).replaceActive(ENTER, 9L, 10L, "202609");
        order.verify(store).insertLine(eq(ENTER), any(), anyList());
        order.verify(writer).putPayItem(eq(ENTER), eq(10L), eq(YearMonth.of(2026, 11)), eq("RETRO_T"), eq(300_000L),
                eq(PayrollInputSource.RETRO), eq("202609"), anyString(), eq("hr"));
        order.verify(writer).putPayItem(eq(ENTER), eq(10L), eq(YearMonth.of(2026, 11)), eq("RETRO_N"), eq(0L),
                eq(PayrollInputSource.RETRO), eq("202609"), anyString(), eq("hr"));
        verify(store).replaceActive(ENTER, 9L, 10L, "202610");
    }

    @Test
    void 차액이_없어진_월은_기존_반영이_있을_때만_원장과_세액을_제거한다() {
        var req = request(oct.payMonth());
        when(results.items(ENTER, oct.runId())).thenReturn(List.of(
                new ItemRow(10L, "BASE", "기본급", 0, 3_300_000L, null, 3_300_000L, 0, null, null),
                new ItemRow(10L, "MEAL", "식대", 1, 200_000L, null, 0, 200_000L, "MEAL", null)));
        assertThat(service.preview(user, 9L, req).rows()).extracting(PayRetroService.EmpMonth::origMonth)
                .containsExactly("202609");

        when(store.hasActiveLine(ENTER, 9L, 10L, "202610")).thenReturn(true);
        var preview = service.preview(user, 9L, req);
        assertThat(preview.rows()).extracting(PayRetroService.EmpMonth::origMonth).containsExactly("202609", "202610");
        assertThat(preview.totalPay()).isEqualTo(300_000L);
        assertThat(preview.totalIncomeTax()).isEqualTo(12_000L);
        assertThat(preview.totalLocalTax()).isEqualTo(1_200L);

        service.apply(user, 9L, req);
        verify(store).replaceActive(ENTER, 9L, 10L, "202610");
        verify(store).insertLine(eq(ENTER), any(), anyList()); // 9월만 새로 반영
        for (String code : List.of("RETRO_T", "RETRO_N")) {
            verify(writer).putPayItem(eq(ENTER), eq(10L), eq(target.payMonth()), eq(code), eq(0L),
                    eq(PayrollInputSource.RETRO), eq("202610"), anyString(), eq("hr"));
        }
    }

    @Test
    void 반영_근거가_없으면_400() {
        assertThatThrownBy(() -> service.apply(user, 9L, new Request(RAISE, YearMonth.of(2026, 10),
                List.of(new EmpWage(10L, "MONTHLY", 3_300_000L)), " ")))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("근거");
    }

    @Test
    void 취소는_이_건이_넣고_교체되지_않은_원장_행만_되돌린다() {
        when(store.lines(ENTER, 77L)).thenReturn(List.of(
                new PayRetroStore.Line(77L, 10L, "202609", 1L, "MONTHLY", 3_300_000L, 300_000L, 0, 12_000L, 1_200L,
                        "ACTIVE", 0),
                new PayRetroStore.Line(77L, 10L, "202610", 2L, "MONTHLY", 3_300_000L, 300_000L, 0, 12_000L, 1_200L,
                        "REPLACED", 0)));
        var row = mock(PayrollInputStore.Row.class);
        when(row.inputId()).thenReturn(501L);
        when(inputs.findActive(ENTER, 10L, YearMonth.of(2026, 11), PayrollInputSource.RETRO, "202609", "RETRO_T"))
                .thenReturn(Optional.of(row));

        service.cancel(user, 9L, 77L, "인상률 정정");
        var order = inOrder(guard, runs);
        order.verify(guard).lockStage(ENTER, WorkPeriodKind.PAYROLL_MONTH, target.payMonth());
        order.verify(runs).lock(ENTER, 9L);

        verify(writer).cancel(eq(ENTER), eq(501L), anyString(), eq("hr"));
        verify(inputs, never()).findActive(any(), anyLong(), any(), any(), eq("202610"), any());
        verify(store).cancelBatch(ENTER, 77L, "hr");
    }

    @Test
    void 확정된_차수나_이미_취소한_건은_취소할_수_없다() {
        when(store.lockBatch(ENTER, 77L)).thenReturn(Optional.of(batch("CANCELLED")));
        assertThatThrownBy(() -> service.cancel(user, 9L, 77L, "정정"))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("이미 취소");

        when(store.lockBatch(ENTER, 77L)).thenReturn(Optional.of(batch("APPLIED")));
        when(runs.lock(ENTER, 9L)).thenReturn(Optional.of(run(9L, YearMonth.of(2026, 11), "REGULAR", "INTERNAL",
                "CONFIRMED")));
        assertThatThrownBy(() -> service.cancel(user, 9L, 77L, "정정"))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("확정을 되돌린");
        verify(writer, never()).cancel(any(), anyLong(), any(), any());
    }

    @Test
    void 다른_법인의_차수나_다른_차수의_건은_찾을_수_없다() {
        when(runs.find(ENTER, 5L)).thenReturn(Optional.empty());
        when(runs.lock(ENTER, 5L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.preview(user, 5L, request(YearMonth.of(2026, 10))))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("찾을 수 없어요");
        // 건은 있지만 요청한 차수의 것이 아니면 404
        when(runs.lock(ENTER, 9L)).thenReturn(Optional.of(target));
        PayRetroStore.Batch other = new PayRetroStore.Batch(78L, 4L, RAISE, "202610", "인상", "APPLIED", "hr",
                LocalDateTime.of(2026, 11, 20, 9, 0));
        when(store.lockBatch(ENTER, 78L)).thenReturn(Optional.of(other));
        assertThatThrownBy(() -> service.cancel(user, 9L, 78L, "정정"))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("찾을 수 없어요");
    }

    @Test
    void 계산_서비스는_소급_비과세_항목_줄을_비과세로_바꾼다() {
        var r = new PayCalcEngine.Result(10L, List.of(line("BASE", 100L, 100L, 0), line("RETRO_N", 30L, 30L, 0)),
                List.of(), 130L, 130L, 0L);
        var out = PayCalcService.retroLines(r, "RETRO_N", 30L);
        assertThat(out.taxable()).isEqualTo(100L);
        assertThat(out.nontax()).isEqualTo(30L);
        assertThat(out.gross()).isEqualTo(130L);
    }

    private static Request request(YearMonth to) {
        return new Request(RAISE, to, List.of(new EmpWage(10L, "MONTHLY", 3_300_000L)), "2026 임금 협약 인상");
    }

    private static PayRetroStore.Batch batch(String status) {
        return new PayRetroStore.Batch(77L, 9L, RAISE, "202610", "인상", status, "hr", LocalDateTime.of(2026, 11, 20, 9, 0));
    }

    private static PayCalcEngine.Line line(String code, long amount, long taxable, long nontax) {
        return new PayCalcEngine.Line(code, code, amount, null, null, List.of(), taxable, nontax);
    }

    private static Run run(long id, YearMonth month, String kind, String mode, String stage) {
        return new Run(id, month, 1, kind, kind, month.atEndOfMonth().plusDays(10), mode, stage, null,
                LocalDateTime.of(2026, 9, 1, 9, 0));
    }
}
