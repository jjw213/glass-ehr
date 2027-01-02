package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 급·상여 전표 기준과 생성 이력(V180, #515). 모든 조회에 법인 조건을 붙인다. */
@Repository
public class PayJournalStore {

    /** 전표 기준 한 건. kind = PAY·DEDUCT·EMPLOYER·NET(실지급액), unit = ENTER·SITE·DEPT. */
    public record Rule(long ruleId, String kind, String itemCode, String debitAccount, String debitName,
            String creditAccount, String creditName, String unit, LocalDate effectiveFrom, LocalDate effectiveTo) {

        public boolean covers(LocalDate day) {
            return !effectiveFrom.isAfter(day) && (effectiveTo == null || !effectiveTo.isBefore(day));
        }

        boolean overlaps(LocalDate from, LocalDate to) {
            return (to == null || !effectiveFrom.isAfter(to)) && (effectiveTo == null || !effectiveTo.isBefore(from));
        }
    }

    /**
     * 법인 설정 칸(고객사 입력, 비워 둘 수 있음). employerMode = INCLUDE(회사 부담분을 급여 전표에 함께 잡음, 기본)·
     * EXCLUDE(회사 부담분은 공단 고지·납부 때 따로 처리해 급여 전표에서 뺌).
     */
    public record Setting(String accountingUnit, String vendorCode, String employerMode) {
        public Setting(String accountingUnit, String vendorCode) {
            this(accountingUnit, vendorCode, "INCLUDE");
        }

        public boolean includeEmployer() {
            return !"EXCLUDE".equals(employerMode);
        }
    }

    /** 매핑할 수 있는 항목(확정 대장에 나온 항목). */
    public record Candidate(String kind, String itemCode, String itemName) {
    }

    /** 분개 한 줄. side = D(차변)·C(대변). */
    public record JLine(int lineNo, String side, String accountCode, String accountName, String unitType,
            String unitCode, String unitName, String kind, String itemCode, String itemName, long amount) {
    }

    /** 생성 이력 한 건. */
    public record Journal(long runId, int generation, int confirmNo, String status, LocalDate journalDate,
            String accountingUnit, String vendorCode, long debitTotal, long creditTotal, int lineCount, String reason,
            String createdBy, LocalDateTime createdAt, String cancelledBy, LocalDateTime cancelledAt,
            String cancelReason) {
    }

    private static final String RULE_COLS = "rule_id, line_kind, item_code, debit_account, debit_name, credit_account,"
            + " credit_name, group_unit, effective_from, effective_to FROM pay_journal_rule WHERE enter_cd = ?";
    private static final String JOURNAL_COLS = "run_id, generation, confirm_no, status, journal_date, accounting_unit,"
            + " vendor_code, debit_total, credit_total, line_count, reason, created_by, created_at, cancelled_by,"
            + " cancelled_at, cancel_reason FROM pay_journal WHERE enter_cd = ? AND run_id = ?";

    private final JdbcTemplate jdbc;

    public PayJournalStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- 기준 ----

    public List<Rule> rules(String enterCd) {
        return jdbc.query("SELECT " + RULE_COLS + " ORDER BY line_kind, item_code, effective_from DESC",
                PayJournalStore::rule, enterCd);
    }

    public Optional<Rule> rule(String enterCd, long ruleId) {
        return jdbc.query("SELECT " + RULE_COLS + " AND rule_id = ?", PayJournalStore::rule, enterCd, ruleId).stream()
                .findFirst();
    }

    /** 기준일에 유효한 기준(전표 생성용). */
    public List<Rule> rulesOn(String enterCd, LocalDate day) {
        return jdbc.query("SELECT " + RULE_COLS + " AND effective_from <= ? AND (effective_to IS NULL OR effective_to >= ?)"
                + " ORDER BY rule_id", PayJournalStore::rule, enterCd, Date.valueOf(day), Date.valueOf(day));
    }

    public long insertRule(String enterCd, Rule r, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var ps = c.prepareStatement("INSERT INTO pay_journal_rule (enter_cd, line_kind, item_code, debit_account,"
                    + " debit_name, credit_account, credit_name, group_unit, effective_from, effective_to, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"rule_id"});
            ps.setString(1, enterCd);
            ps.setString(2, r.kind());
            ps.setString(3, r.itemCode());
            ps.setString(4, r.debitAccount());
            ps.setString(5, r.debitName());
            ps.setString(6, r.creditAccount());
            ps.setString(7, r.creditName());
            ps.setString(8, r.unit());
            ps.setDate(9, Date.valueOf(r.effectiveFrom()));
            ps.setDate(10, r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()));
            ps.setString(11, actor);
            return ps;
        }, keys);
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("전표 기준 번호를 받지 못했어요");
        }
        return key.longValue();
    }

    // Oracle이 null 바인드의 타입을 추론하지 않도록 선택 문자열에도 타입을 지정한다.
    private static SqlParameterValue varchar(String value) {
        return new SqlParameterValue(Types.VARCHAR, value);
    }

    public void updateRule(String enterCd, Rule r, String actor) {
        jdbc.update("UPDATE pay_journal_rule SET line_kind = ?, item_code = ?, debit_account = ?, debit_name = ?,"
                + " credit_account = ?, credit_name = ?, group_unit = ?, effective_from = ?, effective_to = ?,"
                + " updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND rule_id = ?", r.kind(), r.itemCode(),
                varchar(r.debitAccount()), varchar(r.debitName()), varchar(r.creditAccount()), varchar(r.creditName()),
                r.unit(), Date.valueOf(r.effectiveFrom()),
                new SqlParameterValue(Types.DATE, r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo())), actor,
                enterCd, r.ruleId());
    }

    public int deleteRule(String enterCd, long ruleId) {
        return jdbc.update("DELETE FROM pay_journal_rule WHERE enter_cd = ? AND rule_id = ?", enterCd, ruleId);
    }

    /** 같은 법인의 기준 저장을 줄 세운다(기간 겹침 검사가 동시에 통과하지 않게). */
    public void lockEnter(String enterCd) {
        jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    /** 확정 대장에 나온 항목(최근 이름). 실지급액(NET)은 서비스가 더한다. */
    public List<Candidate> candidates(String enterCd) {
        return jdbc.query("SELECT line_kind, item_code, MAX(item_name) KEEP (DENSE_RANK LAST ORDER BY run_id, confirm_no)"
                + " FROM pay_ledger_line WHERE enter_cd = ? GROUP BY line_kind, item_code ORDER BY line_kind, item_code",
                (rs, n) -> new Candidate(rs.getString(1), rs.getString(2), rs.getString(3)), enterCd);
    }

    public Setting setting(String enterCd) {
        return jdbc.query("SELECT accounting_unit, vendor_code, employer_mode FROM pay_journal_setting WHERE enter_cd = ?",
                (rs, n) -> new Setting(rs.getString(1), rs.getString(2), rs.getString(3)), enterCd).stream().findFirst()
                .orElse(new Setting(null, null));
    }

    public void saveSetting(String enterCd, Setting s, String actor) {
        var unit = varchar(s.accountingUnit());
        var vendor = varchar(s.vendorCode());
        String mode = s.includeEmployer() ? "INCLUDE" : "EXCLUDE";
        jdbc.update("MERGE INTO pay_journal_setting t USING (SELECT ? enter_cd FROM dual) s ON (t.enter_cd = s.enter_cd)"
                + " WHEN MATCHED THEN UPDATE SET accounting_unit = ?, vendor_code = ?, employer_mode = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHEN NOT MATCHED THEN INSERT (enter_cd, accounting_unit, vendor_code,"
                + " employer_mode, updated_by) VALUES (?, ?, ?, ?, ?)", enterCd, unit, vendor, mode, actor, enterCd, unit,
                vendor, mode, actor);
    }

    // ---- 생성 이력 ----

    /** 최근 순. */
    public List<Journal> journals(String enterCd, long runId) {
        return jdbc.query("SELECT " + JOURNAL_COLS + " ORDER BY generation DESC", PayJournalStore::journal, enterCd,
                runId);
    }

    public Optional<Journal> journal(String enterCd, long runId, int generation) {
        return jdbc.query("SELECT " + JOURNAL_COLS + " AND generation = ?", PayJournalStore::journal, enterCd, runId,
                generation).stream().findFirst();
    }

    public List<JLine> lines(String enterCd, long runId, int generation) {
        return jdbc.query("SELECT line_no, side, account_code, account_name, unit_type, unit_code, unit_name, line_kind,"
                + " item_code, item_name, amount FROM pay_journal_line WHERE enter_cd = ? AND run_id = ?"
                + " AND generation = ? ORDER BY line_no", (rs, n) -> new JLine(rs.getInt(1), rs.getString(2),
                        rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getString(8), rs.getString(9), rs.getString(10), rs.getLong(11)), enterCd, runId, generation);
    }

    public void insert(String enterCd, Journal j, List<JLine> lines) {
        jdbc.update("INSERT INTO pay_journal (enter_cd, run_id, generation, confirm_no, status, journal_date,"
                + " accounting_unit, vendor_code, debit_total, credit_total, line_count, reason, created_by)"
                + " VALUES (?, ?, ?, ?, 'GENERATED', ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, j.runId(), j.generation(),
                j.confirmNo(), Date.valueOf(j.journalDate()), varchar(j.accountingUnit()), varchar(j.vendorCode()),
                j.debitTotal(), j.creditTotal(), lines.size(), varchar(j.reason()), j.createdBy());
        jdbc.batchUpdate("INSERT INTO pay_journal_line (enter_cd, run_id, generation, line_no, side, account_code,"
                + " account_name, unit_type, unit_code, unit_name, line_kind, item_code, item_name, amount)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", lines, 200, (ps, l) -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, j.runId());
                    ps.setInt(3, j.generation());
                    ps.setInt(4, l.lineNo());
                    ps.setString(5, l.side());
                    ps.setString(6, l.accountCode());
                    ps.setString(7, l.accountName());
                    ps.setString(8, l.unitType());
                    ps.setString(9, l.unitCode());
                    ps.setString(10, cut(l.unitName(), 200));
                    ps.setString(11, l.kind());
                    ps.setString(12, l.itemCode());
                    ps.setString(13, cut(l.itemName(), 100));
                    ps.setLong(14, l.amount());
                });
    }

    public int cancel(String enterCd, long runId, int generation, String actor, String reason) {
        return jdbc.update("UPDATE pay_journal SET status = 'CANCELLED', cancelled_by = ?, cancelled_at = SYSTIMESTAMP,"
                + " cancel_reason = ? WHERE enter_cd = ? AND run_id = ? AND generation = ? AND status = 'GENERATED'",
                actor, reason, enterCd, runId, generation);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    private static Rule rule(ResultSet rs, int n) throws SQLException {
        Date to = rs.getDate(10);
        return new Rule(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getDate(9).toLocalDate(),
                to == null ? null : to.toLocalDate());
    }

    private static Journal journal(ResultSet rs, int n) throws SQLException {
        Timestamp cancelled = rs.getTimestamp(15);
        return new Journal(rs.getLong(1), rs.getInt(2), rs.getInt(3), rs.getString(4), rs.getDate(5).toLocalDate(),
                rs.getString(6), rs.getString(7), rs.getLong(8), rs.getLong(9), rs.getInt(10), rs.getString(11),
                rs.getString(12), rs.getTimestamp(13).toLocalDateTime(), rs.getString(14),
                cancelled == null ? null : cancelled.toLocalDateTime(), rs.getString(16));
    }
}
