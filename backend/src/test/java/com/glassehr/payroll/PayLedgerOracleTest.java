package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 V152 급여대장 확정본 저장·읽기(#420)를 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 가짜 법인·사원·귀속월(2099년)이며 각 테스트는 롤백한다. 금액은 시험용 가짜 값이다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PayLedgerOracleTest {

    private static final String ENTER = "ZZPL1";

    @Autowired
    private PayLedgerStore store;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PayTransferStore transfers;

    @Test
    void 지급일_양끝과_재생성_당시_암호문_법인격리() {
        store.insert(ENTER, head(1), List.of(emp()), List.of());
        jdbc.update("""
                INSERT INTO pay_emp_account (enter_cd,emp_id,bank_code,account_no_enc,key_version,account_no_masked,
                    holder_name,effective_from,effective_to,created_by)
                VALUES (?,?,'FAKE',HEXTORAW('AB'),1,'****','예시사원대장',DATE '2099-03-25',DATE '2099-03-25','it')
                """, ENTER, empId);
        var row = new PayTransferService.Row(empId, "001", "예시사원대장", "FAKE", "****", "예시사원대장", 900, null, List.of());
        for (int i = 1; i <= 2; i++) {
            var view = new PayTransferService.View(1, head(1).payDate(), "test", List.of(row), 900, 0, 900,
                    java.util.Map.of(), transfers.history(ENTER, runId));
            transfers.save(ENTER, "it", runId, view, "a".repeat(64), java.util.Map.of(empId, transfers.accounts(ENTER, head(1)).get(0)));
            jdbc.update("UPDATE pay_emp_account SET account_no_enc=HEXTORAW('CD') WHERE enter_cd=?", ENTER);
        }
        assertThat(transfers.history(ENTER, runId)).extracting(PayTransferStore.History::generation).containsExactly(2, 1);
        assertThat(jdbc.queryForList("SELECT RAWTOHEX(account_no_enc) FROM pay_transfer_account WHERE enter_cd=? ORDER BY generation",
                String.class, ENTER)).containsExactly("AB", "CD");
        assertThat(transfers.history("ZZNONE", runId)).isEmpty();
        assertThat(transfers.accounts("ZZNONE", head(1))).isEmpty();
        jdbc.update("UPDATE pay_emp_account SET effective_to=NULL,effective_from=DATE '2099-03-26' WHERE enter_cd=?", ENTER);
        assertThat(transfers.accounts(ENTER, head(1))).isEmpty();
    }

    private long runId;
    private long empId;

    @BeforeEach
    void company() {
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, 'IT 급여대장 법인(예시)', '0000000420', 'Y', 0, 'T001')", ENTER);
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", ENTER);
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, 'S01-1903-420', 'S01', '예시사원대장', 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", ENTER);
        empId = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, ENTER);
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES (?, '209903', 1, 'REGULAR', 'IT 3월 정기', DATE '2099-03-25', 'it-pay')", ENTER);
        runId = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = ?", Long.class, ENTER);
    }

    private Head head(int no) {
        return new Head(runId, no, "209903", "REGULAR", "IT 3월 정기", LocalDate.of(2099, 3, 25), 1L, 1, 1_000,
                100, 900, 50, "it-pay", null);
    }

    private Emp emp() {
        return new Emp(empId, "S01-1903-420", "예시사원대장", LocalDate.of(1880, 1, 1), LocalDate.of(1903, 1, 1), null,
                "S01", "IT 본사(예시)", null, "IT 부서", "시험", 20, 9_600L, 60L, 0L, 0L, 1_000, 1_000, 0, 100, 900, 50);
    }

    @Test
    void 확정본은_이름까지_넣고_다시_확정하면_새_번호로_앞_확정본도_남는다() {
        List<Line> lines = List.of(new Line(empId, "PAY", "BASE", "기본급", 1_000, null, "월 기본급"),
                new Line(empId, "DEDUCT", "INCOME_TAX", "소득세", 100, null, "간이세액표"),
                new Line(empId, "EMPLOYER", "NATIONAL_PENSION", "국민연금 회사 부담", 50, null, "보험 근거"));
        assertThat(store.exists(ENTER, runId)).isFalse();
        assertThat(store.nextConfirmNo(ENTER, runId)).isEqualTo(1);
        store.insert(ENTER, head(1), List.of(emp()), lines);
        jdbc.update("UPDATE employee SET emp_name = '바뀐이름' WHERE enter_cd = ?", ENTER);

        assertThat(store.exists(ENTER, runId)).isTrue();
        assertThat(store.emps(ENTER, runId, 1)).extracting(Emp::empName).containsExactly("예시사원대장");
        assertThat(store.lines(ENTER, runId, 1)).extracting(Line::itemName)
                .containsExactly("기본급", "소득세", "국민연금 회사 부담");
        assertThat(store.nextConfirmNo(ENTER, runId)).isEqualTo(2);
        store.insert(ENTER, head(2), List.of(emp()), List.of());
        assertThat(store.latest(ENTER, runId)).get().extracting(Head::confirmNo).isEqualTo(2);
        assertThat(store.emps(ENTER, runId, 1)).hasSize(1);
        assertThat(store.latest("ZZNONE", runId)).isEmpty();
    }

    @Test
    void 실지급이_지급_합계_빼기_공제가_아니면_DB가_거부한다() {
        Head bad = new Head(runId, 1, "209903", "REGULAR", "IT 3월 정기", LocalDate.of(2099, 3, 25), 1L, 1, 1_000,
                100, 950, 50, "it-pay", null);
        assertThatThrownBy(() -> store.insert(ENTER, bad, List.of(), List.of()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    /**
     * #492: 대장 이름·근태 조회 SQL 을 실DB에서 실행해 열 이름 오류를 잡는다. 부서 이름은 org_dept_hist 에만 있고
     * 기준일(귀속월 말일)에 유효한 이력의 이름, 그날 유효한 이력이 없으면 가장 최근 이력의 이름이다.
     */
    @Test
    void 대장_부서명은_기준일_이력이고_사업장명과_근태_마감도_읽는다() {
        long renamed = dept("ZZPL_A");
        jdbc.update("INSERT INTO org_dept_hist (enter_cd, dept_id, valid_from, valid_to, dept_name, change_type)"
                + " VALUES (?, ?, DATE '2099-01-01', DATE '2099-04-01', 'IT 옛부서', 'CREATE')", ENTER, renamed);
        jdbc.update("INSERT INTO org_dept_hist (enter_cd, dept_id, valid_from, dept_name, change_type)"
                + " VALUES (?, ?, DATE '2099-04-01', 'IT 새부서', 'RENAME')", ENTER, renamed);
        long later = dept("ZZPL_B");
        jdbc.update("INSERT INTO org_dept_hist (enter_cd, dept_id, valid_from, dept_name, change_type)"
                + " VALUES (?, ?, DATE '2099-06-01', 'IT 나중부서', 'CREATE')", ENTER, later);
        jdbc.update("UPDATE employee SET current_dept_id = ? WHERE enter_cd = ?", renamed, ENTER);

        assertThat(store.deptNames(ENTER, LocalDate.of(2099, 3, 31)))
                .containsEntry(renamed, "IT 옛부서").containsEntry(later, "IT 나중부서").hasSize(2);
        assertThat(store.deptNames(ENTER, LocalDate.of(2099, 4, 30))).containsEntry(renamed, "IT 새부서");
        assertThat(store.deptNames("ZZNONE", LocalDate.of(2099, 3, 31))).isEmpty();
        assertThat(store.siteNames(ENTER)).containsExactly(java.util.Map.entry("S01", "IT 본사(예시)"));

        jdbc.update("INSERT INTO attendance_month_close (enter_cd, period_month, close_seq, emp_count, closed_by)"
                + " VALUES (?, '209903', 1, 1, 'it-pay')", ENTER);
        jdbc.update("INSERT INTO attendance_month_close_emp (enter_cd, period_month, close_seq, emp_id, scheduled_days,"
                + " worked_days, leave_minutes, recognized_minutes, regular_minutes, extra_minutes, overtime_minutes,"
                + " night_minutes, holiday_minutes, holiday_excess_minutes)"
                + " VALUES (?, '209903', 1, ?, 21, 20, 0, 9780, 9600, 0, 60, 30, 100, 20)", ENTER, empId);
        PayLedgerStore.Work w = store.work(ENTER, "209903").get(empId);
        assertThat(w).isEqualTo(new PayLedgerStore.Work(20, 9_780L, 60L, 30L, 120L));
        assertThat(store.work(ENTER, "209904")).isEmpty();
    }

    private long dept(String code) {
        jdbc.update("INSERT INTO org_dept (enter_cd, dept_code, valid_from) VALUES (?, ?, DATE '2099-01-01')",
                ENTER, code);
        return jdbc.queryForObject("SELECT dept_id FROM org_dept WHERE enter_cd = ? AND dept_code = ?", Long.class,
                ENTER, code);
    }

    @Test
    void 지난_정기_차수는_앞_귀속월의_확정본이_있는_정기_차수다() {
        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        assertThat(store.previousRegular(ENTER, "209904")).isEmpty();
        assertThat(store.choices(ENTER, 0)).isEmpty();
        store.insert(ENTER, head(1), List.of(emp()), List.of());
        assertThat(store.previousRegular(ENTER, "209904")).contains(runId);
        assertThat(store.previousRegular(ENTER, "209903")).isEmpty();
        assertThat(store.choices(ENTER, 0)).containsExactly(new PayLedgerStore.Choice(runId, "209903", 1, "IT 3월 정기"));
        assertThat(store.choices(ENTER, runId)).isEmpty();
        assertThat(store.choices("ZZNONE", 0)).isEmpty();
        jdbc.update("UPDATE pay_run SET stage = 'CALCULATED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        assertThat(store.choices(ENTER, 0)).isEmpty();
    }
}
