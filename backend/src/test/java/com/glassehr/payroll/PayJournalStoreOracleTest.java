package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.PayJournalStore.JLine;
import com.glassehr.payroll.PayJournalStore.Journal;
import com.glassehr.payroll.PayJournalStore.Rule;
import com.glassehr.payroll.PayJournalStore.Setting;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 급·상여 전표(V180, #515) 기준·설정·생성·취소 이력 저장과 법인 격리. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PayJournalStoreOracleTest {

    private static final LocalDate FROM = LocalDate.of(1903, 1, 1);
    private static final LocalDate PAY_DATE = LocalDate.of(1903, 2, 25);

    @Autowired
    private PayJournalStore store;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 기준_설정_생성_취소_재생성_이력과_법인_격리() {
        long ruleId = store.insertRule("C001", new Rule(0L, "PAY", "IT_BASE", "801", "급여", null, null, "COST", FROM,
                null), "it-pay");
        assertThat(store.rule("C001", ruleId)).get().extracting(Rule::unit).isEqualTo("COST");
        assertThat(store.rule("C002", ruleId)).isEmpty();
        assertThat(store.rules("C002")).extracting(Rule::ruleId).doesNotContain(ruleId);
        store.updateRule("C001", new Rule(ruleId, "PAY", "IT_BASE", "802", "급여2", null, null, "SITE", FROM,
                PAY_DATE), "it-pay");
        assertThat(store.rulesOn("C001", PAY_DATE)).extracting(Rule::ruleId).contains(ruleId);
        assertThat(store.rulesOn("C001", PAY_DATE.plusDays(1))).extracting(Rule::ruleId).doesNotContain(ruleId);
        assertThat(store.deleteRule("C002", ruleId)).isZero();
        assertThat(store.deleteRule("C001", ruleId)).isEqualTo(1);
        store.lockEnter("C001");
        store.candidates("C001");

        store.saveSetting("C001", new Setting("AU01", null), "it-pay");
        assertThat(store.setting("C001")).isEqualTo(new Setting("AU01", null));
        store.saveSetting("C001", new Setting(null, null), "it-pay");
        assertThat(store.setting("C001")).isEqualTo(new Setting(null, null));
        store.saveSetting("C001", new Setting("AU02", "V001"), "it-pay");
        assertThat(store.setting("C001")).isEqualTo(new Setting("AU02", "V001"));
        store.saveSetting("C001", new Setting("AU02", "V001", "EXCLUDE"), "it-pay");
        assertThat(store.setting("C001")).isEqualTo(new Setting("AU02", "V001", "EXCLUDE"));
        assertThat(store.setting("C001").includeEmployer()).isFalse();

        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES ('C001', '190302', 9, 'OTHER', 'IT 전표(예시)', DATE '1903-02-25', 'it')");
        long runId = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = 'C001' AND pay_month = '190302'"
                + " AND run_seq = 9", Long.class);
        jdbc.update("INSERT INTO pay_ledger_confirm (enter_cd, run_id, confirm_no, pay_month, run_kind, run_name,"
                + " pay_date, calc_version, emp_count, gross_total, deduction_total, net_total, employer_total,"
                + " confirmed_by) VALUES ('C001', ?, 1, '190302', 'OTHER', 'IT 전표(예시)', DATE '1903-02-25', 1, 1,"
                + " 1000, 100, 900, 0, 'it')", runId);

        List<JLine> lines = List.of(new JLine(1, "D", "801", "급여", "ENTER", null, null, "PAY", "IT_BASE", "기본급", 1000),
                new JLine(2, "C", "254", "예수금", "ENTER", null, null, "DEDUCT", "SYS.INCOME_TAX", "소득세", 100),
                new JLine(3, "C", "253", "미지급금", "ENTER", null, null, "NET", "NET", "실지급액", 900));
        store.insert("C001", journal(runId, 1, null), lines);
        assertThat(store.cancel("C002", runId, 1, "it", "재생성: 계정 변경")).isZero();
        assertThat(store.cancel("C001", runId, 1, "it", "재생성: 계정 변경")).isEqualTo(1);
        assertThat(store.cancel("C001", runId, 1, "it", "다시")).isZero();
        store.insert("C001", journal(runId, 2, "계정 변경"), lines);

        assertThat(store.journals("C001", runId)).extracting(Journal::generation, Journal::status)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(2, "GENERATED"),
                        org.assertj.core.groups.Tuple.tuple(1, "CANCELLED"));
        assertThat(store.journal("C001", runId, 1)).get().extracting(Journal::cancelReason).isEqualTo("재생성: 계정 변경");
        assertThat(store.lines("C001", runId, 2)).containsExactlyElementsOf(lines);
        assertThat(store.journals("C002", runId)).isEmpty();
        assertThat(store.journal("C002", runId, 2)).isEmpty();
        assertThat(store.lines("C002", runId, 2)).isEmpty();

        // 차대 불일치 전표는 DB도 막는다
        assertThatThrownBy(() -> store.insert("C001", new Journal(runId, 3, 1, "GENERATED", PAY_DATE, null, null, 1000,
                999, 0, null, "it", null, null, null, null), List.of())).isInstanceOf(DataIntegrityViolationException.class);
    }

    private static Journal journal(long runId, int gen, String reason) {
        return new Journal(runId, gen, 1, "GENERATED", PAY_DATE, "AU02", "V001", 1000, 1000, 3, reason, "it", null,
                null, null, null);
    }
}
