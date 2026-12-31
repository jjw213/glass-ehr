package com.glassehr.payroll;

import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantKeyedData;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.payroll.PayEmpInfoStore.Cipher;
import java.sql.Date;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PayTransferStore implements TenantKeyedData {
    private final JdbcTemplate jdbc;
    private final RrnCrypto crypto;

    public PayTransferStore(JdbcTemplate jdbc, RrnCrypto crypto) {
        this.jdbc = jdbc;
        this.crypto = crypto;
    }

    record Account(Cipher cipher, String bank, String holder) {}
    public record History(int generation, int confirmNo, String createdBy, LocalDateTime createdAt,
            int sentCount, int excludedCount, long sentTotal, long excludedTotal, long netTotal, String fileHash) {}

    // NO_ACCOUNT와 동일하게 지급일 양 끝을 포함한다. 암호문과 은행·예금주를 한 시점에 읽는다.
    List<Account> accounts(String enter, PayLedgerStore.Head head) {
        Date day = Date.valueOf(head.payDate());
        return jdbc.query("""
                SELECT a.account_id, a.emp_id, a.account_no_enc, a.key_version, a.bank_code, a.holder_name
                  FROM pay_emp_account a JOIN pay_ledger_emp e ON e.enter_cd=a.enter_cd AND e.emp_id=a.emp_id
                 WHERE e.enter_cd=? AND e.run_id=? AND e.confirm_no=? AND a.effective_from<=?
                   AND (a.effective_to IS NULL OR a.effective_to>=?)
                """, (r, n) -> new Account(new Cipher(r.getLong(1), enter, r.getLong(2), r.getBytes(3),
                        r.getInt(4)), r.getString(5), r.getString(6)), enter, head.runId(), head.confirmNo(), day, day);
    }

    List<History> history(String enter, long run) {
        return jdbc.query("""
                SELECT generation, confirm_no, created_by, created_at, sent_count, excluded_count, sent_total,
                       excluded_total, net_total, file_hash FROM pay_transfer
                 WHERE enter_cd=? AND run_id=? ORDER BY generation DESC
                """, (r, n) -> new History(r.getInt(1), r.getInt(2), r.getString(3), r.getTimestamp(4).toLocalDateTime(),
                r.getInt(5), r.getInt(6), r.getLong(7), r.getLong(8), r.getLong(9), r.getString(10)), enter, run);
    }

    void save(String enter, String actor, long run, PayTransferService.View view, String hash,
            java.util.Map<Long, Account> accounts) {
        int generation = view.history().isEmpty() ? 1 : view.history().get(0).generation() + 1;
        var sent = view.rows().stream().filter(r -> r.reason() == null).toList();
        jdbc.update("""
                INSERT INTO pay_transfer (enter_cd,run_id,generation,confirm_no,created_by,sent_count,excluded_count,
                       sent_total,excluded_total,net_total,file_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, enter, run, generation, view.confirmNo(), actor, sent.size(), view.rows().size() - sent.size(),
                view.sentTotal(), view.excludedTotal(), view.netTotal(), hash);
        if (sent.isEmpty()) return;
        jdbc.batchUpdate("""
                INSERT INTO pay_transfer_account (enter_cd,run_id,generation,emp_id,bank,account_no_enc,key_version,
                       holder_name,amount) VALUES (?,?,?,?,?,?,?,?,?)
                """, sent, 200, (ps, row) -> {
            Cipher c = accounts.get(row.empId()).cipher();
            ps.setString(1, enter);
            ps.setLong(2, run);
            ps.setInt(3, generation);
            ps.setLong(4, row.empId());
            ps.setString(5, row.bank());
            ps.setBytes(6, c.sealed());
            ps.setInt(7, c.keyVersion());
            ps.setString(8, row.holder());
            ps.setLong(9, row.net());
        });
    }

    private static final String TENANT = " FROM pay_transfer_account WHERE enter_cd IN"
            + " (SELECT enter_cd FROM enter_company WHERE tenant_id=?)";

    @Override public long countForTenant(String tenant) {
        return jdbc.queryForObject("SELECT COUNT(*)" + TENANT, Long.class, tenant);
    }

    @Override public long countPendingForTenant(String tenant, int version) {
        return jdbc.queryForObject("SELECT COUNT(*)" + TENANT + " AND key_version<>?", Long.class, tenant, version);
    }

    @Override public Batch reencrypt(String tenant, TenantRrnKeys keys, TenantRrnKeys.DataKey current, long after, int limit) {
        List<Cipher> rows = jdbc.query("SELECT snapshot_id, enter_cd, emp_id, account_no_enc, key_version" + TENANT
                + " AND snapshot_id IN (SELECT snapshot_id" + TENANT
                + " AND key_version<>? AND snapshot_id>? ORDER BY snapshot_id FETCH FIRST " + Math.max(1, limit)
                + " ROWS ONLY) AND key_version<>? ORDER BY snapshot_id FOR UPDATE",
                (r,n) -> new Cipher(r.getLong(1), r.getString(2), r.getLong(3), r.getBytes(4), r.getInt(5)),
                tenant, tenant, current.version(), after, current.version());
        return PayEmpAccountService.rekey(rows, tenant, keys, current, after, crypto, (c, bytes) ->
                jdbc.update("UPDATE pay_transfer_account SET account_no_enc=?,key_version=? WHERE enter_cd=? AND snapshot_id=?",
                        bytes, current.version(), c.enterCd(), c.id()));
    }
}
