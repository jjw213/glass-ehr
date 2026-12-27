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
 * Oracle 실DB에서 V149 급여대장 확정본 저장·읽기(#420)를 검증한다. 실행 조건: {@code ORACLE_IT=true}.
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

    @Test
    void 지난_정기_차수는_앞_귀속월의_확정본이_있는_정기_차수다() {
        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        assertThat(store.previousRegular(ENTER, "209904")).isEmpty();
        store.insert(ENTER, head(1), List.of(emp()), List.of());
        assertThat(store.previousRegular(ENTER, "209904")).contains(runId);
        assertThat(store.previousRegular(ENTER, "209903")).isEmpty();
    }
}
