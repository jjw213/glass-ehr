package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PaySlipService.PublishRequest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 임금명세서 공개·본인 조회·PDF·열람 기록(#421)을 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 가짜 법인·사원·귀속월(2099년)이며 각 테스트는 롤백한다. 금액은 시험용 가짜 값이다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PaySlipOracleTest {

    private static final String ENTER = "ZZPS1";

    @Autowired
    private PaySlipService service;

    @Autowired
    private PayLedgerStore ledger;

    @Autowired
    private PaySlipStore store;

    @Autowired
    private JdbcTemplate jdbc;

    private long runId;
    private long empId;
    private long otherEmp;

    @BeforeEach
    void company() {
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, 'IT 명세서 법인(예시)', '0000000421', 'Y', 0, 'T001')", ENTER);
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", ENTER);
        empId = emp("S01-1903-421", "예시사원명세");
        otherEmp = emp("S01-1903-422", "예시사원다른");
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES (?, '209903', 1, 'REGULAR', 'IT 3월 정기', DATE '2099-03-25', 'it-pay')", ENTER);
        runId = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = ?", Long.class, ENTER);
        confirm(1);
        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
    }

    private long emp(String no, String name) {
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, ?, 'S01', ?, 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", ENTER, no, name);
        return jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_no = ?", Long.class,
                ENTER, no);
    }

    /** 본인(empId)만 들어간 확정본. */
    private void confirm(int no) {
        Head h = new Head(runId, no, "209903", "REGULAR", "IT 3월 정기", LocalDate.of(2099, 3, 25), 1L, 1, 1_000,
                100, 900, 50, "it-pay", null);
        Emp e = new Emp(empId, "S01-1903-421", "예시사원명세", LocalDate.of(1880, 1, 1), LocalDate.of(1903, 1, 1),
                null, "S01", "IT 본사(예시)", null, "IT 부서", "시험", 20, 9_600L, 60L, 0L, 0L, 1_000, 1_000, 0, 100,
                900, 50);
        ledger.insert(ENTER, h, List.of(e), List.of(new Line(empId, "PAY", "BASE", "기본급", 1_000, null, "월 기본급"),
                new Line(empId, "DEDUCT", "INCOME_TAX", "소득세", 100, null, "간이세액표"),
                new Line(empId, "EMPLOYER", "NP", "국민연금 회사 부담", 50, null, "보험 근거")));
    }

    private static AuthUser user(Long emp) {
        return new AuthUser("T001", ENTER, ENTER, emp == null ? "it-payroll" : "it-emp-" + emp, emp,
                Set.of(), Set.of(), Set.of(), "127.0.0.1");
    }

    @Autowired private PayItemStore items;
    @Autowired private PayExtResultService imports;
    @Autowired private PayExternalModeService modes;
    @Autowired private PayRunService runs;
    @Autowired private PayYearTotalService totals;

    @Autowired private InsuranceAdjustmentImport adjustmentImport;

    @Test
    void 명단_교체는_잔존_사원의_조정만_보존하고_계산_결과를_지운다() {
        var targets = new PayRunStore(jdbc);
        var adjusts = new PayRunAdjustStore(jdbc);
        var hire = LocalDate.of(1903, 1, 1);
        jdbc.update("UPDATE pay_run SET stage='INPUT' WHERE enter_cd=? AND run_id=?", ENTER, runId);
        targets.replaceTargets(ENTER, runId, List.of(
                new PayRunStore.Target(empId, hire, null, false, false, false),
                new PayRunStore.Target(otherEmp, hire, null, false, false, false)));
        adjusts.upsert(ENTER, runId, empId, "BASE", 1000, "유지", "it-pay");
        var retained = adjusts.list(ENTER, runId);
        adjusts.upsert(ENTER, runId, otherEmp, "BASE", 2000, "제외", "it-pay");
        jdbc.update("INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by)"
                + " VALUES (?,?,?,0,0,0,1,'it-pay')", ENTER, runId, empId);

        var updated = new PayRunStore.Target(empId, hire, null, false, false, true);
        targets.replaceTargets(ENTER, runId, List.of(updated));

        assertThat(targets.targets(ENTER, runId)).containsExactly(updated);
        assertThat(adjusts.list(ENTER, runId)).isEqualTo(retained);
        assertThat(targets.hasResults(ENTER, runId)).isFalse();
    }

    @Test
    void 외부_4월_확정분이_내부_5월_분납으로_이어진다() {
        var april = java.time.YearMonth.of(2099, 4);
        var may = april.plusMonths(1);
        var calc = new PayCalcStore(jdbc);
        var store = new PayRunStore(jdbc);
        var admin = user(null);
        items.insert(ENTER, new PayItemStore.Row(0, "BASE", "기본급", "PAY", "TAXABLE", null, true, true,
                false, true, april.atDay(1), null), "it-pay");
        for (var month : List.of(april, may)) {
            jdbc.update("""
                    INSERT INTO pay_run (enter_cd,pay_month,run_seq,run_kind,run_name,pay_date,created_by,targets_loaded_at)
                    VALUES (?,?,1,'REGULAR','예시 정기',?,'it-pay',SYSTIMESTAMP)
                    """, ENTER, month.format(PayRunStore.YYYYMM), java.sql.Date.valueOf(month.atDay(25)));
            store.syncRegularStage(ENTER, month, "CALCULATED", "it-pay");
        }
        jdbc.update("""
                INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date)
                SELECT enter_cd,run_id,?,DATE '1903-01-01' FROM pay_run WHERE enter_cd=? AND pay_month IN ('209904','209905')
                """, empId, ENTER);
        long external = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd=? AND pay_month='209904'", Long.class, ENTER);
        long internal = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd=? AND pay_month='209905'", Long.class, ENTER);
        adjustmentImport.apply(ENTER, new InsuranceAdjustmentImport.Item("IT-504", "ANNUAL", empId, "209904",
                LocalDate.of(2098,1,1), LocalDate.of(2098,12,31), "HEALTH", "EMPLOYEE",
                250, "2099-04:150|2099-05:100"), admin.toActor());
        for (String code : List.of("BASE", "SYS.HEALTH")) {
            imports.saveItemMap(admin, new PayExtResultService.MapRequest(code, code, false));
        }
        var batch = imports.upload(admin, external, "example.csv",
                ("사번,BASE,SYS.HEALTH,지급합계,공제합계,실지급액\n"
                + "S01-1903-421,1000,200,1000,200,800").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var due = imports.recon(admin, external, batch.batchId()).installments().getFirst();
        assertThat(due.referenceNo()).isEqualTo("IT-504");
        modes.change(admin, external, new PayExternalModeService.Change("EXTERNAL", batch.batchId(),
                List.of(new PayExternalModeService.Decision(due.sourceId(), 1, 150, true))));
        assertThat(calc.adjustments(ENTER, may).getFirst().paidCount()).isZero();
        store.checkSettlementOrder(ENTER, april, true);
        store.syncRegularStage(ENTER, april, "CONFIRMED", "it-pay");
        var postings = InsuranceAdjustment.apply(calc.adjustments(ENTER, may), may, false, Set.of(),
                new java.util.ArrayList<>(), new java.util.ArrayList<>());
        assertThat(postings.getFirst().payment().amount()).isEqualTo(100);
        jdbc.update("INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by)"
                + " VALUES (?,?,?,0,0,0,1,'it-pay')", ENTER, internal, empId);
        calc.insertAdjustments(ENTER, internal, postings);
        assertThat(calc.employeeAdjustmentPosted(ENTER, internal, empId, "HEALTH")).isEqualTo(100L);
        store.checkSettlementOrder(ENTER, may, true);
        store.syncRegularStage(ENTER, may, "CONFIRMED", "it-pay");
        assertThat(calc.adjustments(ENTER, may.plusMonths(1))).isEmpty();
        assertThatThrownBy(() -> store.checkSettlementOrder(ENTER, april, false))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 정산_일정_누락은_내부_계산_확정만_막는다() {
        var month = java.time.YearMonth.of(2099, 3);
        var store = new PayRunStore(jdbc);
        store.syncRegularStage(ENTER, month, "CALCULATED", "it-pay");
        adjustmentImport.apply(ENTER, new InsuranceAdjustmentImport.Item("IT-504", "ANNUAL", empId, "209903",
                LocalDate.of(2098,1,1), LocalDate.of(2098,12,31), "HEALTH", "EMPLOYEE",
                250, "2099-03:250"), user(null).toActor());
        jdbc.update("INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date) VALUES (?,?,?,DATE '1903-01-01')",
                ENTER, runId, empId);
        jdbc.update("INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by)"
                + " VALUES (?,?,?,0,0,0,1,'it-pay')", ENTER, runId, empId);

        assertThatThrownBy(() -> store.checkSettlementOrder(ENTER, month, true))
                .isInstanceOf(PayrollInputException.class).hasMessageContaining("반영되지 않은 보험 정산 일정");
        jdbc.update("UPDATE pay_run SET calc_mode='EXTERNAL' WHERE enter_cd=? AND run_id=?", ENTER, runId);
        store.checkSettlementOrder(ENTER, month, true);
    }

    @Test
    void 확정일정_재업로드와_부분반영_재계산_취소() {
        var month = java.time.YearMonth.of(2099, 3);
        var calc = new PayCalcStore(jdbc);
        var item = new InsuranceAdjustmentImport.Item("IT-504", "ANNUAL", empId, "209903",
                LocalDate.of(2098,1,1), LocalDate.of(2098,12,31), "HEALTH", "EMPLOYEE",
                250, "2099-03:N150|2099-05:100");
        adjustmentImport.apply(ENTER, item, user(null).toActor());
        assertThatThrownBy(() -> adjustmentImport.apply(ENTER, item, user(null).toActor()))
                .isInstanceOf(PayrollInputException.class);
        jdbc.update("INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date) VALUES (?,?,?,DATE '1903-01-01')",
                ENTER, runId, empId);
        for (int i=0; i<2; i++) {
            calc.deleteRun(ENTER, runId);
            jdbc.update("INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by)"
                    + " VALUES (?,?,?,0,0,0,1,'it-pay')", ENTER, runId, empId);
            var source = calc.adjustments(ENTER, month).get(0);
            calc.insertAdjustments(ENTER, runId, List.of(new InsuranceAdjustment.Posting(source, source.plan().get(0))));
            assertThat(adjustmentImport.history(ENTER, month)).extracting(InsuranceAdjustmentImport.History::balance)
                    .containsExactly(100L);
            assertThat(calc.adjustments(ENTER, month.plusMonths(1))).extracting(InsuranceAdjustment::paidCount)
                    .containsExactly(1);
        }
        assertThat(jdbc.queryForObject("SELECT scheduled FROM pay_ins_installment_plan WHERE enter_cd=? AND installment_no=2",
                Long.class, ENTER)).isEqualTo(100L);
        new PayRunStore(jdbc).syncRegularStage(ENTER, month, "CALCULATED", "it-pay");
        assertThat(adjustmentImport.history(ENTER, month)).extracting(InsuranceAdjustmentImport.History::balance)
                .containsExactly(250L);
        assertThat(calc.adjustments(ENTER, month.plusMonths(1))).extracting(InsuranceAdjustment::paidCount)
                .containsExactly(0);
    }

    @Test
    void 같은_정산_경고도_사원별로_점검한다() {
        for (long id : List.of(empId, otherEmp)) {
            jdbc.update("INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date) VALUES (?,?,?,DATE '1903-01-01')",
                    ENTER, runId, id);
            jdbc.update("INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by)"
                    + " VALUES (?,?,?,0,0,0,1,'it-pay')", ENTER, runId, id);
            jdbc.update("INSERT INTO pay_result_warning (enter_cd,run_id,emp_id,seq,warn_code,message)"
                    + " VALUES (?,?,?,1,'LEAVE_BALANCE','퇴직 정산 확인 필요')", ENTER, runId, id);
        }
        assertThat(new PayRunStore(jdbc).settlementChecks(ENTER, runId)).extracting(PayRunService.Check::message)
                .containsExactly("S01-1903-421 예시사원명세 · 퇴직 정산 확인 필요", "S01-1903-422 예시사원다른 · 퇴직 정산 확인 필요");
    }

    @Autowired private PayLedgerService ledgerService;

    @Test
    void 부족액_이월_확정_부분회수_재계산_취소() {
        var calc = new PayCalcStore(jdbc);
        var store = new PayRunStore(jdbc);
        var month = java.time.YearMonth.of(2099, 4);
        jdbc.update("INSERT INTO pay_run (enter_cd,pay_month,run_seq,run_kind,run_name,pay_date,created_by)"
                + " VALUES (?, '209904',1,'REGULAR','IT 4월 정기',DATE '2099-04-25','it-pay')", ENTER);
        long next = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd=? AND pay_month='209904'", Long.class, ENTER);
        String result = "INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by)"
                + " VALUES (?,?,?,0,0,0,1,'it-pay')";
        for (long id : List.of(runId, next)) {
            jdbc.update("INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date) VALUES (?,?,?,DATE '1903-01-01')",
                    ENTER, id, empId);
            jdbc.update(result, ENTER, id, empId);
        }
        store.syncRegularStage(ENTER, month.minusMonths(1), "CALCULATED", "it-pay");
        var run = store.find(ENTER, runId).orElseThrow();
        calc.insertDeductions(ENTER, runId, List.of(new PayCalcStore.DeductRow(empId, "A", "일반", 101, "원장", List.of())));
        assertThatThrownBy(() -> ledgerService.confirm(ENTER, run, "it-pay")).hasMessageContaining("실지급");
        calc.defer(ENTER, runId, empId, month.atDay(1).minusDays(1), new DeductionCarry.Reduction("A", 101, 2));
        assertThat(calc.deductions(ENTER, runId).get(0).amount()).isZero();
        assertThat(calc.debts(ENTER, month)).isEmpty();
        ledgerService.confirm(ENTER, run, "it-pay");
        store.syncRegularStage(ENTER, month.minusMonths(1), "CONFIRMED", "it-pay");
        assertThatThrownBy(() -> store.checkSettlementOrder(ENTER, month, true)).hasMessageContaining("다시 계산");
        var debt = calc.debts(ENTER, month).get(0);
        assertThat(debt.scheduled()).isEqualTo(50);
        for (int i = 0; i < 2; i++) {
            calc.deleteRun(ENTER, next);
            jdbc.update(result, ENTER, next, empId);
            calc.recover(ENTER, next, new DeductionCarry.Movement(debt, 0, 30, 1));
        }
        store.checkSettlementOrder(ENTER, month, true);
        store.syncRegularStage(ENTER, month, "CONFIRMED", "it-pay");
        assertThat(calc.debts(ENTER, month.plusMonths(1)).get(0).balance()).isEqualTo(71);
        assertThat(calc.carryBalances(ENTER, next)).containsEntry(empId, 71L);
        assertThat(calc.carryBalances("OTHER", next)).isEmpty();
        assertThatThrownBy(() -> store.checkSettlementOrder(ENTER, month.minusMonths(1), false))
                .isInstanceOf(PayrollInputException.class);
        store.syncRegularStage(ENTER, month, "CALCULATED", "it-pay");
        store.syncRegularStage(ENTER, month, "INPUT", "it-pay");
        assertThat(calc.carryBalances(ENTER, next)).isEmpty();
        assertThat(calc.debts(ENTER, month.plusMonths(1)).get(0).balance()).isEqualTo(101);

        // 결과를 지워도(조정 무효화) 계산 버전은 pay_run 에 남아 다음 계산이 1로 돌아가지 않는다.
        long v = calc.nextVersion(ENTER, next);
        calc.deleteRun(ENTER, next);
        assertThat(calc.nextVersion(ENTER, next)).isEqualTo(v + 1);
    }

    @Test
    void 정산_재계산과_확정취소는_해당_차수_잔액만_되돌린다() {
        var calc = new PayCalcStore(jdbc);
        var runs = new PayRunStore(jdbc);
        var month = java.time.YearMonth.of(2099, 4);
        var leave = new LeaveSettlement.Leave(empId, 7, "HEALTH", month.minusMonths(1).atDay(1),
                month.atDay(1).minusDays(1), true, null);
        jdbc.update("INSERT INTO pay_run (enter_cd,pay_month,run_seq,run_kind,run_name,pay_date,created_by)"
                + " VALUES (?, '209904',1,'REGULAR','IT 4월 정기',DATE '2099-04-25','it-pay')", ENTER);
        long next = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd=? AND pay_month='209904'", Long.class, ENTER);
        for (long id : List.of(runId, next)) {
            jdbc.update("INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date) VALUES (?,?,?,DATE '1903-01-01')",
                    ENTER, id, empId);
        }
        String result = "INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by)"
                + " VALUES (?,?,?,0,0,0,1,'it-pay')";
        jdbc.update(result, ENTER, runId, empId);
        calc.insertMovements(ENTER, runId, List.of(new LeaveSettlement.Movement(leave, "HEALTH", "EMPLOYEE",
                100, 0, 0, 0, 0, 0, 0, 100)));
        for (int i = 0; i < 2; i++) {
            calc.deleteRun(ENTER, next);
            jdbc.update(result, ENTER, next, empId);
            calc.insertMovements(ENTER, next, List.of(new LeaveSettlement.Movement(leave, "HEALTH", "EMPLOYEE",
                    0, 100, 100, 0, 1, 1, 100, 0)));
        }
        runs.checkSettlementOrder(ENTER, month, true);
        runs.syncRegularStage(ENTER, month, "CONFIRMED", "it-pay");
        assertThat(calc.balances(ENTER, month.plusMonths(1))).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pay_ins_installment_plan WHERE enter_cd=?", Integer.class, ENTER)).isOne();
        assertThatThrownBy(() -> runs.checkSettlementOrder(ENTER, month.minusMonths(1), false))
                .isInstanceOf(PayrollInputException.class);
        runs.syncRegularStage(ENTER, month, "CALCULATED", "it-pay");
        assertThat(calc.balances(ENTER, month.plusMonths(1))).extracting(LeaveSettlement.Prior::balance).containsExactly(100L);
    }

    @Test
    void 외부_확정과_명세서_본인조회_내부_달과_연간누계_되돌리기() {
        var admin = new AuthUser("T001", ENTER, ENTER, "it-payroll", null, Set.of(),
                Set.of(com.glassehr.auth.Permission.PAYROLL_CLOSE, com.glassehr.auth.Permission.PAYROLL_CLOSE_REVERT),
                Set.of(), "127.0.0.1");
        items.insert(ENTER, new PayItemStore.Row(0, "BASE", "기본급", "PAY", "TAXABLE", null, true, true,
                false, true, LocalDate.of(2099, 1, 1), null), "it-pay");
        jdbc.update("INSERT INTO pay_run (enter_cd,pay_month,run_seq,run_kind,run_name,pay_date,created_by,targets_loaded_at)"
                + " VALUES (?, '209904',1,'OTHER','예시 외부',DATE '2099-04-25','it-pay',SYSTIMESTAMP)", ENTER);
        long id = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd=? AND pay_month='209904'", Long.class, ENTER);
        for (long target : List.of(runId, id)) {
            jdbc.update("INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date) VALUES (?,?,?,DATE '1903-01-01')",
                    ENTER, target, empId);
        }
        jdbc.update("INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by,"
                + "income_tax,local_tax) VALUES (?,?,?,1000,1000,0,1,'it-pay',90,10)", ENTER, runId, empId);
        jdbc.update("INSERT INTO pay_result_insurance (enter_cd,run_id,emp_id,insurance,base_applied,premium,"
                + "employee_amount,employer_amount,basis_text) VALUES (?,?,?,'HEALTH',0,4,4,0,'예시')", ENTER, runId, empId);
        for (String code : List.of("BASE", "SYS.INCOME_TAX", "SYS.LOCAL_TAX", "SYS.HEALTH")) {
            imports.saveItemMap(admin, new PayExtResultService.MapRequest(code, code, false));
        }
        var batch = imports.upload(admin, id, "example.csv",
                ("사번,BASE,SYS.INCOME_TAX,SYS.LOCAL_TAX,SYS.HEALTH,지급합계,공제합계,실지급액,계산방법,근로일수,근로분,연장분,야간분,휴일분\n"
                + "S01-1903-421,100,3,1,5,100,9,91,월 고정,20,9600,60,0,0").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(modes.change(admin, id, new PayExternalModeService.Change("EXTERNAL", batch.batchId())).stage())
                .isEqualTo("CALCULATED");
        runs.advance(admin, id, "CALCULATED");
        service.publish(admin, id, new PublishRequest(null, false));
        var slip = service.mySlip(user(empId), id);
        assertThat(slip.net()).isEqualTo(91);
        assertThat(slip.pays().get(0).basis()).isEqualTo("월 고정");
        assertThat(slip.overtimeMin()).isEqualTo(60);
        assertThat(service.mine(user(otherEmp))).isEmpty();
        var year = totals.totals(ENTER, empId, 2099);
        assertThat(year.bySource()).extracting(PayYearTotalService.Total::source)
                .containsExactlyInAnyOrder(PayYearTotalService.Source.CALC, PayYearTotalService.Source.EXTERNAL);
        assertThat(year.sum().incomeTax()).isEqualTo(93);
        assertThat(year.sum().localTax()).isEqualTo(11);
        assertThat(year.sum().hiEmp()).isEqualTo(9);
        runs.revert(admin, id, "CONFIRMED", "예시 재검토");
        assertThat(service.mine(user(empId))).isEmpty();
        assertThat(totals.totals(ENTER, empId, 2099).sum().count()).isOne();
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Asia/Seoul"));
    }

    @Test
    void 공개_전에는_본인도_볼_수_없고_공개하면_본인만_본다() {
        AuthUser me = user(empId);
        assertThat(service.mine(me)).isEmpty();
        assertThatThrownBy(() -> service.mySlip(me, runId)).hasMessageContaining("찾을 수 없어요");

        service.publish(user(null), runId, new PublishRequest(null, false));
        assertThat(service.mine(me)).extracting(PaySlipService.MyItem::runId).containsExactly(runId);
        PaySlipService.Slip s = service.mySlip(me, runId);
        assertThat(s.pays()).extracting(PaySlipService.SlipLine::name).containsExactly("기본급");
        assertThat(s.deducts()).extracting(PaySlipService.SlipLine::name).containsExactly("소득세");
        assertThat(s.net()).isEqualTo(900);

        // 확정본에 없는 다른 사원, 사원이 아닌 계정, 다른 법인 세션 → 404
        assertThat(service.mine(user(otherEmp))).isEmpty();
        assertThatThrownBy(() -> service.mySlip(user(otherEmp), runId)).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.myPdf(user(otherEmp), runId)).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.mySlip(user(null), runId)).hasMessageContaining("찾을 수 없어요");
        AuthUser otherEnter = new AuthUser("T001", "ZZNONE", "ZZNONE", "x", empId, Set.of(), Set.of(), Set.of(),
                "127.0.0.1");
        assertThatThrownBy(() -> service.mySlip(otherEnter, runId)).hasMessageContaining("찾을 수 없어요");

        // 열람 현황: 본인 1명 열람
        PaySlipService.Status st = service.status(user(null), runId);
        assertThat(st.viewedCount()).isEqualTo(1);
        assertThat(st.views()).singleElement().satisfies(v -> {
            assertThat(v.empId()).isEqualTo(empId);
            assertThat(v.viewCount()).isEqualTo(1);
            assertThat(v.firstViewedAt()).isNotNull();
        });
        assertThat(st.publish().visible()).isTrue();
    }

    @Test
    void 공개_알림에는_금액과_자유입력_차수명이_없다() {
        service.publish(user(otherEmp), runId, null);
        String body = jdbc.queryForObject("SELECT body FROM msg_message WHERE enter_cd = ? AND msg_kind = ?"
                + " AND ref_id = ? AND sender_emp_id = ?", String.class, ENTER, PaySlipService.MSG_KIND, runId, otherEmp);
        assertThat(body).isEqualTo("2099년 3월 임금명세서를 급여명세서 화면에서 확인해 주세요.");
    }

    @Test
    void 예약_공개는_시각_전까지_안_보이고_취소하면_다시_안_보인다() {
        AuthUser me = user(empId);
        service.publish(user(null), runId, new PublishRequest(now().plusDays(1), false));
        assertThat(service.mine(me)).isEmpty();
        assertThat(service.status(user(null), runId).publish().visible()).isFalse();
        assertThatThrownBy(() -> service.myPdf(me, runId)).hasMessageContaining("찾을 수 없어요");
        assertThat(service.status(user(null), runId).viewedCount()).isZero();

        service.cancel(user(null), runId);
        store.publish(ENTER, runId, 1, now().minusMinutes(1), "it-payroll", now());
        assertThat(service.mine(me)).hasSize(1);
        service.cancel(user(null), runId);
        assertThat(service.mine(me)).isEmpty();
        assertThatThrownBy(() -> service.mySlip(me, runId)).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.cancel(user(null), runId)).hasMessageContaining("공개 중인 명세서가 없어요");
    }

    @Test
    void 확정을_되돌리거나_다시_확정하면_다시_공개하기_전까지_안_보인다() {
        AuthUser me = user(empId);
        service.publish(user(null), runId, null);
        assertThat(service.mine(me)).hasSize(1);
        service.mySlip(me, runId);
        assertThat(service.status(user(null), runId).viewedCount()).isOne();
        jdbc.update("UPDATE pay_run SET stage = 'CALCULATED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        assertThat(service.mine(me)).isEmpty();
        assertThatThrownBy(() -> service.publish(user(null), runId, null)).hasMessageContaining("확정한 차수만");

        confirm(2);
        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        assertThat(service.mine(me)).isEmpty();
        service.publish(user(null), runId, null);
        assertThat(service.mine(me)).hasSize(1);
        assertThat(service.status(user(null), runId).viewedCount()).isZero();
        assertThatThrownBy(() -> service.publish(user(null), runId, null)).hasMessageContaining("이미 공개한");
    }

    @Test
    void 빠진_기재사항이_있으면_확인해야_공개된다() {
        jdbc.update("UPDATE pay_ledger_line SET basis_text = NULL WHERE enter_cd = ? AND line_kind = 'PAY'", ENTER);
        assertThat(service.status(user(null), runId).checks()).extracting(PaySlipService.Check::code)
                .containsExactly("BASIS_MISSING");
        assertThatThrownBy(() -> service.publish(user(null), runId, new PublishRequest(null, false)))
                .hasMessageContaining("계산방법");
        service.publish(user(null), runId, new PublishRequest(null, true));
        assertThat(service.mine(user(empId))).hasSize(1);
    }

    @Test
    void PDF에_성명_항목별_금액_계산방법_공제_실지급액이_들어간다() throws Exception {
        service.publish(user(null), runId, null);
        PaySlipService.Pdf pdf = service.myPdf(user(empId), runId);
        try (PDDocument doc = Loader.loadPDF(pdf.bytes())) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("임 금 명 세 서", "예시사원명세", "S01-1903-421", "2099-03-25", "기본급", "1,000원",
                    "월 기본급", "소득세", "100원", "900원", "IT 명세서 법인(예시)").doesNotContain("국민연금 회사 부담");
        }
        assertThat(service.status(user(null), runId).views()).singleElement()
                .satisfies(v -> assertThat(v.viewCount()).isEqualTo(1));
    }
}
