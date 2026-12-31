package com.glassehr.payroll;

import com.glassehr.payroll.PayEmpInfoStore.Account;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class FormAccountStore {
    private final JdbcTemplate jdbc;
    FormAccountStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    record Row(String enter, long emp, long id, byte[] sealed, int version, Long appliedId,
            LocalDate from, Long priorId, LocalDate priorTo) {}

    private static final String SELECT = "SELECT enter_cd, emp_id, request_id, account_no_enc, account_key_version,"
            + " applied_account_id, applied_from, prior_account_id, prior_account_to FROM form_request WHERE ";
    private static final String TENANT = "enter_cd IN (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)";

    private static Row map(ResultSet rs, int i) throws SQLException {
        return new Row(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getBytes(4), rs.getInt(5),
                rs.getObject(6, Long.class), rs.getObject(7, LocalDate.class), rs.getObject(8, Long.class),
                rs.getObject(9, LocalDate.class));
    }

    void seal(String enter, long emp, long id, byte[] sealed, int version) {
        if (jdbc.update("UPDATE form_request SET account_no_enc = ?, account_key_version = ?"
                + " WHERE enter_cd = ? AND emp_id = ? AND request_id = ?", sealed, version, enter, emp, id) != 1) {
            throw PayrollInputException.notFound("계좌 변경 신청을 찾을 수 없어요");
        }
    }

    Row lock(String enter, long emp, long id) {
        return jdbc.query(SELECT + "enter_cd = ? AND emp_id = ? AND request_id = ?"
                + " AND status = 'APPROVED' AND account_no_enc IS NOT NULL FOR UPDATE",
                FormAccountStore::map, enter, emp, id).stream().findFirst().orElseThrow(
                        () -> PayrollInputException.conflict("승인된 계좌 변경 신청을 찾을 수 없어요"));
    }

    YearMonth latestConfirmed(String enter) {
        String month = jdbc.queryForObject("SELECT MAX(pay_month) FROM pay_run WHERE enter_cd = ?"
                + " AND stage IN ('CONFIRMED','PAID')", String.class, enter);
        return month == null ? null : YearMonth.parse(month, DateTimeFormatter.ofPattern("uuuuMM"));
    }

    // 이체와 같은 차수별 최신 확정본에서 해당 사원이 포함된 마지막 지급일만 본다.
    LocalDate latestConfirmedPayDate(String enter, long emp) {
        return jdbc.queryForObject("""
                SELECT MAX(c.pay_date)
                  FROM pay_run r JOIN pay_ledger_confirm c ON c.enter_cd = r.enter_cd AND c.run_id = r.run_id
                  JOIN pay_ledger_emp e ON e.enter_cd = c.enter_cd AND e.run_id = c.run_id AND e.confirm_no = c.confirm_no
                 WHERE r.enter_cd = ? AND e.emp_id = ? AND r.stage IN ('CONFIRMED','PAID')
                   AND c.confirm_no = (SELECT MAX(h.confirm_no) FROM pay_ledger_confirm h
                                        WHERE h.enter_cd = r.enter_cd AND h.run_id = r.run_id)
                """, LocalDate.class, enter, emp);
    }

    void applied(String enter, long id, Account account, Account prior, boolean shifted) {
        String notice = shifted ? " (급여 마감으로 " + account.effectiveFrom() + "부터 적용)" : null;
        if (jdbc.update("UPDATE form_request SET applied_account_id = ?, applied_from = ?, prior_account_id = ?,"
                + " prior_account_to = ?, title = title || ? WHERE enter_cd = ? AND request_id = ?"
                + " AND applied_account_id IS NULL", account.id(), account.effectiveFrom(),
                prior == null ? null : prior.id(), prior == null ? null : prior.effectiveTo(), notice, enter, id) != 1) {
            throw PayrollInputException.conflict("이미 반영된 계좌 변경 신청이에요");
        }
    }

    long count(String tenant, Integer version) {
        String sql = "SELECT COUNT(*) FROM form_request WHERE enter_cd IN"
                + " (SELECT enter_cd FROM enter_company WHERE tenant_id = ?) AND account_no_enc IS NOT NULL";
        return version == null ? jdbc.queryForObject(sql, Long.class, tenant)
                : jdbc.queryForObject(sql + " AND account_key_version <> ?", Long.class, tenant, version);
    }

    List<Row> pending(String tenant, int version, long after, int limit) {
        return jdbc.query(SELECT + TENANT + " AND request_id IN (SELECT request_id FROM form_request WHERE "
                + "enter_cd IN (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)"
                + " AND account_key_version <> ? AND request_id > ? ORDER BY request_id FETCH FIRST "
                + Math.max(1, limit) + " ROWS ONLY) AND account_key_version <> ? ORDER BY request_id FOR UPDATE",
                FormAccountStore::map, tenant, tenant, version, after, version);
    }
}
