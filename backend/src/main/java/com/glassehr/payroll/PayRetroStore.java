package com.glassehr.payroll;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 임금 인상 소급 반영 내역(#511, V167). 모든 쿼리는 법인으로 거른다. */
@Repository
public class PayRetroStore {

    static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");

    private final JdbcTemplate jdbc;

    public PayRetroStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Setting(String taxableItem, String nontaxItem) {
    }

    /** 지급 차수에 반영 중인 사원별 소급 합계(일반 산정액, 세액 차액, 신고 시 과세 전환액). */
    public record RunRetro(long taxable, long nontax, long incomeTax, long localTax, long flatNontax) {
        RunRetro(long taxable, long nontax, long incomeTax, long localTax) {
            this(taxable, nontax, incomeTax, localTax, 0);
        }
    }

    public record Batch(long batchId, long runId, LocalDate effectiveFrom, String toMonth, String reason, String status,
            String createdBy, LocalDateTime createdAt) {
    }

    public record Line(long batchId, long empId, String origMonth, long origRunId, String wageType, long wageAmount,
            long taxableDiff, long nontaxDiff, long incomeTaxDiff, long localTaxDiff, String status, long flatNontaxDiff) {
    }

    public record Item(long batchId, long empId, String origMonth, String itemCode, String itemName, long paidAmount,
            long recalcAmount, long diffAmount, long diffTaxable, long diffNontax, String nontaxKind) {
    }

    /** 이미 지급(확정·지급 차수)했거나 다른 차수에 반영 중인 같은 사원·귀속월의 소급분 합계. */
    public record Prior(Map<String, long[]> items, long incomeTax, long localTax) {
    }

    public Optional<Setting> setting(String enterCd) {
        return jdbc.query("SELECT taxable_item_code, nontax_item_code FROM pay_retro_setting WHERE enter_cd = ?",
                (rs, n) -> new Setting(rs.getString(1), rs.getString(2)), enterCd).stream().findFirst();
    }

    public Optional<Setting> lockSetting(String enterCd) {
        return jdbc.query("SELECT taxable_item_code, nontax_item_code FROM pay_retro_setting WHERE enter_cd = ? FOR UPDATE",
                (rs, n) -> new Setting(rs.getString(1), rs.getString(2)), enterCd).stream().findFirst();
    }

    public boolean hasActiveLines(String enterCd) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM pay_retro_line WHERE enter_cd = ? AND status = 'ACTIVE'"
                + " AND ROWNUM = 1", Integer.class, enterCd) > 0;
    }

    public void saveSetting(String enterCd, Setting s, String actor) {
        jdbc.update("""
                MERGE INTO pay_retro_setting t USING (SELECT ? enter_cd FROM dual) s ON (t.enter_cd = s.enter_cd)
                WHEN MATCHED THEN UPDATE SET taxable_item_code = ?, nontax_item_code = ?, updated_by = ?,
                    updated_at = SYSTIMESTAMP
                WHEN NOT MATCHED THEN INSERT (enter_cd, taxable_item_code, nontax_item_code, updated_by)
                    VALUES (?, ?, ?, ?)
                """, enterCd, s.taxableItem(), s.nontaxItem(), actor, enterCd, s.taxableItem(), s.nontaxItem(), actor);
    }

    public Map<Long, RunRetro> forRun(String enterCd, long runId) {
        return jdbc.query("""
                SELECT l.emp_id, SUM(l.taxable_diff), SUM(l.nontax_diff), SUM(l.income_tax_diff), SUM(l.local_tax_diff),
                       SUM(l.flat_nontax_diff)
                FROM pay_retro_line l JOIN pay_retro_batch b ON b.enter_cd = l.enter_cd AND b.batch_id = l.batch_id
                WHERE l.enter_cd = ? AND b.run_id = ? AND b.status = 'APPLIED' AND l.status = 'ACTIVE'
                GROUP BY l.emp_id
                """, rs -> {
                    Map<Long, RunRetro> m = new HashMap<>();
                    while (rs.next()) {
                        m.put(rs.getLong(1), new RunRetro(rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5), rs.getLong(6)));
                    }
                    return m;
                }, enterCd, runId);
    }

    /**
     * 같은 사원·원래 귀속월에서 이미 반영된 소급분(이 차수 것은 빼고). 확정·지급 차수뿐 아니라 다른 열린 차수도 센다 —
     * 그 차수는 서비스가 먼저 막는다. items 값은 [금액, 과세, 비과세].
     */
    public Prior prior(String enterCd, long empId, String origMonth, long exceptRunId) {
        Map<String, long[]> items = new HashMap<>();
        jdbc.query("""
                SELECT i.item_code, SUM(i.diff_amount), SUM(i.diff_taxable), SUM(i.diff_nontax)
                FROM pay_retro_item i
                JOIN pay_retro_line l ON l.enter_cd = i.enter_cd AND l.batch_id = i.batch_id AND l.emp_id = i.emp_id
                     AND l.orig_month = i.orig_month
                JOIN pay_retro_batch b ON b.enter_cd = l.enter_cd AND b.batch_id = l.batch_id
                WHERE i.enter_cd = ? AND i.emp_id = ? AND i.orig_month = ? AND b.run_id <> ?
                  AND b.status = 'APPLIED' AND l.status = 'ACTIVE'
                GROUP BY i.item_code
                """, rs -> {
                    items.put(rs.getString(1), new long[] {rs.getLong(2), rs.getLong(3), rs.getLong(4)});
                }, enterCd, empId, origMonth, exceptRunId);
        long[] tax = jdbc.query("""
                SELECT NVL(SUM(l.income_tax_diff), 0), NVL(SUM(l.local_tax_diff), 0)
                FROM pay_retro_line l JOIN pay_retro_batch b ON b.enter_cd = l.enter_cd AND b.batch_id = l.batch_id
                WHERE l.enter_cd = ? AND l.emp_id = ? AND l.orig_month = ? AND b.run_id <> ?
                  AND b.status = 'APPLIED' AND l.status = 'ACTIVE'
                """, rs -> {
                    rs.next();
                    return new long[] {rs.getLong(1), rs.getLong(2)};
                }, enterCd, empId, origMonth, exceptRunId);
        return new Prior(items, tax[0], tax[1]);
    }

    /** 같은 사원·원래 귀속월을 반영 중인 다른 미확정 차수 ID(중복 반영 차단). */
    public List<Long> openRunsWith(String enterCd, long empId, String origMonth, long exceptRunId) {
        return jdbc.queryForList("""
                SELECT DISTINCT b.run_id FROM pay_retro_line l
                JOIN pay_retro_batch b ON b.enter_cd = l.enter_cd AND b.batch_id = l.batch_id
                JOIN pay_run r ON r.enter_cd = b.enter_cd AND r.run_id = b.run_id
                WHERE l.enter_cd = ? AND l.emp_id = ? AND l.orig_month = ? AND b.run_id <> ?
                  AND b.status = 'APPLIED' AND l.status = 'ACTIVE' AND r.stage IN ('INPUT', 'CALCULATED')
                """, Long.class, enterCd, empId, origMonth, exceptRunId);
    }

    /**
     * 수기 소급 조정과의 충돌(설계 10.2): 같은 사원·원래 귀속월·항목으로, 원래 귀속월보다 뒤 귀속월에 넣은 MANUAL 행.
     * 반환은 "입력 귀속월 항목코드" 목록.
     */
    public List<String> manualConflicts(String enterCd, long empId, String origMonth, List<String> itemCodes) {
        if (itemCodes.isEmpty()) return List.of();
        String marks = String.join(",", itemCodes.stream().map(c -> "?").toList());
        Object[] args = new Object[3 + itemCodes.size()];
        args[0] = enterCd;
        args[1] = empId;
        args[2] = origMonth;
        for (int i = 0; i < itemCodes.size(); i++) args[3 + i] = itemCodes.get(i);
        return jdbc.queryForList("SELECT pay_month || ' ' || item_code FROM payroll_input WHERE enter_cd = ?"
                + " AND emp_id = ? AND source_type = 'MANUAL' AND status = 'ACTIVE' AND source_ref = ?"
                + " AND pay_month > source_ref AND item_code IN (" + marks + ") ORDER BY pay_month, item_code",
                String.class, args);
    }

    public long insertBatch(String enterCd, long runId, LocalDate from, YearMonth to, String reason, String actor) {
        var key = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var ps = c.prepareStatement("INSERT INTO pay_retro_batch (enter_cd, run_id, effective_from, to_month, reason,"
                    + " created_by) VALUES (?, ?, ?, ?, ?, ?)", new String[] {"batch_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, runId);
            ps.setDate(3, Date.valueOf(from));
            ps.setString(4, to.format(YYYYMM));
            ps.setString(5, reason);
            ps.setString(6, actor);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    public void insertLine(String enterCd, Line l, List<Item> items) {
        jdbc.update("""
                INSERT INTO pay_retro_line (enter_cd, batch_id, emp_id, orig_month, orig_run_id, wage_type, wage_amount,
                    taxable_diff, nontax_diff, income_tax_diff, local_tax_diff, flat_nontax_diff)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, enterCd, l.batchId(), l.empId(), l.origMonth(), l.origRunId(), l.wageType(), l.wageAmount(),
                l.taxableDiff(), l.nontaxDiff(), l.incomeTaxDiff(), l.localTaxDiff(), l.flatNontaxDiff());
        for (Item i : items) {
            jdbc.update("""
                    INSERT INTO pay_retro_item (enter_cd, batch_id, emp_id, orig_month, item_code, item_name, paid_amount,
                        recalc_amount, diff_amount, diff_taxable, diff_nontax, nontax_kind)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, enterCd, l.batchId(), l.empId(), l.origMonth(), i.itemCode(), i.itemName(), i.paidAmount(),
                    i.recalcAmount(), i.diffAmount(), i.diffTaxable(), i.diffNontax(), i.nontaxKind());
        }
    }

    record ActiveNontax(long origRunId, long empId, String kind, long amount) {}

    /** 연간 사용액에 이미 포함되어 있는 이 지급 차수의 교체 전 차액. */
    List<ActiveNontax> activeNontax(String enterCd, long runId) {
        return jdbc.query("""
                SELECT l.orig_run_id, l.emp_id, i.nontax_kind, SUM(i.diff_nontax)
                FROM pay_retro_batch b
                JOIN pay_retro_line l ON l.enter_cd = b.enter_cd AND l.batch_id = b.batch_id
                JOIN pay_retro_item i ON i.enter_cd = l.enter_cd AND i.batch_id = l.batch_id
                    AND i.emp_id = l.emp_id AND i.orig_month = l.orig_month
                WHERE b.enter_cd = ? AND b.run_id = ? AND b.status = 'APPLIED' AND l.status = 'ACTIVE'
                  AND i.nontax_kind IS NOT NULL AND i.diff_nontax <> 0
                GROUP BY l.orig_run_id, l.emp_id, i.nontax_kind
                """, (rs, n) -> new ActiveNontax(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4)),
                enterCd, runId);
    }

    public boolean hasActiveLine(String enterCd, long runId, long empId, String origMonth) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM pay_retro_line l
                JOIN pay_retro_batch b ON b.enter_cd = l.enter_cd AND b.batch_id = l.batch_id
                WHERE l.enter_cd = ? AND b.run_id = ? AND l.emp_id = ? AND l.orig_month = ?
                  AND b.status = 'APPLIED' AND l.status = 'ACTIVE' AND ROWNUM = 1
                """, Integer.class, enterCd, runId, empId, origMonth) > 0;
    }

    /** 이 차수에서 같은 사원·귀속월을 반영 중인 이전 내역을 교체(REPLACED) 처리한다. */
    public int replaceActive(String enterCd, long runId, long empId, String origMonth) {
        return jdbc.update("""
                UPDATE pay_retro_line l SET status = 'REPLACED'
                WHERE l.enter_cd = ? AND l.emp_id = ? AND l.orig_month = ? AND l.status = 'ACTIVE'
                  AND EXISTS (SELECT 1 FROM pay_retro_batch b WHERE b.enter_cd = l.enter_cd AND b.batch_id = l.batch_id
                              AND b.run_id = ? AND b.status = 'APPLIED')
                """, enterCd, empId, origMonth, runId);
    }

    public List<Batch> batches(String enterCd, long runId) {
        return jdbc.query("SELECT batch_id, run_id, effective_from, to_month, reason, status, created_by, created_at"
                + " FROM pay_retro_batch WHERE enter_cd = ? AND run_id = ? ORDER BY batch_id DESC", (rs, n) ->
                new Batch(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getTimestamp(8).toLocalDateTime()), enterCd, runId);
    }

    public Optional<Batch> lockBatch(String enterCd, long batchId) {
        return jdbc.query("SELECT batch_id, run_id, effective_from, to_month, reason, status, created_by, created_at"
                + " FROM pay_retro_batch WHERE enter_cd = ? AND batch_id = ? FOR UPDATE", (rs, n) ->
                new Batch(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getTimestamp(8).toLocalDateTime()), enterCd, batchId)
                .stream().findFirst();
    }

    public List<Line> lines(String enterCd, long batchId) {
        return jdbc.query("""
                SELECT batch_id, emp_id, orig_month, orig_run_id, wage_type, wage_amount, taxable_diff, nontax_diff,
                       income_tax_diff, local_tax_diff, status, flat_nontax_diff
                FROM pay_retro_line WHERE enter_cd = ? AND batch_id = ? ORDER BY emp_id, orig_month
                """, (rs, n) -> new Line(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getString(11), rs.getLong(12)),
                enterCd, batchId);
    }

    public List<Item> items(String enterCd, long batchId) {
        return jdbc.query("""
                SELECT batch_id, emp_id, orig_month, item_code, item_name, paid_amount, recalc_amount, diff_amount,
                       diff_taxable, diff_nontax, nontax_kind
                FROM pay_retro_item WHERE enter_cd = ? AND batch_id = ? ORDER BY emp_id, orig_month, item_code
                """, (rs, n) -> new Item(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getString(11)),
                enterCd, batchId);
    }

    public void cancelBatch(String enterCd, long batchId, String actor) {
        jdbc.update("UPDATE pay_retro_line SET status = 'CANCELLED' WHERE enter_cd = ? AND batch_id = ?"
                + " AND status = 'ACTIVE'", enterCd, batchId);
        jdbc.update("UPDATE pay_retro_batch SET status = 'CANCELLED', cancelled_by = ?, cancelled_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND batch_id = ?", actor, enterCd, batchId);
    }
}
