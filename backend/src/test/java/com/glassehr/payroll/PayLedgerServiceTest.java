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
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayCalcStore.InsuranceRow;
import com.glassehr.payroll.PayCalcStore.ItemRow;
import com.glassehr.payroll.PayCalcStore.ResultRow;
import com.glassehr.payroll.PayLedgerService.Check;
import com.glassehr.payroll.PayLedgerService.Ledger;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PayRunStore.Target;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 급여대장(#420): 합계 일치, 확정 전 점검(막는 것·경고), 확정본 저장·불변, CSV 기재사항.
 * 금액·기준값은 모두 시험용 가짜 값이다(법정 수치 아님 — 최저임금 시간급도 로직 검사용 임의 값).
 */
class PayLedgerServiceTest {

    private static final String ENTER = "T001";
    private static final LocalDate PAY_DATE = LocalDate.of(2099, 3, 25);

    private final PayRunStore runs = mock(PayRunStore.class);
    private final PayCalcStore calc = mock(PayCalcStore.class);
    private final PayLedgerStore store = mock(PayLedgerStore.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final PayEmpInfoStore empInfo = mock(PayEmpInfoStore.class);
    private final PayItemStore items = mock(PayItemStore.class);
    private final LegalRateService legalRates = mock(LegalRateService.class);
    private final EnterSettingService settings = mock(EnterSettingService.class);
    private final AuthUser user = mock(AuthUser.class);
    private final PayExtStore external = mock(PayExtStore.class);
    private PayLedgerService service;
    private Employee kim;
    private Employee lee;

    @BeforeEach
    void setUp() {
        service = new PayLedgerService(runs, calc, store, employees, empInfo, items, legalRates, settings, external);
        when(user.enterCd()).thenReturn(ENTER);
        kim = emp(1L, "E001", "가짜김", 10L, "S1");
        lee = emp(2L, "E002", "가짜이", 20L, "S1");
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(List.of(kim, lee));
        // 부서명 기준일은 귀속월(2099-03) 말일(#492). 다른 날로 부르면 이름이 비어 대장 검사가 깨진다.
        when(store.deptNames(ENTER, LocalDate.of(2099, 3, 31))).thenReturn(Map.of(10L, "가짜부서A", 20L, "가짜부서B"));
        when(store.siteNames(ENTER)).thenReturn(Map.of("S1", "가짜사업장"));
        when(store.work(anyString(), anyString())).thenReturn(Map.of());
        when(store.previousRegular(anyString(), anyString())).thenReturn(Optional.empty());
        when(runs.targets(ENTER, 7L)).thenReturn(List.of(target(1L), target(2L)));
        when(empInfo.accounts(ENTER, null)).thenReturn(List.of(account(1L), account(2L)));
        when(items.list(ENTER)).thenReturn(List.of(item("BASE", true), item("MEAL", false)));
        when(legalRates.findEffective(eq(PayLedgerService.MINIMUM_WAGE_HOURLY), any()))
                .thenReturn(Optional.of(new LegalRateRow(PayLedgerService.MINIMUM_WAGE_HOURLY,
                        LocalDate.of(2099, 1, 1), null, BigDecimal.valueOf(5_000), "KRW", "시험용", null)));
        when(settings.value(ENTER, EnterSettingKey.PAY_MONTHLY_STD_MINUTES, YearMonth.from(PAY_DATE).atEndOfMonth())).thenReturn(12_000);
        when(settings.value(ENTER, EnterSettingKey.PAY_LEDGER_DIFF_PCT, PAY_DATE)).thenReturn(30);
        when(calc.warnings(anyString(), anyLong())).thenReturn(List.of());
        // 사원1: 지급 3,000,000 + 100,000(비과세), 공제 보험 150,000 + 소득세 50,000 + 지방세 5,000, 회사 부담 160,000
        // 사원2: 지급 2,000,000, 공제 보험 100,000 + 소득세 20,000 + 지방세 2,000, 회사 부담 110,000
        when(calc.results(ENTER, 7L)).thenReturn(List.of(
                result(1L, 3_100_000, 50_000L, 5_000L), result(2L, 2_000_000, 20_000L, 2_000L)));
        when(calc.items(ENTER, 7L)).thenReturn(List.of(
                payItem(1L, "BASE", "기본급", 3_000_000, "월 기본급"), payItem(1L, "MEAL", "식대", 100_000, "고정 금액"),
                payItem(2L, "BASE", "기본급", 2_000_000, "월 기본급")));
        when(calc.insurances(ENTER, 7L)).thenReturn(List.of(
                ins(1L, "NATIONAL_PENSION", 150_000, 160_000), ins(2L, "NATIONAL_PENSION", 100_000, 110_000)));
    }

    @Test
    void 외부_기재사항_누락은_확정_후_공개_전에_경고하고_합계_불일치는_확정을_막는다() {
        Run imported = new Run(7, YearMonth.of(2099, 3), 1, "OTHER", "외부", PAY_DATE, "EXTERNAL",
                "CALCULATED", null, null);
        when(runs.externalBatch(ENTER, 7)).thenReturn(55L);
        when(runs.targets(ENTER, 7)).thenReturn(List.of(target(1L)));
        when(calc.results(ENTER, 7)).thenReturn(List.of(result(1, 100, 0L, 0L)));
        when(calc.items(ENTER, 7)).thenReturn(List.of(payItem(1, "BASE", "기본급", 100, null)));
        when(calc.insurances(ENTER, 7)).thenReturn(List.of());
        when(external.statements(ENTER, 7, 55)).thenReturn(Map.of(1L,
                new PayExtStore.Statement(1, 100L, 0L, 100L, null, null, null, null, null, null)));
        service.confirm(ENTER, imported, "pay1");
        var snapshot = service.live(ENTER, imported);
        assertThat(PaySlipService.checks(snapshot.emps(), snapshot.lines())).extracting(PaySlipService.Check::code)
                .contains("BASIS_MISSING", "WORK_TIME_MISSING");
        when(external.statements(ENTER, 7, 55)).thenReturn(Map.of(1L,
                new PayExtStore.Statement(1, 100L, 0L, 99L, null, null, null, null, null, null)));
        assertThatThrownBy(() -> service.confirm(ENTER, imported, "pay1")).hasMessageContaining("합계");
    }

    @Test
    void 사용자_공제와_코드가_같은_보험과_세금도_대장과_CSV에서_별도_열로_표시한다() {
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("CALCULATED")));
        when(calc.deductions(ENTER, 7L)).thenReturn(List.of(
                new PayCalcStore.DeductRow(1L, "NATIONAL_PENSION", "회비", 100, "고정 공제", List.of()),
                new PayCalcStore.DeductRow(1L, "INCOME_TAX", "식비", 200, "고정 공제", List.of()),
                new PayCalcStore.DeductRow(1L, "LOCAL_TAX", "기타", 300, "고정 공제", List.of())));

        Ledger ledger = service.ledger(user, 7L, null, null);
        assertThat(ledger.columns()).filteredOn(c -> c.kind().equals("DEDUCT"))
                .extracting(PayLedgerService.Column::itemCode).hasSize(6).doesNotHaveDuplicates();
        String[] csv = PayLedgerService.csv(ledger).split("\r\n");
        assertThat(csv[1]).contains(",100,200,300,150000,50000,5000,205600,");
        assertThat(csv[3]).contains(",100,200,300,250000,70000,7000,327600,");
    }

    @Test
    void 일반_공제를_사원별로_합산하고_음수_실지급이면_필터와_무관하게_확정을_막는다() {
        Run run = run("CALCULATED");
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run));
        when(calc.deductions(ENTER, 7L)).thenReturn(List.of(
                new PayCalcStore.DeductRow(1L, "FEE", "회비", 3_000_000, "고정 공제", List.of())));

        Ledger ledger = service.ledger(user, 7L, null, null);
        assertThat(ledger.rows()).extracting(PayLedgerService.Row::net).containsExactly(-105_000L, 1_878_000L);
        assertThat(ledger.totals().deduction()).isEqualTo(3_327_000);
        assertThat(PayLedgerService.csv(ledger)).contains("회비", "-105000");
        assertThat(message(ledger, "NEGATIVE_NET")).contains("E001");
        for (Ledger filtered : List.of(service.ledger(user, 7L, 20L, null),
                service.ledger(user, 7L, null, 99L))) {
            assertThat(message(filtered, "NEGATIVE_NET")).contains("1명").doesNotContain("E001", "가짜김");
        }
        assertThatThrownBy(() -> service.confirm(ENTER, run, "pay1")).isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 계산_결과로_만든_대장의_합계는_사원_합과_항목별_합이_일치한다() {
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("CALCULATED")));

        Ledger l = service.ledger(user, 7L, null, null);

        assertThat(l.confirmed()).isFalse();
        assertThat(l.rows()).hasSize(2);
        assertThat(l.rows().get(0).empName()).isEqualTo("가짜김");
        assertThat(l.rows().get(0).deptName()).isEqualTo("가짜부서A");
        assertThat(l.rows().get(0).deductionTotal()).isEqualTo(205_000);
        assertThat(l.rows().get(0).net()).isEqualTo(3_100_000 - 205_000);
        assertThat(l.totals().gross()).isEqualTo(5_100_000);
        assertThat(l.totals().deduction()).isEqualTo(205_000 + 122_000);
        assertThat(l.totals().net()).isEqualTo(l.rows().stream().mapToLong(PayLedgerService.Row::net).sum());
        assertThat(l.totals().employer()).isEqualTo(270_000);
        assertThat(l.totals().laborCost()).isEqualTo(5_100_000 + 270_000);
        long payColumns = l.totals().columns().stream().filter(c -> "PAY".equals(c.kind()))
                .mapToLong(PayLedgerService.ColumnTotal::amount).sum();
        long dedColumns = l.totals().columns().stream().filter(c -> "DEDUCT".equals(c.kind()))
                .mapToLong(PayLedgerService.ColumnTotal::amount).sum();
        assertThat(payColumns).isEqualTo(l.totals().gross());
        assertThat(dedColumns).isEqualTo(l.totals().deduction());
        assertThat(l.columns()).extracting(PayLedgerService.Column::kind)
                .containsExactly("PAY", "PAY", "DEDUCT", "DEDUCT", "DEDUCT", "EMPLOYER");
        assertThat(l.checks()).extracting(Check::level).doesNotContain("BLOCK");
    }

    @Test
    void 부서_사원_필터면_그_행으로만_합계를_낸다() {
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("CALCULATED")));

        Ledger byDept = service.ledger(user, 7L, 20L, null);
        Ledger byEmp = service.ledger(user, 7L, null, 1L);

        assertThat(byDept.rows()).extracting(PayLedgerService.Row::empId).containsExactly(2L);
        assertThat(byDept.totals().gross()).isEqualTo(2_000_000);
        assertThat(byDept.totals().empCount()).isEqualTo(1);
        assertThat(byEmp.rows()).extracting(PayLedgerService.Row::empId).containsExactly(1L);
        assertThat(byEmp.totals().employer()).isEqualTo(160_000);
    }

    @Test
    void 다른_법인_차수는_404() {
        when(runs.find(ENTER, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.ledger(user, 99L, null, null))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status().value()).isEqualTo(404));
    }

    @Test
    void 실지급_0_미만과_근거_없는_지급_항목은_막고_확정본을_남기지_않는다() {
        when(calc.results(ENTER, 7L)).thenReturn(List.of(
                result(1L, 100_000, 50_000L, 5_000L), result(2L, 2_000_000, 20_000L, 2_000L)));
        when(calc.items(ENTER, 7L)).thenReturn(List.of(payItem(1L, "BASE", "기본급", 100_000, "월 기본급"),
                payItem(2L, "BASE", "기본급", 2_000_000, " ")));
        Run run = run("CALCULATED");
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run));

        Ledger l = service.ledger(user, 7L, null, null);
        assertThat(l.checks()).filteredOn(c -> "BLOCK".equals(c.level())).extracting(Check::code)
                .containsExactlyInAnyOrder("NEGATIVE_NET", "NO_SOURCE");

        assertThatThrownBy(() -> service.confirm(ENTER, run, "pay1"))
                .hasMessageContaining("실지급이 0 미만인 사원: 전체 차수 중 1명")
                .hasMessageContaining("계산 근거가 없는 지급 항목이 있는 사원: 전체 차수 중 1명")
                .hasMessageNotContaining("E001").hasMessageNotContaining("가짜김")
                .hasMessageNotContaining("E002").hasMessageNotContaining("가짜이")
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status().value()).isEqualTo(409));
        verify(store, never()).insert(anyString(), any(), any(), any());
    }

    @Test
    void 대상자_중_계산_안_된_사원이_있으면_막는다() {
        when(runs.targets(ENTER, 7L)).thenReturn(List.of(target(1L), target(2L), target(3L)));
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("CALCULATED")));
        assertThat(service.ledger(user, 7L, null, null).checks()).extracting(Check::code)
                .contains("TARGET_NOT_CALCULATED");
    }

    @Test
    void 계좌_없음_최저임금_미달_의심_지난_차수와_큰_차이는_경고만_한다() {
        when(empInfo.accounts(ENTER, null)).thenReturn(List.of(account(1L)));
        // 사원2 통상임금 항목 시간급 = 900,000 × 60 ÷ 12,000 = 4,500 < 시험용 기준 5,000
        when(calc.results(ENTER, 7L)).thenReturn(List.of(
                result(1L, 3_100_000, 50_000L, 5_000L), result(2L, 900_000, 0L, 0L)));
        when(calc.items(ENTER, 7L)).thenReturn(List.of(payItem(1L, "BASE", "기본급", 3_000_000, "월 기본급"),
                payItem(1L, "MEAL", "식대", 100_000, "고정 금액"), payItem(2L, "BASE", "기본급", 900_000, "월 기본급")));
        // 지난 정기 차수: 사원1 지급 2,000,000 → 이번 3,100,000 (55% 차이 > 30%), 사원2 900,000 (차이 없음)
        when(store.previousRegular(ENTER, "209903")).thenReturn(Optional.of(5L));
        when(store.latest(ENTER, 5L)).thenReturn(Optional.of(head(5L, 1)));
        when(store.emps(ENTER, 5L, 1)).thenReturn(List.of(snapEmp(1L, "가짜김", 2_000_000, 0),
                snapEmp(2L, "가짜이", 900_000, 0)));
        Run run = run("CALCULATED");
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run));

        Ledger l = service.ledger(user, 7L, null, null);

        assertThat(l.checks()).allMatch(c -> "WARN".equals(c.level()));
        assertThat(l.checks()).extracting(Check::code).containsExactlyInAnyOrder("NO_ACCOUNT", "MIN_WAGE", "BIG_DIFF");
        assertThat(message(l, "NO_ACCOUNT")).contains("E002").doesNotContain("E001");
        assertThat(message(l, "MIN_WAGE")).contains("E002").doesNotContain("E001");
        assertThat(message(l, "BIG_DIFF")).contains("E001").doesNotContain("E002");
        assertThat(l.prevRunId()).isEqualTo(5L);
        assertThat(l.totals().prevGross()).isEqualTo(2_900_000);
        // 경고만 있으면 확정된다.
        when(store.nextConfirmNo(ENTER, 7L)).thenReturn(1);
        service.confirm(ENTER, run, "pay1");
        verify(store).insert(eq(ENTER), any(), any(), any());
    }

    @Test
    void 최저임금_기준값이_없으면_점검하지_못했다고_경고한다() {
        when(legalRates.findEffective(eq(PayLedgerService.MINIMUM_WAGE_HOURLY), any())).thenReturn(Optional.empty());
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("CALCULATED")));
        assertThat(service.ledger(user, 7L, null, null).checks()).extracting(Check::code)
                .contains("MIN_WAGE_UNCHECKED");
    }

    /**
     * 최저임금 시간급 정답은 tests/legal-fixtures/minimum-wage-hourly.csv(Codex 법령 데이터 PR #484, 사람 승인)만 쓴다.
     * 기준값은 seed/legal_rate_minimum_wage.sql 을 읽어 고르고(시작일 포함·종료일 제외), 지급일을 다음 달 10일로 두어
     * 12월분을 1월에 지급해도 귀속월(12월) 금액과 비교하는지 본다. 근거: 최저임금법 제10조제1항·제2항.
     */
    @Test
    void 최저임금_점검은_fixture_시간급과_귀속월_말일_기준으로_비교한다() throws IOException {
        String key = PayLedgerService.MINIMUM_WAGE_HOURLY;
        List<SocialInsuranceFixtureTest.Rate> seed = SocialInsuranceFixtureTest
                .seedRates("backend/src/main/resources/db/oracle/seed/legal_rate_minimum_wage.sql").stream()
                .filter(r -> r.key().equals(key)).toList();
        when(legalRates.findEffective(eq(key), any())).thenAnswer(inv -> {
            LocalDate d = inv.getArgument(1);
            return SocialInsuranceFixtureTest.lookup(seed, d).apply(key)
                    .map(v -> new LegalRateRow(key, d, null, v, "WON", "시드", null));
        });
        when(items.list(ENTER)).thenReturn(List.of(new PayItemStore.Row(1L, "BASE", "BASE", PayItemService.PAY,
                "TAXABLE", null, true, true, false, true, LocalDate.of(2000, 1, 1), null, "INPUT", null, null, false)));
        List<String> rows = Files.readAllLines(
                SocialInsuranceFixtureTest.repoFile("tests/legal-fixtures/minimum-wage-hourly.csv"),
                StandardCharsets.UTF_8);
        assertThat(rows).hasSizeGreaterThan(1);
        for (String row : rows.subList(1, rows.size())) {
            String[] f = row.substring(1).split("\",\"", -1);
            LocalDate base = LocalDate.parse(f[0]);
            long hourly = Long.parseLong(f[1]);
            assertThat(SocialInsuranceFixtureTest.lookup(seed, base).apply(key).map(BigDecimal::longValueExact))
                    .as("시드 " + base).contains(hourly);
            LocalDate payDate = YearMonth.from(base).plusMonths(1).atDay(10);
            when(runs.find(ENTER, 7L)).thenReturn(Optional.of(new Run(7L, YearMonth.from(base), 1, "REGULAR", "정기",
                    payDate, "AUTO", "CALCULATED", null, null)));
            when(settings.value(ENTER, EnterSettingKey.PAY_MONTHLY_STD_MINUTES, payDate)).thenReturn(10_000);
            when(settings.value(ENTER, EnterSettingKey.PAY_MONTHLY_STD_MINUTES,
                    YearMonth.from(base).atEndOfMonth())).thenReturn(12_000);
            when(settings.value(ENTER, EnterSettingKey.PAY_LEDGER_DIFF_PCT, payDate)).thenReturn(30);
            // 월 기준시간 12,000분(200시간): 사원1은 시간급과 같은 금액(미달 아님), 사원2는 1원 낮은 시간급
            long same = hourly * 200;
            long low = (hourly - 1) * 200;
            when(calc.results(ENTER, 7L)).thenReturn(List.of(result(1L, same, 0L, 0L), result(2L, low, 0L, 0L)));
            when(calc.items(ENTER, 7L)).thenReturn(List.of(payItem(1L, "BASE", "기본급", same, "월 기본급"),
                    payItem(2L, "BASE", "기본급", low, "월 기본급")));

            Ledger l = service.ledger(user, 7L, null, null);

            assertThat(l.checks()).extracting(Check::code).as(base.toString()).doesNotContain("MIN_WAGE_UNCHECKED");
            assertThat(message(l, "MIN_WAGE")).as(base.toString()).contains("E002").doesNotContain("E001");
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void 확정하면_사원_이름_부서_항목_이름까지_확정본에_넣는다() {
        when(store.nextConfirmNo(ENTER, 7L)).thenReturn(2);
        service.confirm(ENTER, run("CALCULATED"), "pay1");

        ArgumentCaptor<Head> head = ArgumentCaptor.forClass(Head.class);
        ArgumentCaptor<List<Emp>> emps = ArgumentCaptor.forClass(List.class);
        ArgumentCaptor<List<Line>> lines = ArgumentCaptor.forClass(List.class);
        verify(store).insert(eq(ENTER), head.capture(), emps.capture(), lines.capture());
        assertThat(head.getValue().confirmNo()).isEqualTo(2);
        assertThat(head.getValue().grossTotal()).isEqualTo(5_100_000);
        assertThat(head.getValue().netTotal())
                .isEqualTo(head.getValue().grossTotal() - head.getValue().deductionTotal());
        assertThat(head.getValue().employerTotal()).isEqualTo(270_000);
        assertThat(emps.getValue()).extracting(Emp::empName).containsExactly("가짜김", "가짜이");
        assertThat(emps.getValue()).extracting(Emp::deptName).containsExactly("가짜부서A", "가짜부서B");
        assertThat(emps.getValue()).extracting(Emp::siteName).containsOnly("가짜사업장");
        assertThat(lines.getValue()).extracting(Line::itemName).contains("기본급", "식대", "소득세", "지방소득세");
        assertThat(lines.getValue()).filteredOn(x -> "EMPLOYER".equals(x.kind())).hasSize(2);
    }

    @Test
    void 확정된_차수는_확정본만_읽어_마스터가_바뀌어도_그대로다() {
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("CONFIRMED")));
        when(store.latest(ENTER, 7L)).thenReturn(Optional.of(head(7L, 1)));
        when(store.emps(ENTER, 7L, 1)).thenReturn(List.of(snapEmp(1L, "확정때이름", 3_000_000, 200_000)));
        when(store.lines(ENTER, 7L, 1)).thenReturn(List.of(
                new Line(1L, "PAY", "BASE", "확정때항목", 3_000_000, null, "월 기본급"),
                new Line(1L, "DEDUCT", "INCOME_TAX", "소득세", 200_000, null, "간이세액표")));
        // 확정 뒤 마스터 이름이 바뀌었다.
        when(kim.getName()).thenReturn("바뀐이름");

        Ledger l = service.ledger(user, 7L, null, null);

        assertThat(l.confirmed()).isTrue();
        assertThat(l.confirmNo()).isEqualTo(1);
        assertThat(l.rows()).extracting(PayLedgerService.Row::empName).containsExactly("확정때이름");
        assertThat(l.rows().get(0).deptName()).isEqualTo("확정부서");
        assertThat(l.columns()).extracting(PayLedgerService.Column::itemName).containsExactly("확정때항목", "소득세");
        assertThat(l.totals().net()).isEqualTo(2_800_000);
        assertThat(l.checks()).isEmpty();
        verifyNoInteractions(calc);
        verify(employees, never()).findByEnterCdOrderByEmpNoAsc(anyString());
    }

    @Test
    void 엑셀_CSV는_임금대장_기재사항_열과_합계_행을_담는다() {
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("CALCULATED")));
        String csv = PayLedgerService.csv(service.ledger(user, 7L, null, null));
        String[] lines = csv.split("\r\n");

        assertThat(csv).startsWith("﻿");
        // 시행령 제27조 제1항 제1호~제10호
        assertThat(lines[0]).contains("성명", "사번", "생년월일", "고용 연월일", "종사 업무", "근로일수", "근로시간수",
                "연장근로 시간수", "야간근로 시간수", "휴일근로 시간수", "기본급", "식대", "지급 합계", "소득세", "공제 합계",
                "실지급액", "계산기초");
        assertThat(lines).hasSize(4);
        assertThat(lines[3]).startsWith("합계").contains("5100000").contains(Long.toString(5_100_000 - 327_000));
    }

    // ---- 도우미 ----

    private static String message(Ledger l, String code) {
        return l.checks().stream().filter(c -> c.code().equals(code)).findFirst().orElseThrow().message();
    }

    private static Employee emp(long id, String no, String name, long dept, String site) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(no);
        when(e.getName()).thenReturn(name);
        when(e.getCurrentDeptId()).thenReturn(dept);
        when(e.getSiteCode()).thenReturn(site);
        when(e.getHireDate()).thenReturn(LocalDate.of(2090, 1, 2));
        return e;
    }

    @Test
    void 선택한_상여_확정본과_신규_제외_항목을_대사하고_양쪽_사원을_기록한다() throws IOException {
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("CALCULATED")));
        when(runs.find(ENTER, 4L)).thenReturn(Optional.of(new Run(4, YearMonth.of(2099, 2), 2, "BONUS",
                "가짜상여", PAY_DATE, "AUTO", "PAID", null, null)));
        when(store.latest(ENTER, 4L)).thenReturn(Optional.of(new Head(4, 2, "209902", "BONUS", "가짜상여",
                PAY_DATE, 1, 2, 3000, 100, 2900, 0, "pay1", null)));
        when(store.emps(ENTER, 4, 2)).thenReturn(List.of(snapEmp(1, "이전이름", 1000, 100),
                snapEmp(3, "가짜제외", 2000, 0)));
        when(store.lines(ENTER, 4, 2)).thenReturn(List.of(new Line(1, "PAY", "BASE", "이전기본", 1000, null, null),
                new Line(1, "DEDUCT", "OLD", "이전공제", 100, null, null),
                new Line(3, "PAY", "BONUS", "상여", 2000, null, null)));
        var log = mock(PrivacyAccessLogger.class);
        var controller = new PayRunController(null, null, log, service);
        var http = new org.springframework.mock.web.MockHttpServletRequest("GET", "/ledger/compare");
        var report = controller.compare(7, 4, user, http).getBody();
        assertThat(report.reconciled()).isTrue();
        assertThat(report.delta()).isEqualTo(new PayLedgerComparison.Amounts(5097000, 326900, 4770100));
        var first = report.rows().get(0);
        assertThat(first.current().empName()).isEqualTo("가짜김");
        assertThat(first.base().empName()).isEqualTo("이전이름");
        assertThat(first.current().deptName()).isEqualTo("가짜부서A");
        assertThat(first.base().deptName()).isEqualTo("확정부서");
        assertThat(first.items()).contains(new PayLedgerComparison.ItemDiff("PAY", "BASE", "기본급", "이전기본",
                3000000L, 1000L, 2999000), new PayLedgerComparison.ItemDiff("DEDUCT", "OLD", null,
                "이전공제", null, 100L, -100), new PayLedgerComparison.ItemDiff("PAY", "MEAL", "식대", null,
                100000L, null, 100000));
        assertThat(report.rows().get(1).base()).isNull();
        assertThat(report.rows().get(2).current()).isNull();
        assertThat(report.rows().get(2).delta().net()).isEqualTo(-2000);
        verify(log).logEach(user, List.of(1L, 2L, 3L), PrivacyAccessLog.Item.PAY_INFO,
                PrivacyAccessLog.Action.VIEW, "/ledger/compare");
        http.setRequestURI("/ledger/compare/export");
        var file = controller.exportComparison(7, 4, user, http);
        verify(log).logEach(user, List.of(1L, 2L, 3L), PrivacyAccessLog.Item.PAY_INFO,
                PrivacyAccessLog.Action.DOWNLOAD, "/ledger/compare/export");
        assertThat(file.getHeaders().getContentDisposition().getFilename()).endsWith("7-4.xlsx");
        try (var zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(file.getBody()))) {
            while (!zip.getNextEntry().getName().equals("xl/worksheets/sheet1.xml")) zip.closeEntry();
            assertThat(new String(zip.readAllBytes(), StandardCharsets.UTF_8)).contains("대사 일치", "가짜제외",
                    "이전기본", "신규", "제외", "<v>-100</v>", "<v>4770100</v>");
        }
        when(store.lines(ENTER, 4, 2)).thenReturn(List.of());
        assertThat(service.compare(user, 7, 4, false).reconciled()).isFalse();
    }

    @Test
    void 비교도_현재_법인과_확정_상태를_검증한다() {
        when(runs.find(ENTER, 7)).thenReturn(Optional.of(run("CALCULATED")));
        assertThatThrownBy(() -> service.compare(user, 7, 8, false)).isInstanceOf(PayrollInputException.class);
        verify(runs).find(ENTER, 8);
        when(runs.find(ENTER, 8)).thenReturn(Optional.of(run("INPUT")));
        assertThatThrownBy(() -> service.compare(user, 7, 8, false)).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.compare(user, 7, 7, false)).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.choices(user, 7, true)).isInstanceOf(PayrollInputException.class);
        verify(store, never()).latest(anyString(), anyLong());
    }

    private static Run run(String stage) {
        return new Run(7L, YearMonth.of(2099, 3), 1, "REGULAR", "3월 정기", PAY_DATE, "AUTO", stage, null, null);
    }

    private static Target target(long empId) {
        return new Target(empId, LocalDate.of(2090, 1, 2), null, false, false, false);
    }

    private static PayEmpInfoStore.Account account(long empId) {
        return new PayEmpInfoStore.Account(empId, empId, "000", "***-0000", "가짜", LocalDate.of(2090, 1, 1), null);
    }

    private static PayItemStore.Row item(String code, boolean ordinary) {
        return new PayItemStore.Row(1L, code, code, PayItemService.PAY, "TAXABLE", null, true, ordinary, false, true,
                LocalDate.of(2090, 1, 1), null, "INPUT", null, null, false);
    }

    private static ResultRow result(long empId, long gross, Long incomeTax, Long localTax) {
        return new ResultRow(empId, gross, gross, 0, 0, 3L, "pay1", LocalDateTime.of(2099, 3, 20, 9, 0), incomeTax,
                localTax, "간이세액표");
    }

    private static ItemRow payItem(long empId, String code, String name, long amount, String basis) {
        return new ItemRow(empId, code, name, 1, amount, null, amount, 0, null, basis);
    }

    private static InsuranceRow ins(long empId, String kind, long employee, long employer) {
        return new InsuranceRow(empId, kind, 1, employee + employer, 0, employee, employer, false, "보험 근거");
    }

    private static Head head(long runId, int no) {
        return new Head(runId, no, "209902", "REGULAR", "정기", PAY_DATE, 1L, 2, 0, 0, 0, 0, "pay1",
                LocalDateTime.of(2099, 2, 25, 9, 0));
    }

    private static Emp snapEmp(long empId, String name, long gross, long deduction) {
        return new Emp(empId, "E00" + empId, name, null, null, null, "S1", "가짜사업장", 10L, "확정부서", null, null,
                null, null, null, null, gross, gross, 0, deduction, gross - deduction, 0);
    }

    @Test
    void 해지_뒤에는_진행중이거나_확정본이_없는_차수를_조회하지_않는다() {
        for (String stage : List.of("INPUT", "CALCULATED", "CONFIRMED")) {
            when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run(stage)));
            assertThatThrownBy(() -> service.ledger(user, 7L, null, null, true))
                    .isInstanceOf(PayrollInputException.class);
        }
        verifyNoInteractions(calc);
    }

    @Test
    void 기간별_암호_zip에는_확정대장과_공개_pdf만_있고_대상별_기록을_남긴다() throws Exception {
        var runService = mock(PayRunService.class);
        var audit = mock(com.glassehr.auth.PrivacyAccessLogger.class);
        var published = mock(PaySlipStore.class);
        var docs = mock(com.glassehr.document.DocumentService.class);
        var slips = new PaySlipService(runs, store, published, docs, null, null);
        var controller = new PayArchiveController(runService, service, slips, audit);
        YearMonth month = YearMonth.from(PAY_DATE);
        when(runService.list(user, month, month)).thenReturn(List.of(run("INPUT"), run("PAID")));
        when(runs.find(ENTER, 7L)).thenReturn(Optional.of(run("PAID")));
        when(store.latest(ENTER, 7L)).thenReturn(Optional.of(head(7L, 1)));
        when(store.emps(ENTER, 7L, 1)).thenReturn(List.of(snapEmp(1, "=가짜&이름", 0, 0)));
        var at = LocalDateTime.of(2000, 1, 1, 0, 0);
        when(published.find(ENTER, 7L)).thenReturn(Optional.of(new PaySlipStore.Publish(7, 1, at, "pay1", at, null, null)));
        byte[] pdf = "%PDF-test".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(docs.renderUnstored(eq(ENTER), eq(com.glassehr.document.DocKind.PAYSLIP), any(), any(), any()))
                .thenReturn(pdf);
        var response = controller.archive(month, month, user);
        var bytes = new java.io.ByteArrayOutputStream();
        response.getBody().writeTo(bytes);
        try (var in = new net.lingala.zip4j.io.inputstream.ZipInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()),
                response.getHeaders().getFirst("X-Archive-Password").toCharArray())) {
            var file = in.getNextEntry();
            assertThat(file.isEncrypted()).isTrue();
            assertThat(file.getFileName()).isEqualTo("2099-03/7/ledger.xlsx");
            try (var xlsx = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(in.readAllBytes()))) {
                String sheet = "";
                for (var part = xlsx.getNextEntry(); part != null; part = xlsx.getNextEntry()) {
                    if (part.getName().equals("xl/worksheets/sheet1.xml")) {
                        sheet = new String(xlsx.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                    }
                }
                assertThat(sheet).contains("사업장", "=가짜&amp;이름", "합계").doesNotContain("<f>");
            }
            assertThat(in.getNextEntry().getFileName()).isEqualTo("2099-03/7/payslip-1.pdf");
            assertThat(in.readAllBytes()).isEqualTo(pdf);
            assertThat(in.getNextEntry()).isNull();
        }
        verify(audit).logEach(user, List.of(1L), com.glassehr.auth.PrivacyAccessLog.Item.PAY_INFO,
                com.glassehr.auth.PrivacyAccessLog.Action.DOWNLOAD, "/api/pay-runs/archive/7");
        verify(published, never()).recordView(any(), anyLong(), org.mockito.ArgumentMatchers.anyInt(), anyLong(), any());
        when(published.find(ENTER, 7L)).thenReturn(Optional.of(new PaySlipStore.Publish(7, 1, at, "pay1", at, "pay1", at)));
        slips.exportPublished(user, 7, 1, (id, data) -> org.junit.jupiter.api.Assertions.fail("취소한 명세서"));
    }
}
