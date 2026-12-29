package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.PayExtStore.ExtRow;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 외부 급여 결과(V155, #423) 매핑 MERGE·묶음(원본 파일)·행 저장과 법인 조건. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PayExtStoreOracleTest {

    @Autowired
    private PayExtStore store;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 매핑_묶음_행_저장과_조회() {
        store.saveItemMap("C001", "IT외부기본급", "IT_BASE", false, "it-pay");
        store.saveItemMap("C001", "IT외부기본급", null, true, "it-pay");
        assertThat(store.itemMaps("C001")).filteredOn(m -> m.extCode().equals("IT외부기본급"))
                .singleElement().satisfies(m -> {
                    assertThat(m.ignore()).isTrue();
                    assertThat(m.itemCode()).isNull();
                });
        assertThat(store.deleteItemMap("C001", "IT외부기본급")).isEqualTo(1);

        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES ('C001', '190302', 9, 'OTHER', 'IT 외부 대조(예시)', DATE '1903-02-25', 'it')");
        long runId = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = 'C001' AND pay_month = '190302'"
                + " AND run_seq = 9", Long.class);
        jdbc.update("""
                INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,
                        job_description, hire_date, employment_type_code)
                VALUES ('C001', 'S01-1903-423', 'S01', '예시사원외부', 'M', DATE '1880-01-01', '가상시 예시구 샘플로 0',
                        '시험', DATE '1903-01-01', 'REGULAR')
                """);
        long empId = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = 'C001' AND emp_no = 'S01-1903-423'",
                Long.class);
        long b1 = store.insertBatch("C001", runId, "it-1.csv", "사번\r\n".getBytes(StandardCharsets.UTF_8), 1, "it-pay");
        long b2 = store.insertBatch("C001", runId, "it-2.csv", "사번\r\n".getBytes(StandardCharsets.UTF_8), 1, "it-pay");
        store.insertEmployees("C001", b1, List.of(empId));
        store.insertEmployees("C001", b2, List.of(empId));
        assertThat(store.employeeIds("C001", b1)).containsExactly(empId);
        assertThat(store.employeeIds("C002", b1)).isEmpty();
        assertThat(store.rows("C001", b1)).isEmpty();
        store.insertRows("C001", b2, List.of(new ExtRow(empId, "IT_BASE", 1), new ExtRow(empId, "SYS.INCOME_TAX", -2)));

        assertThat(store.batches("C001", runId)).extracting(PayExtStore.Batch::batchId).containsExactly(b2, b1);
        assertThat(store.batch("C001", runId, b2)).get().extracting(PayExtStore.Batch::fileName).isEqualTo("it-2.csv");
        assertThat(store.batch("C002", runId, b2)).isEmpty();
        assertThat(store.rows("C001", b2)).containsExactlyInAnyOrder(new ExtRow(empId, "IT_BASE", 1),
                new ExtRow(empId, "SYS.INCOME_TAX", -2));
        assertThat(store.rows("C002", b2)).isEmpty();
        assertThat(jdbc.queryForObject("SELECT DBMS_LOB.GETLENGTH(file_data) FROM pay_ext_batch WHERE batch_id = ?",
                Integer.class, b1)).isPositive();
        String maxCode = "A".repeat(50);
        store.saveItemMap("C001", "IT긴코드", maxCode, false, "it-pay");
        assertThat(store.itemMaps("C001")).filteredOn(m -> m.extCode().equals("IT긴코드"))
                .singleElement().satisfies(m -> assertThat(m.itemCode()).isEqualTo(maxCode));
        ExtRow longCodeRow = new ExtRow(empId, maxCode, 3);
        store.insertRows("C001", b1, List.of(longCodeRow));
        assertThat(store.rows("C001", b1)).containsExactly(longCodeRow);
        store.extEmpMaps("C001");
    }
}
