package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.payroll.PayYearTotalService.Source;
import com.glassehr.payroll.PayYearTotalService.Total;
import com.glassehr.payroll.PayYearTotalService.YearTotals;
import com.glassehr.payroll.YearEndSettlementService.Amounts;
import com.glassehr.payroll.YearEndSettlementService.IncomeDetail;
import com.glassehr.payroll.YearEndSettlementService.Issue;
import com.glassehr.payroll.YearEndSettlementStore.Employment;
import com.glassehr.payroll.YearEndSettlementStore.OpeningRow;
import com.glassehr.payroll.YearEndSettlementStore.PendingRun;
import com.glassehr.payroll.YearEndSettlementStore.RunRow;
import com.glassehr.payroll.YearEndSettlementStore.Setting;
import com.glassehr.payroll.YearEndSettlementStore.Target;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** #563 연말정산 기준판·운영 설정·대상자·현 근무지 소득 대사. */
class YearEndSettlementServiceTest {
    YearEndSettlementStore store = mock(YearEndSettlementStore.class);
    PayYearTotalService yearTotals = mock(PayYearTotalService.class);
    YearEndSettlementRates rates = mock(YearEndSettlementRates.class);
    YePrevWorkImportTarget prevRules = mock(YePrevWorkImportTarget.class);
    PrivacyAccessLogger privacy = mock(PrivacyAccessLogger.class);
    Clock clock = Clock.fixed(Instant.parse("2027-01-15T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    YearEndSettlementService service = new YearEndSettlementService(store, yearTotals, rates, prevRules, privacy, clock);
    AuthUser user = new AuthUser("T001", "C001", "C001", "payclose1", null, Set.of("PAY_CLOSE"),
            Set.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    static final Target T7 = new Target(1, 2026, 7, "E7", "가짜칠", "CONTINUING", LocalDate.of(2026, 1, 1),
            LocalDate.of(2026, 12, 31), "DRAFT", false, null);

    @BeforeEach void setUp() {
        when(store.employment("C001", 7L)).thenReturn(Optional.of(
                new Employment(7, "E7", "가짜칠", LocalDate.of(2020, 1, 1), null)));
        when(store.targetOf("C001", 2026, 7L)).thenReturn(Optional.of(T7));
    }

    static RunRow run(String month, long runId, String mode, String stage, long taxable, long tax) {
        return new RunRow(7, month, runId, 1, "REGULAR", mode, stage, taxable, 100_000, tax, tax / 10, 90_000,
                70_000, 9_000, 18_000);
    }

    static OpeningRow opening(String month, long id, long taxable) {
        return new OpeningRow(7, month, id, taxable, 100_000, 50_000, 5_000, 90_000, 70_000, 9_000, 18_000);
    }

    static Total total(Source s, List<Amounts> parts) {
        Amounts a = parts.stream().reduce(Amounts.ZERO, Amounts::plus);
        return new Total(s, a.taxable(), a.nontax(), a.incomeTax(), a.localTax(), a.npEmp(), a.hiEmp(), a.ltcEmp(),
                a.eiEmp(), a.count());
    }

    /** 1~2월 기초 데이터, 3~12월 확정 차수(3월은 외부 결과, 12월은 지급 완료). */
    private void fullYear(boolean matchTotals) {
        List<OpeningRow> op = List.of(opening("202601", 11, 3_000_000), opening("202602", 12, 3_000_000));
        java.util.ArrayList<RunRow> runs = new java.util.ArrayList<>();
        runs.add(run("202603", 103, "EXTERNAL", "CONFIRMED", 3_000_000, 60_000));
        for (int m = 4; m <= 12; m++) {
            runs.add(run(String.format("2026%02d", m), 100 + m, "INTERNAL", m == 12 ? "PAID" : "CONFIRMED",
                    3_100_000, 62_000));
        }
        // 같은 달 두 번째 차수(상여)도 각각 포함한다.
        runs.add(new RunRow(7, "202606", 206, 2, "BONUS", "INTERNAL", "CONFIRMED", 1_000_000, 0, 30_000, 3_000, 0, 0,
                0, 0));
        when(store.openingRows("C001", 2026, 7L)).thenReturn(op);
        when(store.runRows("C001", 2026, 7L)).thenReturn(runs);
        when(store.openingRows("C001", 2026, null)).thenReturn(op);
        when(store.runRows("C001", 2026, null)).thenReturn(runs);
        when(store.pendingRuns("C001", 2026, 7L)).thenReturn(List.of());
        when(store.prevWorks("C001", 2026, 7L)).thenReturn(List.of());
        Total o = total(Source.OPENING, op.stream().map(Amounts::of).toList());
        Total c = total(Source.CALC, runs.stream().filter(r -> "INTERNAL".equals(r.calcMode())).map(Amounts::of).toList());
        Total e = total(Source.EXTERNAL, runs.stream().filter(r -> "EXTERNAL".equals(r.calcMode())).map(Amounts::of).toList());
        if (!matchTotals) {
            c = new Total(Source.CALC, c.taxable() + 1, c.nontax(), c.incomeTax(), c.localTax(), c.npEmp(), c.hiEmp(),
                    c.ltcEmp(), c.eiEmp(), c.count());
        }
        when(yearTotals.totals("C001", 7L, 2026)).thenReturn(new YearTotals(7, 2026, List.of(o, c, e),
                PayYearTotalService.sum(List.of(o, c, e))));
    }

    @Test void 월별_누계는_급여_확정본과_연간_누계가_같으면_대사_완료() {
        fullYear(true);
        IncomeDetail d = service.incomeDetail(user, 2026, 7L, "/p");
        assertThat(d.reconciled()).isTrue();
        assertThat(d.issues()).isEmpty();
        assertThat(d.months()).hasSize(12);
        assertThat(d.months().get(5).lines()).hasSize(2);
        assertThat(d.checks()).allMatch(YearEndSettlementService.SourceCheck::match).hasSize(3);
        assertThat(d.current().taxable()).isEqualTo(3_000_000L * 3 + 3_100_000L * 9 + 1_000_000L);
        assertThat(d.current().count()).isEqualTo(13);
        assertThat(d.current()).isEqualTo(d.yearTotal());
        verify(privacy).log(user, 7L, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, "/p");
    }

    @Test void 연간_누계와_다르면_출처를_밝혀_본계산을_막는다() {
        fullYear(false);
        IncomeDetail d = service.incomeDetail(user, 2026, 7L, "/p");
        assertThat(d.reconciled()).isFalse();
        assertThat(d.checks()).filteredOn(c -> !c.match()).extracting(YearEndSettlementService.SourceCheck::source)
                .containsExactly("CALC");
        assertThat(d.issues()).extracting(Issue::code).containsExactly("TOTAL_MISMATCH");
    }

    @Test void 미확정_차수_겹침_누락_월을_원천까지_보여_준다() {
        List<RunRow> runs = List.of(run("202601", 101, "INTERNAL", "CONFIRMED", 3_000_000, 60_000),
                run("202602", 102, "INTERNAL", "CALCULATED", 3_000_000, 60_000),
                run("202603", 103, "INTERNAL", "CONFIRMED", 3_000_000, 60_000));
        List<OpeningRow> op = List.of(opening("202603", 13, 3_000_000));
        when(store.runRows("C001", 2026, 7L)).thenReturn(runs);
        when(store.openingRows("C001", 2026, 7L)).thenReturn(op);
        when(store.pendingRuns("C001", 2026, 7L)).thenReturn(List.of(new PendingRun(7, "202602", 102, 1, "CALCULATED")));
        Total o = total(Source.OPENING, op.stream().map(Amounts::of).toList());
        Total c = total(Source.CALC, List.of(Amounts.of(runs.get(0)), Amounts.of(runs.get(2))));
        when(yearTotals.totals("C001", 7L, 2026)).thenReturn(new YearTotals(7, 2026, List.of(o, c),
                PayYearTotalService.sum(List.of(o, c))));
        IncomeDetail d = service.incomeDetail(user, 2026, 7L, "/p");
        assertThat(d.reconciled()).isFalse();
        assertThat(d.issues()).filteredOn(i -> "ERROR".equals(i.level())).extracting(Issue::code)
                .containsExactlyInAnyOrder("PENDING_RUN", "OPENING_RUN_OVERLAP");
        assertThat(d.issues()).filteredOn(i -> "PENDING_RUN".equals(i.code())).extracting(Issue::runId)
                .containsExactly(102L);
        // 확정 전 차수 줄은 보이지만 합계에는 넣지 않는다.
        assertThat(d.months().get(1).lines().get(0).included()).isFalse();
        assertThat(d.months().get(1).included()).isEqualTo(Amounts.ZERO);
        // 4~12월은 근무기간인데 자료가 없다(경고).
        assertThat(d.issues()).filteredOn(i -> "MISSING_MONTH".equals(i.code())).hasSize(9);
    }

    @Test void 대사_목록은_대상자별로_조회_로그를_남긴다() {
        fullYear(true);
        Target t8 = new Target(2, 2026, 8, "E8", "가짜팔", "RETIRED", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 1, 31), "DRAFT", true, "해외 파견");
        when(store.targets("C001", 2026)).thenReturn(List.of(T7, t8));
        when(yearTotals.totals("C001", 8L, 2026)).thenReturn(new YearTotals(8, 2026, List.of(),
                PayYearTotalService.sum(List.of())));
        var list = service.income(user, 2026, "/list");
        assertThat(list.rows()).hasSize(2);
        assertThat(list.rows().get(0).reconciled()).isTrue();
        assertThat(list.reconciled()).isEqualTo(1);
        assertThat(list.withErrors()).isZero();
        verify(privacy).logEach(user, List.of(7L, 8L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                "/list");
    }

    @Test void 다른_법인_사원은_찾을_수_없다() {
        when(store.employment("C001", 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.incomeDetail(user, 2026, 99L, "/p"))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("사원");
        verify(privacy, never()).log(any(), any(), any(), any(), any(), anyString());
    }

    @Test void 기준판이_없는_연도는_설정할_수_없고_기본값은_본문대로() {
        when(rates.row(YearEndSettlementService.EDITION_PROBE, 2026)).thenReturn(null);
        when(rates.row(YearEndSettlementService.EDITION_PROBE, 2025)).thenThrow(LegalRateException.class);
        var def = service.setting(user, 2026);
        assertThat(def.saved()).isFalse();
        assertThat(def.dependentSource()).isEqualTo("LAST_YEAR");
        assertThat(def.periodBasis()).isEqualTo("HIRE_DATE");
        assertThat(def.edition().available()).isTrue();
        assertThat(def.edition().basisDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        var req = new YearEndSettlementService.SettingReq("HR_FAMILY", "HIRE_DATE");
        assertThatThrownBy(() -> service.saveSetting(user, 2025, req)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("기준판");
        assertThatThrownBy(() -> service.saveSetting(user, 2026,
                new YearEndSettlementService.SettingReq("HR_FAMILY", "GROUP_HIRE_DATE")))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.setting(user, 2027 + 1)).isInstanceOf(PayrollInputException.class);
        service.saveSetting(user, 2026, req);
        verify(store).saveSetting(eq("C001"), eq(new Setting(2026, 2026, "HR_FAMILY", "HIRE_DATE", "payclose1")),
                eq("payclose1"));
    }

    @Test void 대상자는_재직과_연도_중_퇴직으로_만들고_마감된_대상자는_바꾸지_않는다() {
        when(store.setting("C001", 2026)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.generate(user, 2026)).isInstanceOf(PayrollInputException.class);
        when(store.setting("C001", 2026)).thenReturn(Optional.of(new Setting(2026, 2026, "LAST_YEAR", "HIRE_DATE", "x")));
        when(store.employedIn("C001", 2026)).thenReturn(List.of(
                new Employment(1, "A", "가", LocalDate.of(2019, 5, 1), null),
                new Employment(2, "B", "나", LocalDate.of(2026, 3, 2), LocalDate.of(2026, 8, 31)),
                new Employment(3, "C", "다", LocalDate.of(2025, 1, 1), LocalDate.of(2027, 1, 10)),
                new Employment(7, "E7", "가짜칠", LocalDate.of(2020, 1, 1), LocalDate.of(2026, 6, 30))));
        when(store.targets("C001", 2026)).thenReturn(List.of(new Target(1, 2026, 7, "E7", "가짜칠", "CONTINUING",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), "MGR_CLOSED", false, null)));
        when(store.refreshDraftTarget(anyString(), eq(1L), anyString(), any(), any(), anyString())).thenReturn(0);
        var r = service.generate(user, 2026);
        assertThat(r.created()).isEqualTo(3);
        assertThat(r.locked()).isEqualTo(1);
        verify(store).insertTarget("C001", 2026, 1L, "CONTINUING", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                "payclose1");
        verify(store).insertTarget("C001", 2026, 2L, "RETIRED", LocalDate.of(2026, 3, 2), LocalDate.of(2026, 8, 31),
                "payclose1");
        verify(store).insertTarget("C001", 2026, 3L, "CONTINUING", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31),
                "payclose1");
        verify(store).lockEnter("C001");
    }

    @Test void 작업_단계_인원_현황은_제외자를_따로_센다() {
        var s = YearEndSettlementService.summary(List.of(T7,
                new Target(2, 2026, 8, "E8", "가짜팔", "RETIRED", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31),
                        "EMP_CLOSED", false, null),
                new Target(3, 2026, 9, "E9", "가짜구", "CONTINUING", LocalDate.of(2026, 1, 1),
                        LocalDate.of(2026, 12, 31), "DRAFT", true, "사유")));
        assertThat(s.total()).isEqualTo(3);
        assertThat(s.active()).isEqualTo(2);
        assertThat(s.excluded()).isEqualTo(1);
        assertThat(s.retired()).isEqualTo(1);
        assertThat(s.stages()).extracting(YearEndSettlementService.StageCount::count).containsExactly(1, 1, 0, 0, 0);
    }

    @Test void 제외는_사유가_필요하고_확정_건은_막는다() {
        when(store.target("C001", 1L)).thenReturn(Optional.of(T7));
        assertThatThrownBy(() -> service.setExclusion(user, 1L, new YearEndSettlementService.ExclusionReq(true, " ")))
                .isInstanceOf(PayrollInputException.class);
        when(store.setExclusion("C001", 1L, true, "해외 파견", "payclose1")).thenReturn(0);
        assertThatThrownBy(() -> service.setExclusion(user, 1L,
                new YearEndSettlementService.ExclusionReq(true, "해외 파견")))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("확정");
        when(store.target("C001", 5L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.setExclusion(user, 5L, new YearEndSettlementService.ExclusionReq(false, null)))
                .isInstanceOf(PayrollInputException.class);
        verify(store, never()).setExclusion(eq("C001"), eq(5L), any(Boolean.class), any(), anyString());
    }

    @Test void 종전근무지_목록은_조회_로그를_남기고_마감_이후는_수기_등록을_막는다() {
        var w = new YearEndSettlementStore.PrevWork(3, 2026, 7, "E7", "가짜칠", "가나상사", "9998877777",
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31), "EV", 100, 100, 0, 1, 0, 0, 0, 0, 0, "MANUAL");
        when(store.prevWorks("C001", 2026, null)).thenReturn(List.of(w));
        service.prevWorks(user, 2026, "/pw");
        verify(privacy).logEach(user, List.of(7L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, "/pw");
        var in = new YePrevWorkImportTarget.Input("E7", 2026, "가나상사", "9998877777", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 3, 31), "EV", 100L, 100L, 0L, 1L, 0L, null, null, null, null);
        when(prevRules.checkOne("C001", in, "MANUAL")).thenReturn(new YePrevWorkImportTarget.Checked(w, List.of(), List.of()));
        when(store.targetOf(eq("C001"), anyInt(), eq(7L))).thenReturn(Optional.of(new Target(1, 2026, 7, "E7", "가짜칠",
                "CONTINUING", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), "CALCULATED", false, null)));
        assertThatThrownBy(() -> service.addPrevWork(user, in)).isInstanceOf(PayrollInputException.class);
        when(prevRules.checkOne("C001", in, "MANUAL")).thenReturn(
                new YePrevWorkImportTarget.Checked(null, List.of("오류"), List.of()));
        assertThatThrownBy(() -> service.addPrevWork(user, in)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("오류");
        verify(store, never()).insertPrevWork(anyString(), any(), anyString());
    }
}
