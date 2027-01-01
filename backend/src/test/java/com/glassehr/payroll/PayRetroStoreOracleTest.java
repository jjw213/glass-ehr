package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB: 임금 인상 소급 내역(V167) — 설정 저장, 차수별 합계, 이미 반영한 소급분, 다른 미확정 차수, 수기 소급 조정 충돌,
 * 교체·취소, RETRO 원장 출처 제약, 법인 격리. 실행 조건 ORACLE_IT=true. 사원은 명백한 가짜 값만 쓴다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PayRetroStoreOracleTest {

    private static final String ENTER = "ZZRT1";
    private static final String OTHER = "ZZRT2";

    @Autowired
    private PayRetroStore store;

    @Autowired
    private JdbcTemplate jdbc;

    private long empId;
    private long origRun;
    private long payRun;
    private long laterRun;

    @BeforeEach
    void company() {
        for (String e : List.of(ENTER, OTHER)) {
            jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                    + " VALUES (?, 'IT 소급 법인(예시)', ?, 'Y', 0, 'T001')", e,
                    ENTER.equals(e) ? "0000000511" : "0000000512");
            jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", e);
        }
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, 'S01-1903-511', 'S01', '예시사원소급', 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", ENTER);
        empId = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, ENTER);
        origRun = run("209903", "PAID");
        payRun = run("209905", "INPUT");
        laterRun = run("209906", "INPUT");
    }

    private long run(String month, String stage) {
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES (?, ?, 1, 'REGULAR', 'IT 정기', DATE '2099-07-25', 'it-pay')", ENTER, month);
        long id = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = ? AND pay_month = ?", Long.class,
                ENTER, month);
        jdbc.update("UPDATE pay_run SET stage = ? WHERE enter_cd = ? AND run_id = ?", stage, ENTER, id);
        return id;
    }

    private long apply(long runId) {
        long batch = store.insertBatch(ENTER, runId, LocalDate.of(2099, 3, 1), YearMonth.of(2099, 3), "IT 인상", "it-pay");
        store.insertLine(ENTER, new PayRetroStore.Line(batch, empId, "209903", origRun, "MONTHLY", 3_300_000L, 300_000L,
                20_000L, 12_000L, 1_200L, "ACTIVE", 0), List.of(new PayRetroStore.Item(batch, empId, "209903", "BASE", "기본급",
                3_000_000L, 3_300_000L, 300_000L, 300_000L, 0L, null)));
        return batch;
    }

    @Test
    void 미확정_차수_삭제는_해당_차수의_교체와_취소_내역만_정리한다() {
        var runs = new PayRunStore(jdbc);
        long replaced = apply(payRun);
        store.replaceActive(ENTER, payRun, empId, "209903");
        long cancelled = apply(payRun);
        store.cancelBatch(ENTER, cancelled, "it-pay");
        long later = apply(laterRun);
        store.cancelBatch(ENTER, later, "it-pay");

        runs.delete(ENTER, payRun);

        assertThat(runs.find(ENTER, payRun)).isEmpty();
        assertThat(store.batches(ENTER, payRun)).isEmpty();
        for (long batch : List.of(replaced, cancelled)) {
            assertThat(store.lines(ENTER, batch)).isEmpty();
            assertThat(store.items(ENTER, batch)).isEmpty();
        }
        assertThat(runs.find(ENTER, origRun)).isPresent();
        assertThat(store.items(ENTER, later)).hasSize(1);
    }

    @Test
    void 연간_사용액은_원래_종류별로_소급분을_한번만_포함한다() {
        var calc = new PayCalcStore(jdbc);
        var jan = YearMonth.of(2099, 1);
        var dec = YearMonth.of(2099, 12);
        var may = YearMonth.of(2099, 5);
        store.saveSetting(ENTER, new PayRetroStore.Setting("RETRO_T", "RETRO_N"), "it-pay");
        long batch = store.insertBatch(ENTER, payRun, jan.plusMonths(2).atDay(1), jan.plusMonths(2), "인상", "it-pay");
        store.insertLine(ENTER, new PayRetroStore.Line(batch, empId, "209903", origRun, "MONTHLY", 1000,
                0, 30, 0, 0, "ACTIVE", 30), List.of(
                new PayRetroStore.Item(batch, empId, "209903", "OT", "연장", 0, 20, 20, 0, 20, "K"),
                new PayRetroStore.Item(batch, empId, "209903", "OTHER", "기타", 0, 10, 10, 0, 10, "J")));
        assertThat(store.lines(ENTER, batch).get(0).flatNontaxDiff()).isEqualTo(30);
        assertThat(store.forRun(ENTER, payRun).get(empId).flatNontax()).isEqualTo(30);
        jdbc.update("INSERT INTO pay_run_target (enter_cd,run_id,emp_id,hire_date) VALUES (?,?,?,DATE '1903-01-01')",
                ENTER, payRun, empId);
        var mixed = new PayCalcEngine.Line("RETRO_N", "혼합", 35, null, "당월과 소급", List.of(), 0, 35);
        calc.insert(ENTER, payRun, new PayCalcEngine.Result(empId, List.of(mixed), List.of(), 35, 0, 35),
                List.of("K"), null, 1, "it-pay");
        assertThat(calc.usedNontax(ENTER, empId, "K", laterRun, jan, dec)).isEqualTo(25);
        assertThat(calc.usedNontax(ENTER, empId, "J", laterRun, jan, dec)).isEqualTo(10);
        assertThat(calc.usedNontax(ENTER, empId, "K", laterRun, may, may)).isEqualTo(5);
        assertThat(calc.usedNontax(ENTER, empId, "K", payRun, jan, dec)).isEqualTo(20);
        assertThat(calc.usedNontax(ENTER, empId, "K", origRun, jan, dec)).isEqualTo(5);
        assertThat(calc.usedNontax(OTHER, empId, "K", laterRun, jan, dec)).isZero();
        assertThat(store.activeNontax(ENTER, payRun)).containsExactlyInAnyOrder(
                new PayRetroStore.ActiveNontax(origRun, empId, "K", 20),
                new PayRetroStore.ActiveNontax(origRun, empId, "J", 10));
        store.cancelBatch(ENTER, batch, "it-pay");
        assertThat(store.activeNontax(ENTER, payRun)).isEmpty();
        assertThat(calc.usedNontax(ENTER, empId, "J", laterRun, jan, dec)).isZero();
    }

    @Test
    void 설정_저장과_법인_격리() {
        store.saveSetting(ENTER, new PayRetroStore.Setting("RETRO_T", "RETRO_N"), "it-pay");
        store.saveSetting(ENTER, new PayRetroStore.Setting("RETRO_T2", "RETRO_N"), "it-pay");
        assertThat(store.setting(ENTER)).contains(new PayRetroStore.Setting("RETRO_T2", "RETRO_N"));
        assertThat(store.setting(OTHER)).isEmpty();
    }

    @Test
    void 차수별_합계_이미_반영한_소급분_다른_미확정_차수와_교체_취소() {
        long batch = apply(payRun);

        assertThat(store.hasActiveLines(ENTER)).isTrue();
        assertThat(store.hasActiveLines(OTHER)).isFalse();
        assertThat(store.forRun(ENTER, payRun)).containsEntry(empId, new PayRetroStore.RunRetro(300_000L, 20_000L,
                12_000L, 1_200L));
        assertThat(store.forRun(OTHER, payRun)).isEmpty();
        // 다른 차수에서 보면 이미 반영한 소급분이고, 미확정이라 다른 미확정 차수로 보인다
        var prior = store.prior(ENTER, empId, "209903", laterRun);
        assertThat(prior.items().get("BASE")).containsExactly(300_000L, 300_000L, 0L);
        assertThat(prior.incomeTax()).isEqualTo(12_000L);
        assertThat(store.prior(ENTER, empId, "209903", payRun).items()).isEmpty();
        assertThat(store.openRunsWith(ENTER, empId, "209903", laterRun)).containsExactly(payRun);
        assertThat(store.openRunsWith(OTHER, empId, "209903", laterRun)).isEmpty();

        assertThat(store.hasActiveLine(ENTER, payRun, empId, "209903")).isTrue();
        assertThat(store.hasActiveLine(ENTER, laterRun, empId, "209903")).isFalse();
        assertThat(store.hasActiveLine(OTHER, payRun, empId, "209903")).isFalse();
        assertThat(store.replaceActive(ENTER, payRun, empId, "209903")).isEqualTo(1);
        assertThat(store.forRun(ENTER, payRun)).isEmpty();
        assertThat(store.hasActiveLine(ENTER, payRun, empId, "209903")).isFalse();
        assertThat(store.lines(ENTER, batch)).extracting(PayRetroStore.Line::status).containsExactly("REPLACED");

        long again = apply(payRun);
        store.cancelBatch(ENTER, again, "it-pay");
        assertThat(store.hasActiveLines(ENTER)).isFalse();
        assertThat(store.lockBatch(ENTER, again)).get().extracting(PayRetroStore.Batch::status).isEqualTo("CANCELLED");
        assertThat(store.lines(ENTER, again)).extracting(PayRetroStore.Line::status).containsExactly("CANCELLED");
        assertThat(store.batches(ENTER, payRun)).hasSize(2);
        assertThat(store.batches(OTHER, payRun)).isEmpty();
        assertThat(store.lockBatch(OTHER, again)).isEmpty();
    }

    @Test
    void 수기_소급_조정_충돌과_RETRO_원장_출처() {
        jdbc.update("INSERT INTO payroll_input (enter_cd, emp_id, pay_month, item_code, amount, source_type, source_ref,"
                + " reason, created_by) VALUES (?, ?, '209904', 'BASE', 100000, 'MANUAL', '209903', '수기 소급', 'it-pay')",
                ENTER, empId);
        // 그 달 자체 수기 입력(source_ref = 귀속월)은 소급 조정이 아니다
        jdbc.update("INSERT INTO payroll_input (enter_cd, emp_id, pay_month, item_code, amount, source_type, source_ref,"
                + " reason, created_by) VALUES (?, ?, '209903', 'MEAL', 1000, 'MANUAL', '209903', '그 달 입력', 'it-pay')",
                ENTER, empId);
        jdbc.update("INSERT INTO payroll_input (enter_cd, emp_id, pay_month, item_code, amount, source_type, source_ref,"
                + " created_by) VALUES (?, ?, '209905', 'RETRO_T', 300000, 'RETRO', '209903', 'it-pay')", ENTER, empId);

        assertThat(store.manualConflicts(ENTER, empId, "209903", List.of("BASE", "MEAL"))).containsExactly("209904 BASE");
        assertThat(store.manualConflicts(OTHER, empId, "209903", List.of("BASE"))).isEmpty();
        assertThat(store.manualConflicts(ENTER, empId, "209903", List.of())).isEmpty();
    }
}
