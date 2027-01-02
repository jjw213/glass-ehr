package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 인건비 통계 조회(#516)를 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 가짜 법인·사원·귀속월(2099년)이며 각 테스트는 롤백한다. 금액은 시험용 가짜 값이다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PayLaborCostOracleTest {

    private static final String ENTER = "ZZLC1";

    @Autowired
    private PayLedgerStore ledger;

    @Autowired
    private PayLaborCostStore store;

    @Autowired
    private JdbcTemplate jdbc;

    private long empId;
    private long runId;

    @BeforeEach
    void company() {
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, 'IT 인건비 법인(예시)', '0000000516', 'Y', 0, 'T001')", ENTER);
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", ENTER);
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, 'S01-1903-516', 'S01', '예시사원인건비', 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", ENTER);
        empId = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, ENTER);
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES (?, '209903', 1, 'REGULAR', 'IT 3월 정기', DATE '2099-03-25', 'it-pay')", ENTER);
        runId = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = ?", Long.class, ENTER);
    }

    private Head head(int no, long gross) {
        return new Head(runId, no, "209903", "REGULAR", "IT 3월 정기", LocalDate.of(2099, 3, 25), 1L, 1, gross,
                100, gross - 100, 50, "it-pay", null);
    }

    private Emp emp(long gross) {
        return emp(gross, null, "IT 부서");
    }

    private Emp emp(long gross, Long deptId, String deptName) {
        return new Emp(empId, "S01-1903-516", "예시사원인건비", LocalDate.of(1880, 1, 1), LocalDate.of(1903, 1, 1), null,
                "S01", "IT 본사(예시)", deptId, deptName, "시험", null, null, null, null, null, gross, gross, 0, 100,
                gross - 100, 50);
    }

    private long dept(String code) {
        jdbc.update("INSERT INTO org_dept (enter_cd, dept_code, valid_from) VALUES (?, ?, DATE '2099-01-01')", ENTER, code);
        return jdbc.queryForObject("SELECT dept_id FROM org_dept WHERE enter_cd = ? AND dept_code = ?", Long.class, ENTER, code);
    }

    @Test
    void 다음달_전보와_부서명_변경_후에도_귀속월_부서로_확정하고_재확정한다() {
        long before = dept("ZZLC_A");
        long after = dept("ZZLC_B");
        jdbc.update("INSERT INTO org_dept_hist (enter_cd, dept_id, valid_from, valid_to, dept_name, change_type)"
                + " VALUES (?, ?, DATE '2099-01-01', DATE '2099-04-01', '예시 원부서', 'CREATE')", ENTER, before);
        jdbc.update("INSERT INTO org_dept_hist (enter_cd, dept_id, valid_from, dept_name, change_type)"
                + " VALUES (?, ?, DATE '2099-04-01', '예시 변경명', 'RENAME')", ENTER, before);
        jdbc.update("INSERT INTO org_dept_hist (enter_cd, dept_id, valid_from, dept_name, change_type)"
                + " VALUES (?, ?, DATE '2099-01-01', '예시 전보처', 'CREATE')", ENTER, after);
        jdbc.update("UPDATE employee SET current_dept_id = ? WHERE enter_cd = ? AND emp_id = ?", after, ENTER, empId);
        jdbc.update("""
                INSERT INTO hr_appointment (enter_cd, appt_no, appt_type_code, emp_id, effective_date,
                    before_dept_id, before_emp_status, after_dept_id, after_emp_status, reason, confirmed_yn, confirmed_at)
                VALUES (?, 'AP-2099-000517', 'TRANSFER', ?, DATE '2099-04-01',
                    ?, 'ACTIVE', ?, 'ACTIVE', '예시 전보', 'Y', SYSTIMESTAMP)
                """, ENTER, empId, before, after);
        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        Emp current = emp(1_000, after, "예시 전보처");
        for (int no = 1; no <= 2; no++) {
            ledger.insert(ENTER, head(no, 1_000), List.of(current), List.of());
            var row = store.ledgerRows(ENTER, "209903", "209903").getFirst();
            assertThat(row.confirmNo()).isEqualTo(no);
            assertThat(row.deptId()).isEqualTo(before);
            assertThat(row.deptName()).isEqualTo("예시 원부서");
        }
        assertThat(store.currentOrg(ENTER).get(empId).deptId()).isEqualTo(after);
    }

    @Test
    void 다음달_승진_후에도_귀속월_말일의_직급으로_확정하고_재확정한다() {
        jdbc.update("INSERT INTO common_code_group (enter_cd, group_code, group_name) VALUES (?, 'JOB_GRADE', '직급')", ENTER);
        jdbc.update("INSERT INTO common_code (enter_cd, group_code, code, code_name) VALUES (?, 'JOB_GRADE', 'G1', '예시사원')", ENTER);
        jdbc.update("UPDATE employee SET job_grade_code = 'G2' WHERE enter_cd = ? AND emp_id = ?", ENTER, empId);
        jdbc.update("""
                INSERT INTO hr_appointment (enter_cd, appt_no, appt_type_code, emp_id, effective_date,
                    before_job_grade_code, before_emp_status, after_job_grade_code, after_emp_status,
                    reason, confirmed_yn, confirmed_at)
                VALUES (?, 'AP-2099-000516', 'PROMOTION', ?, DATE '2099-04-01',
                    'G1', 'ACTIVE', 'G2', 'ACTIVE', '예시 승진', 'Y', SYSTIMESTAMP)
                """, ENTER, empId);
        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        for (int no = 1; no <= 2; no++) {
            ledger.insert(ENTER, head(no, 1_000), List.of(emp(1_000)), List.of());
            var rows = store.ledgerRows(ENTER, "209903", "209903");
            assertThat(rows).hasSize(1);
            assertThat(rows.getFirst().confirmNo()).isEqualTo(no);
            assertThat(rows.getFirst().gradeCode()).isEqualTo("G1");
            assertThat(rows.getFirst().gradeName()).isEqualTo("예시사원");
        }
        assertThat(store.currentOrg(ENTER).get(empId).gradeCode()).isEqualTo("G2");
    }

    @Test
    void 확정_이후_차수의_마지막_확정본만_읽고_다른_법인에는_보이지_않는다() {
        ledger.insert(ENTER, head(1, 1_000), List.of(emp(1_000)), List.of());
        assertThat(store.ledgerRows(ENTER, "209901", "209912")).as("계산 단계 차수는 제외").isEmpty();

        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        ledger.insert(ENTER, head(2, 2_000), List.of(emp(2_000)), List.of());
        assertThat(store.ledgerRows(ENTER, "209901", "209912")).singleElement()
                .satisfies(r -> {
                    assertThat(r.confirmNo()).isEqualTo(2);
                    assertThat(r.gross()).isEqualTo(2_000);
                    assertThat(r.employer()).isEqualTo(50);
                    assertThat(r.deptName()).isEqualTo("IT 부서");
                });
        assertThat(store.heads(ENTER, "209901", "209912")).singleElement()
                .satisfies(h -> assertThat(h.gross()).isEqualTo(2_000));
        assertThat(store.ledgerRows(ENTER, "209904", "209912")).as("기간 밖").isEmpty();

        assertThat(store.ledgerRows("ZZNONE", "209901", "209912")).isEmpty();
        assertThat(store.heads("ZZNONE", "209901", "209912")).isEmpty();
        assertThat(store.openingRows("ZZNONE", "209901", "209912")).isEmpty();
        assertThat(store.currentOrg("ZZNONE")).isEmpty();
        assertThat(store.currentOrg(ENTER)).containsKey(empId);
    }
}
