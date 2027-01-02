package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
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
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.payroll.InsuranceLedgerStore.DeptCc;
import com.glassehr.payroll.PayJournalService.Draft;
import com.glassehr.payroll.PayJournalService.Issue;
import com.glassehr.payroll.PayJournalService.ReasonRequest;
import com.glassehr.payroll.PayJournalService.SaveRequest;
import com.glassehr.payroll.PayJournalStore.JLine;
import com.glassehr.payroll.PayJournalStore.Journal;
import com.glassehr.payroll.PayJournalStore.Rule;
import com.glassehr.payroll.PayJournalStore.Setting;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.tenant.TenantModules;
import java.lang.reflect.Method;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;

/** 급·상여 전표(#515): 차대 일치·미매핑 차단·대장 합계 대사·코스트센터·재생성 이력·기준 검증·권한. */
class PayJournalTest {

    private static final LocalDate PAY_DATE = LocalDate.of(2026, 7, 10);
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);

    // 사원 2명(사업장 S1·S2, 부서 10·20). 지급 3,000,000 + 200,000 / 2,500,000, 공제·회사 부담 포함.
    private static final List<Emp> EMPS = List.of(emp(1L, "S1", "본사", 10L, "인사팀", 3_200_000L, 400_000L, 250_000L),
            emp(2L, "S2", "공장", 20L, "생산팀", 2_500_000L, 300_000L, 200_000L));
    private static final List<Line> LINES = List.of(
            new Line(1L, "PAY", "BASE", "기본급", 3_000_000L, null, null),
            new Line(1L, "PAY", "TEAM", "직책수당", 200_000L, null, null),
            new Line(1L, "DEDUCT", "SYS.INCOME_TAX", "소득세", 150_000L, null, null),
            new Line(1L, "DEDUCT", "SYS.NATIONAL_PENSION", "국민연금", 250_000L, null, null),
            new Line(1L, "EMPLOYER", "NATIONAL_PENSION", "국민연금", 250_000L, null, null),
            new Line(2L, "PAY", "BASE", "기본급", 2_500_000L, null, null),
            new Line(2L, "PAY", "TEAM", "직책수당", 0L, null, null),
            new Line(2L, "DEDUCT", "SYS.INCOME_TAX", "소득세", 100_000L, null, null),
            new Line(2L, "DEDUCT", "SYS.NATIONAL_PENSION", "국민연금", 200_000L, null, null),
            new Line(2L, "EMPLOYER", "NATIONAL_PENSION", "국민연금", 200_000L, null, null));
    private static final Head HEAD = new Head(7L, 2, "202607", "REGULAR", "7월 정기", PAY_DATE, 1L, 2, 5_700_000L,
            700_000L, 5_000_000L, 450_000L, "pay", LocalDateTime.of(2026, 7, 5, 9, 0));

    private static Emp emp(long id, String site, String siteName, Long dept, String deptName, long gross, long ded,
            long employer) {
        return new Emp(id, "E00" + id, "가짜" + id, null, null, null, site, siteName, dept, deptName, null, null, null,
                null, null, null, gross, gross, 0L, ded, gross - ded, employer);
    }

    private static Rule rule(String kind, String item, String debit, String credit, String unit) {
        return new Rule(0L, kind, item, debit, debit == null ? null : "차" + debit, credit,
                credit == null ? null : "대" + credit, unit, FROM, null);
    }

    private static List<Rule> fullRules(String payUnit) {
        return new ArrayList<>(List.of(rule("PAY", "BASE", "801", null, payUnit), rule("PAY", "TEAM", "801", null, payUnit),
                rule("DEDUCT", "SYS.INCOME_TAX", null, "254", "ENTER"),
                rule("DEDUCT", "SYS.NATIONAL_PENSION", null, "254", "ENTER"),
                rule("EMPLOYER", "NATIONAL_PENSION", "811", "262", payUnit), rule("NET", "NET", null, "253", "ENTER")));
    }

    private static long sum(Draft d, String side) {
        return d.lines().stream().filter(l -> l.side().equals(side)).mapToLong(JLine::amount).sum();
    }

    // ---- 분개 만들기 ----

    @Test
    void 모든_항목이_매핑되면_차대가_일치하고_대장_합계와_맞는다() {
        Draft d = PayJournalService.build(HEAD, EMPS, LINES, fullRules("ENTER"), Map.of());

        assertThat(d.issues()).isEmpty();
        // 차변 = 지급 5,700,000 + 회사 부담 450,000, 대변 = 공제 700,000 + 실지급 5,000,000 + 회사 부담 450,000
        assertThat(d.debitTotal()).isEqualTo(6_150_000L).isEqualTo(d.creditTotal());
        assertThat(sum(d, "D")).isEqualTo(d.debitTotal());
        assertThat(sum(d, "C")).isEqualTo(d.creditTotal());
        assertThat(d.lines()).filteredOn(l -> l.kind().equals("PAY")).extracting(JLine::amount).containsExactly(5_700_000L - 200_000L, 200_000L);
        assertThat(d.lines()).filteredOn(l -> l.kind().equals("NET")).singleElement()
                .satisfies(l -> assertThat(l.amount()).isEqualTo(HEAD.netTotal()));
        // 차변 먼저, 번호는 1부터 차례로
        assertThat(d.lines().get(0).side()).isEqualTo("D");
        assertThat(d.lines()).extracting(JLine::lineNo).containsExactly(1, 2, 3, 4, 5, 6, 7);
        // 0원 줄(사원 2 직책수당)은 분개 금액에 들어가지 않는다
        assertThat(d.lines()).filteredOn(l -> l.itemCode().equals("TEAM")).singleElement()
                .satisfies(l -> assertThat(l.amount()).isEqualTo(200_000L));
    }

    @Test
    void 미매핑_항목이_있으면_막는다() {
        List<Rule> rules = fullRules("ENTER");
        rules.removeIf(r -> r.itemCode().equals("SYS.INCOME_TAX"));
        Draft d = PayJournalService.build(HEAD, EMPS, LINES, rules, Map.of());

        assertThat(d.ok()).isFalse();
        assertThat(d.issues()).extracting(Issue::code).contains("UNMAPPED", "UNBALANCED");
        assertThat(d.issues()).filteredOn(i -> i.code().equals("UNMAPPED")).singleElement()
                .satisfies(i -> assertThat(i.message()).contains("[공제]", "SYS.INCOME_TAX", "소득세"));
    }

    @Test
    void 실지급액_기준이_없어도_막고_적용기간_밖_기준은_쓰지_않는다() {
        List<Rule> rules = fullRules("ENTER");
        rules.removeIf(r -> r.kind().equals("NET"));
        assertThat(PayJournalService.build(HEAD, EMPS, LINES, rules, Map.of()).issues()).extracting(Issue::code)
                .contains("UNMAPPED");

        List<Rule> expired = fullRules("ENTER");
        expired.removeIf(r -> r.itemCode().equals("BASE"));
        expired.add(new Rule(0L, "PAY", "BASE", "801", null, null, null, "ENTER", FROM, PAY_DATE.minusDays(1)));
        expired.add(new Rule(0L, "PAY", "BASE", "801", null, null, null, "ENTER", PAY_DATE.plusDays(1), null));
        assertThat(PayJournalService.build(HEAD, EMPS, LINES, expired, Map.of()).issues()).extracting(Issue::code)
                .contains("UNMAPPED");

        List<Rule> boundary = fullRules("ENTER");
        boundary.removeIf(r -> r.itemCode().equals("BASE"));
        boundary.add(new Rule(0L, "PAY", "BASE", "801", null, null, null, "ENTER", PAY_DATE, PAY_DATE));
        assertThat(PayJournalService.build(HEAD, EMPS, LINES, boundary, Map.of()).issues()).isEmpty();
    }

    @Test
    void 대장_합계와_다르면_막는다() {
        Head wrong = new Head(7L, 2, "202607", "REGULAR", "7월 정기", PAY_DATE, 1L, 2, 5_700_001L, 700_000L,
                5_000_000L, 450_000L, "pay", null);
        Draft d = PayJournalService.build(wrong, EMPS, LINES, fullRules("ENTER"), Map.of());
        assertThat(d.issues()).extracting(Issue::code).containsExactly("LEDGER_MISMATCH");
        assertThat(d.issues().get(0).message()).contains("지급 항목 합계");

        Head employer = new Head(7L, 2, "202607", "REGULAR", "7월 정기", PAY_DATE, 1L, 3, 5_700_000L, 700_000L,
                5_000_000L, 450_001L, "pay", null);
        assertThat(PayJournalService.build(employer, EMPS, LINES, fullRules("ENTER"), Map.of()).issues())
                .extracting(Issue::message).anyMatch(m -> m.contains("회사 부담")).anyMatch(m -> m.contains("인원"));
    }

    @Test
    void 사업장_코스트센터별로_나누고_코스트센터가_없으면_막는다() {
        Draft site = PayJournalService.build(HEAD, EMPS, LINES, fullRules("SITE"), Map.of());
        assertThat(site.issues()).isEmpty();
        assertThat(site.lines()).filteredOn(l -> l.itemCode().equals("BASE")).extracting(JLine::unitCode, JLine::amount)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("S1", 3_000_000L),
                        org.assertj.core.groups.Tuple.tuple("S2", 2_500_000L));

        Map<Long, DeptCc> cc = Map.of(10L, new DeptCc("CC10", "관리"), 20L, new DeptCc("CC20", "제조"));
        Draft cost = PayJournalService.build(HEAD, EMPS, LINES, fullRules("COST"), cc);
        assertThat(cost.issues()).isEmpty();
        assertThat(cost.debitTotal()).isEqualTo(cost.creditTotal());
        assertThat(cost.lines()).filteredOn(l -> l.kind().equals("EMPLOYER")).extracting(JLine::unitCode)
                .containsOnly("CC10", "CC20");

        Draft missing = PayJournalService.build(HEAD, EMPS, LINES, fullRules("COST"), Map.of(10L, cc.get(10L)));
        assertThat(missing.issues()).extracting(Issue::code).contains("NO_COST_CENTER");
        assertThat(missing.issues()).anyMatch(i -> i.message().contains("생산팀"));
    }

    @Test
    void 음수_지급은_부호_그대로_차변에_남기고_차대는_맞는다() {
        List<Line> lines = new ArrayList<>(LINES);
        lines.add(new Line(2L, "PAY", "TEAM", "직책수당", -50_000L, null, null));
        List<Emp> emps = List.of(EMPS.get(0), emp(2L, "S2", "공장", 20L, "생산팀", 2_450_000L, 300_000L, 200_000L));
        Head head = new Head(7L, 2, "202607", "REGULAR", "", PAY_DATE, 1L, 2, 5_650_000L, 700_000L, 4_950_000L,
                450_000L, "pay", null);
        Draft d = PayJournalService.build(head, emps, lines, fullRules("ENTER"), Map.of());
        assertThat(d.issues()).isEmpty();
        assertThat(d.lines()).filteredOn(l -> l.itemCode().equals("TEAM")).singleElement()
                .satisfies(l -> assertThat(l.amount()).isEqualTo(150_000L));
    }

    @Test
    void 엑셀에_합계와_차대_금액을_나눠_쓴다() throws Exception {
        Draft d = PayJournalService.build(HEAD, EMPS, LINES, fullRules("ENTER"), Map.of());
        Journal j = new Journal(7L, 1, 2, "GENERATED", PAY_DATE, "AU01", "V001", d.debitTotal(), d.creditTotal(),
                d.lines().size(), null, "pay", LocalDateTime.now(), null, null, null);
        byte[] file = PayJournalService.workbook(j, d.lines());
        assertThat(file).isNotEmpty();
    }

    // ---- 생성·재생성·취소 ----

    private static final String JOURNALS = "/api/pay-runs/7/journals";
    private static final String CANCEL = JOURNALS + "/1/cancel";
    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");
    private final PayRunStore runs = mock(PayRunStore.class);
    private final PayLedgerStore ledger = mock(PayLedgerStore.class);
    private final PayJournalStore store = mock(PayJournalStore.class);
    private final InsuranceLedgerStore orgStore = mock(InsuranceLedgerStore.class);
    private final PrivacyAccessLogger logs = mock(PrivacyAccessLogger.class);
    private final PayJournalService service = new PayJournalService(runs, ledger, store, orgStore, logs);

    private static Run run(String stage) {
        return new Run(7L, YearMonth.of(2026, 7), 1, "REGULAR", "7월 정기", PAY_DATE, "INTERNAL", stage, null, null);
    }

    private static Journal journal(int gen, String status) {
        return new Journal(7L, gen, 2, status, PAY_DATE, null, null, 6_150_000L, 6_150_000L, 7, null, "pay",
                LocalDateTime.now(), null, null, null);
    }

    private void confirmed(List<Rule> rules, List<Journal> history) {
        when(runs.lock("C001", 7L)).thenReturn(Optional.of(run("CONFIRMED")));
        when(runs.find("C001", 7L)).thenReturn(Optional.of(run("CONFIRMED")));
        when(ledger.latest("C001", 7L)).thenReturn(Optional.of(HEAD));
        when(ledger.emps("C001", 7L, 2)).thenReturn(EMPS);
        when(ledger.lines("C001", 7L, 2)).thenReturn(LINES);
        when(store.rulesOn("C001", PAY_DATE)).thenReturn(rules);
        when(orgStore.deptCostCenters("C001", PAY_DATE)).thenReturn(Map.of());
        when(store.journals("C001", 7L)).thenReturn(history);
        when(store.setting("C001")).thenReturn(new Setting("AU01", null));
        when(store.journal(eq("C001"), eq(7L), anyInt())).thenAnswer(a -> Optional.of(journal(a.getArgument(2), "GENERATED")));
    }

    @Test
    void 처음_생성은_1번이고_회계단위를_복사한다() {
        confirmed(fullRules("ENTER"), List.of());
        service.generate(user, 7L, null, JOURNALS);
        verify(logs).logEach(user, List.of(1L, 2L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, JOURNALS);
        ArgumentCaptor<Journal> j = ArgumentCaptor.forClass(Journal.class);
        verify(store).insert(eq("C001"), j.capture(), anyList());
        assertThat(j.getValue().generation()).isEqualTo(1);
        assertThat(j.getValue().confirmNo()).isEqualTo(2);
        assertThat(j.getValue().accountingUnit()).isEqualTo("AU01");
        assertThat(j.getValue().debitTotal()).isEqualTo(j.getValue().creditTotal());
        verify(store, never()).cancel(anyString(), anyLong(), anyInt(), anyString(), anyString());
    }

    @Test
    void 미매핑이면_생성하지_않는다() {
        List<Rule> rules = fullRules("ENTER");
        rules.removeIf(r -> r.kind().equals("EMPLOYER"));
        confirmed(rules, List.of());
        assertThatThrownBy(() -> service.generate(user, 7L, null, JOURNALS)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("전표 기준이 없는 항목");
        verify(store, never()).insert(anyString(), any(), anyList());
    }

    @Test
    void 재생성은_사유가_있어야_하고_앞_전표를_취소해_이력으로_남긴다() {
        confirmed(fullRules("ENTER"), List.of(journal(2, "GENERATED"), journal(1, "CANCELLED")));
        assertThatThrownBy(() -> service.generate(user, 7L, new ReasonRequest(" "), JOURNALS)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("재생성 사유");
        verify(store, never()).insert(anyString(), any(), anyList());

        service.generate(user, 7L, new ReasonRequest("계정 변경"), JOURNALS);
        verify(store).cancel("C001", 7L, 2, "pay", "재생성: 계정 변경");
        verify(logs).logEach(user, List.of(1L, 2L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, JOURNALS);
        ArgumentCaptor<Journal> j = ArgumentCaptor.forClass(Journal.class);
        verify(store).insert(eq("C001"), j.capture(), anyList());
        assertThat(j.getValue().generation()).isEqualTo(3);
        assertThat(j.getValue().reason()).isEqualTo("계정 변경");
    }

    @Test
    void 확정_전_차수와_다른_법인_차수는_만들_수_없다() {
        when(runs.lock("C001", 7L)).thenReturn(Optional.of(run("CALCULATED")));
        assertThatThrownBy(() -> service.generate(user, 7L, null, JOURNALS)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("확정 이후");
        when(runs.lock("C001", 8L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.generate(user, 8L, null, JOURNALS)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("찾을 수 없어요");
        when(runs.find("C001", 8L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.view(user, 8L, "/x")).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.export(user, 8L, 1, "/x")).hasMessageContaining("찾을 수 없어요");
        verify(store, never()).insert(anyString(), any(), anyList());
    }

    @Test
    void 취소는_사유가_필요하고_이미_취소된_전표는_다시_취소하지_않는다() {
        confirmed(fullRules("ENTER"), List.of());
        assertThatThrownBy(() -> service.cancel(user, 7L, 1, new ReasonRequest("x"), CANCEL)).hasMessageContaining("취소 사유");
        when(store.cancel("C001", 7L, 1, "pay", "오류 수정")).thenReturn(1);
        service.cancel(user, 7L, 1, new ReasonRequest("오류 수정"), CANCEL);
        verify(store).cancel("C001", 7L, 1, "pay", "오류 수정");

        when(store.journal("C001", 7L, 1)).thenReturn(Optional.of(journal(1, "CANCELLED")));
        assertThatThrownBy(() -> service.cancel(user, 7L, 1, new ReasonRequest("오류 수정"), CANCEL))
                .hasMessageContaining("이미 취소");
    }

    @Test
    void 조회와_내려받기는_대장_사원마다_조회_로그를_남기고_확정본이_바뀌면_재생성_필요를_알린다() {
        confirmed(fullRules("ENTER"), List.of(new Journal(7L, 1, 1, "GENERATED", PAY_DATE, null, null, 1L, 1L, 0, null,
                "pay", LocalDateTime.now(), null, null, null)));
        var v = service.view(user, 7L, "/api/pay-runs/7/journals");
        assertThat(v.activeStale()).isTrue();
        assertThat(v.draft().ok()).isTrue();
        verify(logs).logEach(eq(user), eq(List.of(1L, 2L)), any(), eq(com.glassehr.auth.PrivacyAccessLog.Action.VIEW),
                eq("/api/pay-runs/7/journals"));

        when(ledger.emps("C001", 7L, 2)).thenReturn(EMPS);
        service.export(user, 7L, 1, "/e");
        verify(logs).logEach(eq(user), eq(List.of(1L, 2L)), any(),
                eq(com.glassehr.auth.PrivacyAccessLog.Action.DOWNLOAD), eq("/e"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 조회는_초안과_이전_활성_및_취소_전표의_사원을_중복_없이_기록한다(boolean active) {
        Journal old = new Journal(7L, 2, 1, "GENERATED", PAY_DATE, null, null, 1, 1, 1, null, "pay", null, null, null, null);
        Journal cancelled = new Journal(7L, 1, 1, "CANCELLED", PAY_DATE, null, null, 1, 1, 1, null, "pay", null,
                "pay", LocalDateTime.now(), "정정");
        confirmed(fullRules("ENTER"), active ? List.of(old, cancelled) : List.of(cancelled));
        when(ledger.emps("C001", 7L, 1)).thenReturn(List.of(EMPS.get(0), emp(3L, "S3", "지점", 30L, "팀", 1, 0, 0)));

        service.view(user, 7L, JOURNALS);

        verify(ledger).emps("C001", 7L, 1);
        verify(logs).logEach(user, List.of(1L, 2L, 3L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, JOURNALS);
    }

    @Test
    void 취소는_최신_초안과_무관하게_취소한_전표의_확정본만_기록한다() {
        confirmed(fullRules("ENTER"), List.of());
        Journal old = new Journal(7L, 1, 1, "GENERATED", PAY_DATE, null, null, 1, 1, 1, null, "pay", null, null, null, null);
        when(store.journal("C001", 7L, 1)).thenReturn(Optional.of(old));
        when(store.cancel("C001", 7L, 1, "pay", "오류 수정")).thenReturn(1);
        when(ledger.emps("C001", 7L, 1)).thenReturn(List.of(emp(3L, "S3", "지점", 30L, "팀", 1, 0, 0)));

        service.cancel(user, 7L, 1, new ReasonRequest("오류 수정"), CANCEL);

        verify(logs).logEach(user, List.of(3L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, CANCEL);
    }

    // ---- 기준 검증 ----

    private SaveRequest req(String kind, String item, String debit, String credit, String unit) {
        return new SaveRequest(kind, item, debit, "이름", credit, "이름", unit, FROM, null);
    }

    @Test
    void 기준의_차대_구분은_항목_구분에_맞아야_한다() {
        when(store.rules("C001")).thenReturn(List.of());
        assertThat(service.validate("C001", 0L, req("PAY", "BASE", "801", null, "ENTER")).debitAccount()).isEqualTo("801");
        assertThat(service.validate("C001", 0L, req("EMPLOYER", "HEALTH", "811", "262", "COST")).creditAccount())
                .isEqualTo("262");
        assertThat(service.validate("C001", 0L, req("DEDUCT", "SYS.INCOME_TAX", null, "254", "SITE")).unit())
                .isEqualTo("SITE");
        assertThatThrownBy(() -> service.validate("C001", 0L, req("PAY", "BASE", "801", "253", "ENTER")))
                .hasMessageContaining("차변 계정과목만");
        assertThatThrownBy(() -> service.validate("C001", 0L, req("EMPLOYER", "HEALTH", "811", null, "ENTER")))
                .hasMessageContaining("모두");
        assertThatThrownBy(() -> service.validate("C001", 0L, req("NET", "BASE", null, "253", "ENTER")))
                .hasMessageContaining("급여항목 코드");
        assertThatThrownBy(() -> service.validate("C001", 0L, req("PAY", "BASE", "801", null, "DEPT")))
                .hasMessageContaining("집계 단위");
        assertThatThrownBy(() -> service.validate("C001", 0L, req("PAY", "BASE", "80 1", null, "ENTER")))
                .hasMessageContaining("영문");
    }

    @Test
    void 같은_항목_기준은_기간이_겹치면_409() {
        Rule existing = new Rule(5L, "PAY", "BASE", "801", null, null, null, "ENTER", FROM, LocalDate.of(2026, 6, 30));
        when(store.rules("C001")).thenReturn(List.of(existing));
        assertThatThrownBy(() -> service.validate("C001", 0L, new SaveRequest("PAY", "BASE", "802", null, null, null,
                "ENTER", LocalDate.of(2026, 6, 30), null))).hasMessageContaining("겹치는");
        assertThat(service.validate("C001", 0L, new SaveRequest("PAY", "BASE", "802", null, null, null, "ENTER",
                LocalDate.of(2026, 7, 1), null)).debitAccount()).isEqualTo("802");
        // 자기 자신은 겹침에서 뺀다
        assertThat(service.validate("C001", 5L, req("PAY", "BASE", "803", null, "ENTER")).debitAccount()).isEqualTo("803");
    }

    // ---- 권한 ----

    @Test
    void 모든_API는_급여_모듈과_급여_담당_권한이_필요하고_금액_조회는_조회_로그_대상이다() throws Exception {
        assertThat(PayJournalController.class.getAnnotation(RequiresModule.class).value()).isEqualTo(TenantModules.PAYROLL);
        for (Method m : PayJournalController.class.getDeclaredMethods()) {
            boolean api = m.isAnnotationPresent(GetMapping.class) || m.isAnnotationPresent(PostMapping.class)
                    || m.isAnnotationPresent(PutMapping.class) || m.isAnnotationPresent(DeleteMapping.class);
            if (!api) continue;
            if (m.getReturnType() == Journal.class) {
                PrivacyAudit audit = m.getAnnotation(PrivacyAudit.class);
                assertThat(audit.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
                assertThat(audit.action()).isEqualTo(PrivacyAccessLog.Action.VIEW);
            }
            assertThat(m.getAnnotation(RequiresPermission.class).value()).as(m.getName()).contains(Permission.PAYROLL_CLOSE);
        }
        assertThat(PayJournalController.class.getMethod("view", long.class, AuthUser.class,
                jakarta.servlet.http.HttpServletRequest.class).isAnnotationPresent(PrivacyAudit.class)).isTrue();
        assertThat(PayJournalController.class.getMethod("export", long.class, int.class, AuthUser.class,
                jakarta.servlet.http.HttpServletRequest.class).isAnnotationPresent(PrivacyAudit.class)).isTrue();
    }
}
