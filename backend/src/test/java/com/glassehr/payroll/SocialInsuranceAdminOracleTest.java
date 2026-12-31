package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 4대보험 요율 조회 SQL(LIKE ESCAPE·반개구간)과 사업장 산재보험료율 저장·기준일 조회. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class SocialInsuranceAdminOracleTest {

    @Autowired
    private SocialInsuranceAdminService service;

    @Autowired
    private AccidentRateStore store;

    @Autowired
    private InsuranceNoticeStore notices;

    @Autowired
    private InsuranceLedgerService ledger;

    @Autowired
    private InsuranceReconciliation reconciliation;

    @Autowired
    private InsuranceLedgerStore ledgerStore;

    @Autowired
    private JdbcTemplate jdbc;

    private final AuthUser user = new AuthUser("T001", "C001", "C001", "it-pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    @Test
    void 요율_조회는_보험_항목만_보험_순서로_돌려준다() {
        // 보험 시드가 없는 CI에서도 정렬과 필터를 검증한다.
        for (String code : java.util.List.of("HEALTH_IT_ADMIN", "NATIONAL_PENSION_IT_ADMIN", "OTHER_IT_ADMIN")) {
            jdbc.update("INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis) VALUES (?, ?, ?, ?)",
                    code, "IT 가상 항목", "PERCENT", "테스트용 근거");
        }
        var v = service.rates(user, LocalDate.of(2026, 6, 1));
        assertThat(v.rates()).isNotEmpty();
        assertThat(v.rates()).extracting(SocialInsuranceAdminService.RateView::itemCode)
                .containsSubsequence("NATIONAL_PENSION_IT_ADMIN", "HEALTH_IT_ADMIN").doesNotContain("OTHER_IT_ADMIN");
        assertThat(v.rates()).extracting(SocialInsuranceAdminService.RateView::group)
                .doesNotContain("OTHER").first().isEqualTo("NATIONAL_PENSION");
    }

    @Test
    void 사업장_산재보험료율을_넣고_기준일에_찾는다() {
        String site = store.sites("C001").get(0).siteCode();
        var row = service.createAccident(user, new SocialInsuranceAdminService.AccidentRequest(site, "IT-1", "IT 가상 업종",
                new BigDecimal("7.5"), new BigDecimal("0.6"), LocalDate.of(2090, 1, 1), LocalDate.of(2090, 12, 31), null));
        assertThat(row.totalRate()).isEqualByComparingTo("8.1");
        assertThat(store.effective("C001", LocalDate.of(2090, 6, 1))).containsKey(site);
        assertThat(store.effective("C001", LocalDate.of(2091, 1, 1))).doesNotContainKey(site);
        assertThat(store.employeeSites("C001")).isNotNull();
    }

    @Test
    void 공단_고지_금액은_같은_귀속월_사원_보험이면_바꾸고_합계를_낸다() {
        jdbc.update("""
                INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,
                    job_description, hire_date, employment_type_code)
                VALUES ('C001', 'S01-1903-479', 'S01', '고지예시', 'M', DATE '1880-01-01', '가상시 예시구',
                    '시험', DATE '1903-01-01', 'REGULAR')
                """);
        long emp = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = 'C001' AND emp_no = 'S01-1903-479'",
                Long.class);
        java.time.YearMonth m = java.time.YearMonth.of(2090, 1);
        long id = notices.upsert("C001", m, emp, "HEALTH", 100L, 100L, "it");
        assertThat(notices.upsert("C001", m, emp, "HEALTH", 200L, 150L, "it")).isEqualTo(id);
        assertThat(notices.list("C001", m)).singleElement()
                .isEqualTo(new InsuranceNoticeStore.Notice(id, emp, "S01-1903-479", "고지예시", "HEALTH", 200L, 150L));
        assertThat(notices.totals("C001", m)).singleElement().satisfies(t -> {
            assertThat(t.employeeAmount()).isEqualTo(200L);
            assertThat(t.employerAmount()).isEqualTo(150L);
        });
        assertThat(notices.byEmployee("C001", m).get(emp).get("HEALTH")).containsExactly(200L, 150L);
        assertThat(notices.deleteMonth("C001", m)).isEqualTo(1);
    }

    @Test
    void 한달에_확정과_지급_차수를_각각_한번만_읽고_계산중은_제외한다() {
        jdbc.update("""
                INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,
                    job_description, hire_date, employment_type_code)
                VALUES ('C001', 'S01-1903-502', 'S01', '자격예시', 'M', DATE '1880-01-01', '가상시 예시구',
                    '시험', DATE '1903-01-01', 'REGULAR')
                """);
        long emp = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd='C001' AND emp_no='S01-1903-502'",
                Long.class);
        assertThat(ledgerStore.members("C001", LocalDate.of(2090, 2, 1)))
                .anyMatch(m -> m.empId() == emp && "S01".equals(m.siteCode()));
        int seq = 0;
        for (var stage : java.util.List.of("PAID", "CONFIRMED", "CALCULATED")) {
            jdbc.update("INSERT INTO pay_run (enter_cd,pay_month,run_seq,run_kind,run_name,pay_date,created_by,stage)"
                    + " VALUES ('C001','209002',?,'OTHER','예시',DATE '2090-02-25','it-pay',?)", ++seq, stage);
            long run = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd='C001' AND pay_month='209002'"
                    + " AND run_seq=?", Long.class, seq);
            jdbc.update("INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date)"
                    + " VALUES ('C001',?,?,DATE '1903-01-01')", run, emp);
            jdbc.update("INSERT INTO pay_result (enter_cd,run_id,emp_id,gross,taxable,nontax,calc_version,calculated_by,"
                    + "income_tax,local_tax) VALUES ('C001',?,?,1000,1000,0,1,'it-pay',0,0)", run, emp);
            jdbc.update("INSERT INTO pay_result_insurance (enter_cd,run_id,emp_id,insurance,base_applied,premium,"
                    + "settle_amount,employee_amount,employer_amount,basis_text)"
                    + " VALUES ('C001',?,?,'HEALTH',0,100,-20,80,120,'예시')", run, emp);
        }
        var month = java.time.YearMonth.of(2090, 2);
        notices.upsert("C001", month, emp, "HEALTH", 200, 240, "it");
        notices.upsert("C001", month, emp, "HEALTH", 180, 240, "it");
        reconciliation.save(user, month, "HEALTH", new InsuranceReconciliation.Review(emp, "DONE", "확인"));
        var detail = reconciliation.rows("C001", month, "HEALTH");
        assertThat(detail).singleElement().satisfies(row -> {
            assertThat(row.employee()).isEqualTo(160);
            assertThat(row.settlement()).isEqualTo(-40);
            assertThat(row.noticeEmployee()).isEqualTo(180);
            assertThat(row.employeeDiff()).isEqualTo(-20);
            assertThat(row.employerDiff()).isZero();
            assertThat(row.status()).isEqualTo("DONE");
        });
        assertThat(reconciliation.rows("C002", month, "HEALTH")).isEmpty();
        var rows = ledgerStore.premiums("C001", emp);
        assertThat(rows).extracting(InsuranceLedgerStore.Premium::runSeq).containsExactly(1, 2);
        assertThat(rows).allMatch(p -> p.month().equals("2090-02") && p.employee() == 80
                && p.employer() == 120 && p.settlement() == -20);
        assertThat(ledgerStore.premiums("C002", emp)).isEmpty();

        // 월말 자격이 있어도 취득월 미부과로 계산된 보험은 고지가 없어도 정상이다.
        jdbc.update("INSERT INTO pay_emp_insurance (enter_cd,emp_id,insurance,status,event_date,effective_from,created_by)"
                + " VALUES ('C001',?,'NATIONAL_PENSION','ACQUIRED',DATE '2090-02-10',DATE '2090-02-10','it')", emp);
        jdbc.update("INSERT INTO pay_result_insurance (enter_cd,run_id,emp_id,insurance,base_applied,premium,"
                + "settle_amount,employee_amount,employer_amount,exempt_yn,basis_text)"
                + " VALUES ('C001',?,?,'NATIONAL_PENSION',0,0,0,0,0,'N','취득월 미부과(10일 취득)')", rows.get(0).runId(), emp);
        assertThat(reconciliation.rows("C001", month, "NATIONAL_PENSION")).singleElement()
                .satisfies(row -> assertThat(row.missingNotice()).isFalse());

        // 자격 이력만으로도 퇴직자가 조회되므로 앞선 미부과 검증용 자격 한 건을 정리한다.
        assertThat(jdbc.update("DELETE FROM pay_emp_insurance WHERE enter_cd = 'C001' AND emp_id = ?"
                + " AND insurance = 'NATIONAL_PENSION' AND effective_from = DATE '2090-02-10'", emp)).isEqualTo(1);

        // 자격 등록 없이 보험료 결과만 있는 퇴직자도 통합 현황에서 한 번만 보여야 한다.
        jdbc.update("UPDATE employee SET retire_date = DATE '2090-02-28', retire_reason_code = 'VOLUNTARY',"
                + " record_retention_until = DATE '2093-02-28' WHERE enter_cd = 'C001' AND emp_id = ?", emp);
        LocalDate afterRetirement = LocalDate.of(2090, 3, 1);
        assertThat(ledgerStore.members("C001", afterRetirement)).filteredOn(m -> m.empId() == emp).hasSize(1);
        for (var row : rows) {
            jdbc.update("UPDATE pay_run SET stage = 'CALCULATED' WHERE enter_cd = 'C001' AND run_id = ?", row.runId());
        }
        assertThat(ledgerStore.members("C001", afterRetirement)).noneMatch(m -> m.empId() == emp);
    }

    @Test
    void 예수금_조회와_고지_총액_저장_SQL() {
        java.time.YearMonth m = java.time.YearMonth.of(2090, 2);
        var v = ledger.saveRemits(user, m, java.util.List.of(new InsuranceLedgerService.RemitRequest("HEALTH", 1000L, "it")));
        assertThat(v.rows()).singleElement().satisfies(r -> {
            assertThat(r.noticeTotal()).isEqualTo(1000L);
            assertThat(r.diff()).isEqualTo(-1000L);
        });
        assertThat(ledgerStore.deptCostCenters("C001", m.atEndOfMonth())).isNotNull();
        assertThat(ledgerStore.empSums("C001", m)).isEmpty();
        ledger.saveRemits(user, m, java.util.List.of(new InsuranceLedgerService.RemitRequest("HEALTH", null, null)));
        assertThat(ledgerStore.remitsUpTo("C001", m)).noneMatch(r -> r.month().equals("209002"));
    }
}
