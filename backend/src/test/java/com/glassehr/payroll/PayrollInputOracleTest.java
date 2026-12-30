package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.PayrollInputWriter.Outcome;
import com.glassehr.workperiod.WorkPeriodException;
import java.time.YearMonth;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 V085 급여 입력 원장의 중복 방지·마감 잠금을 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 가짜 법인·사원·귀속월(2099년)이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PayrollInputOracleTest {

    private static final String ENTER = "ZZPI1";
    private static final YearMonth MONTH = YearMonth.of(2099, 7);

    @Autowired
    private PayrollInputWriter writer;

    @Autowired
    private PayrollInputStore store;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PayItemRules rules;
    @Autowired
    private PayItemStore items;

    private long empId;

    @Test
    void 항목_예외는_법인과_시작일_종료일을_지키고_취소해도_이력에_남는다() {
        var user = org.mockito.Mockito.mock(com.glassehr.auth.AuthUser.class);
        org.mockito.Mockito.when(user.enterCd()).thenReturn(ENTER);
        org.mockito.Mockito.when(user.loginId()).thenReturn("IT_TEST");
        var from = java.time.LocalDate.of(2096, 2, 29);
        var to = from.plusMonths(1).withDayOfMonth(31);
        long id = items.insert(ENTER, new PayItemStore.Row(0, "IT_ALLOW", "예시수당", "PAY", "TAXABLE", null,
                false, false, false, true, from.minusYears(1), null), user.loginId());
        var versions = items.list(ENTER);
        rules.add(user, id, new PayItemRules.Rule(PayItemRules.Kind.AMOUNT, null, empId,
                java.math.BigDecimal.valueOf(1250), from, to, "예시 사유"));
        var entry = rules.history(user, id).get(0);
        for (var date : java.util.List.of(from, to)) {
            assertThat(PayItemRules.decide(rules.prepare(ENTER, date, versions), empId, false, false)
                    .get("IT_ALLOW").amount()).isEqualTo(1250L);
        }
        assertThat(rules.prepare(ENTER, from.minusDays(1), versions)).isEmpty();
        assertThat(rules.prepare(ENTER, to.plusDays(1), versions)).isEmpty();
        assertThat(rules.prepare("C001", from, versions)).isEmpty();
        rules.revoke(user, id, entry.id());
        assertThat(rules.prepare(ENTER, from, versions)).isEmpty();
        assertThat(rules.history(user, id).get(0).revokedBy()).isEqualTo(user.loginId());
    }

    @BeforeEach
    void company() {
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, 'IT 급여원장 법인(예시)', '0000000216', 'Y', 0, 'T001')", ENTER);
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", ENTER);
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, 'S01-1903-216', 'S01', '예시사원원장', 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", ENTER);
        empId = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, ENTER);
    }

    private int activeRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM payroll_input WHERE enter_cd = ? AND status = 'ACTIVE'",
                Integer.class, ENTER);
    }

    @Test
    void 같은_출처를_다시_넣어도_ACTIVE_행은_하나이고_바뀐_값은_취소_후_새_행이다() {
        writer.put(ENTER, empId, MONTH, PayrollInputItem.OVERTIME_MIN, 120, PayrollInputSource.ATTENDANCE, "209907",
                "근태 월 마감 209907", "it-hr");
        assertThat(writer.put(ENTER, empId, MONTH, PayrollInputItem.OVERTIME_MIN, 120, PayrollInputSource.ATTENDANCE,
                "209907", "근태 월 마감 209907", "it-hr").outcome()).isEqualTo(Outcome.UNCHANGED);
        assertThat(activeRows()).isEqualTo(1);

        writer.put(ENTER, empId, MONTH, PayrollInputItem.OVERTIME_MIN, 180, PayrollInputSource.ATTENDANCE, "209907",
                "근태 월 마감 209907", "it-hr");
        assertThat(store.list(ENTER, MONTH, empId, true)).extracting(PayrollInputStore.Row::status,
                PayrollInputStore.Row::quantity).containsExactly(
                        org.assertj.core.groups.Tuple.tuple("CANCELLED", 120L),
                        org.assertj.core.groups.Tuple.tuple("ACTIVE", 180L));
        Map<String, Object> cancelled = jdbc.queryForMap("SELECT cancelled_by, cancel_reason FROM payroll_input"
                + " WHERE enter_cd = ? AND status = 'CANCELLED'", ENTER);
        assertThat(cancelled).containsEntry("CANCELLED_BY", "it-hr")
                .containsEntry("CANCEL_REASON", PayrollInputWriter.REPLACED);
    }

    @Test
    void 같은_출처_ACTIVE_행을_직접_두_번_넣으면_DB가_거부한다() {
        String sql = "INSERT INTO payroll_input (enter_cd, emp_id, pay_month, item_code, quantity, unit, source_type,"
                + " source_ref, created_by) VALUES (?, ?, '209907', 'OVERTIME_MIN', 60, 'MINUTE', 'ATTENDANCE', '209907',"
                + " 'it')";
        jdbc.update(sql, ENTER, empId);
        assertThatThrownBy(() -> jdbc.update(sql, ENTER, empId)).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 금액과_수량을_함께_넣거나_근거_없는_수기_행은_DB가_거부한다() {
        assertThatThrownBy(() -> jdbc.update("INSERT INTO payroll_input (enter_cd, emp_id, pay_month, item_code, amount,"
                + " quantity, unit, source_type, source_ref, created_by) VALUES (?, ?, '209907', 'OVERTIME_MIN', 1000, 60,"
                + " 'MINUTE', 'ATTENDANCE', '209907', 'it')", ENTER, empId))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO payroll_input (enter_cd, emp_id, pay_month, item_code,"
                + " quantity, unit, source_type, source_ref, created_by) VALUES (?, ?, '209907', 'OVERTIME_MIN', 60,"
                + " 'MINUTE', 'MANUAL', '209907', 'it')", ENTER, empId))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 급여_월이_확정되면_원장_추가와_취소를_409로_거부하고_다음_달_조정_행은_넣을_수_있다() {
        long id = writer.put(ENTER, empId, MONTH, PayrollInputItem.NIGHT_MIN, 60, PayrollInputSource.ATTENDANCE,
                "209907", "근태 월 마감 209907", "it-hr").inputId();
        jdbc.update("UPDATE work_period SET stage = 'CONFIRMED', updated_by = 'it-hr'"
                + " WHERE enter_cd = ? AND period_kind = 'PAYROLL_MONTH' AND period_month = '209907'", ENTER);

        assertThatThrownBy(() -> writer.put(ENTER, empId, MONTH, PayrollInputItem.NIGHT_MIN, 90,
                PayrollInputSource.ATTENDANCE, "209907", "근태 월 마감 209907", "it-hr"))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> writer.cancel(ENTER, id, "잘못 넣음", "it-hr"))
                .isInstanceOf(WorkPeriodException.class);
        assertThat(store.find(ENTER, id).orElseThrow().status()).isEqualTo("ACTIVE");

        // 마감 뒤 차이는 다음 귀속월에 원래 월을 출처로 한 소급 조정 행으로 남긴다.
        writer.put(ENTER, empId, MONTH.plusMonths(1), PayrollInputItem.NIGHT_MIN, 30, PayrollInputSource.MANUAL,
                "209907", "7월 야간 누락분 소급", "it-hr");
        assertThat(store.list(ENTER, MONTH.plusMonths(1), empId, false)).singleElement()
                .satisfies(r -> {
                    assertThat(r.sourceRef()).isEqualTo("209907");
                    assertThat(r.reason()).isEqualTo("7월 야간 누락분 소급");
                });
    }
}
