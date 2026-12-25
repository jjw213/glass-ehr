package com.glassehr.payroll;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** pay_result·pay_result_item·pay_result_warning(V135, #417) 읽기·쓰기. 모든 조회에 법인 조건을 붙인다. */
@Repository
public class PayCalcStore {

    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");

    private final JdbcTemplate jdbc;

    public PayCalcStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record ResultRow(long empId, long gross, long taxable, long nontax, int warningCount, long calcVersion,
            String calculatedBy, LocalDateTime calculatedAt) {
    }

    public record ItemRow(long empId, String itemCode, String itemName, int sortSeq, long amount, Long quantity,
            long taxable, long nontax, String nontaxKind, String basisText) {
    }

    public record WarningRow(long empId, int seq, String itemCode, String warnCode, String message) {
    }

    /** 다음 계산 버전(차수 안에서 1, 2, …). */
    public long nextVersion(String enterCd, long runId) {
        Long v = jdbc.queryForObject("SELECT NVL(MAX(calc_version), 0) + 1 FROM pay_result WHERE enter_cd = ?"
                + " AND run_id = ?", Long.class, enterCd, runId);
        return v == null ? 1L : v;
    }

    /** 이전 결과를 지운다(항목·경고는 ON DELETE CASCADE). */
    public void deleteRun(String enterCd, long runId) {
        jdbc.update("DELETE FROM pay_result WHERE enter_cd = ? AND run_id = ?", enterCd, runId);
    }

    /**
     * 같은 한도 기간(MONTH: 같은 귀속월, YEAR: 같은 해)에 다른 차수가 이미 쓴 비과세 금액(설계 4.1 5단계).
     * 이 차수의 결과는 다시 계산하며 지우므로 빼고 센다.
     */
    public long usedNontax(String enterCd, long empId, String kind, long exceptRunId, YearMonth from, YearMonth to) {
        Long v = jdbc.queryForObject("SELECT NVL(SUM(i.nontax), 0) FROM pay_result_item i"
                + " JOIN pay_run r ON r.enter_cd = i.enter_cd AND r.run_id = i.run_id"
                + " WHERE i.enter_cd = ? AND i.emp_id = ? AND i.nontax_kind = ? AND i.run_id <> ?"
                + " AND r.pay_month BETWEEN ? AND ?", Long.class, enterCd, empId, kind, exceptRunId,
                from.format(YYYYMM), to.format(YYYYMM));
        return v == null ? 0L : v;
    }

    public void insert(String enterCd, long runId, PayCalcEngine.Result r, List<String> nontaxKinds,
            long version, String actor) {
        jdbc.update("INSERT INTO pay_result (enter_cd, run_id, emp_id, gross, taxable, nontax, warning_count,"
                + " calc_version, calculated_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, runId, r.empId(),
                r.gross(), r.taxable(), r.nontax(), r.warnings().size(), version, actor);
        int seq = 0;
        for (PayCalcEngine.Line l : r.lines()) {
            String ids = l.inputIds().isEmpty() ? null
                    : l.inputIds().stream().map(String::valueOf).collect(Collectors.joining(","));
            jdbc.update("INSERT INTO pay_result_item (enter_cd, run_id, emp_id, item_code, item_name, sort_seq,"
                    + " amount, quantity, taxable, nontax, nontax_kind, basis_text, input_ids)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, runId, r.empId(), l.code(),
                    l.name(), seq, l.amount(), l.quantity(), l.taxable(), l.nontax(), nontaxKinds.get(seq),
                    cut(l.basis(), 1000), cut(ids, 4000));
            seq++;
        }
        int w = 0;
        for (PayCalcEngine.Warning x : r.warnings()) {
            jdbc.update("INSERT INTO pay_result_warning (enter_cd, run_id, emp_id, seq, item_code, warn_code, message)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?)", enterCd, runId, r.empId(), w++, x.itemCode(), x.code(),
                    cut(x.message(), 500));
        }
    }

    public List<ResultRow> results(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, gross, taxable, nontax, warning_count, calc_version, calculated_by,"
                + " calculated_at FROM pay_result WHERE enter_cd = ? AND run_id = ? ORDER BY emp_id",
                (rs, n) -> new ResultRow(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getInt(5),
                        rs.getLong(6), rs.getString(7), rs.getTimestamp(8).toLocalDateTime()), enterCd, runId);
    }

    public List<ItemRow> items(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, item_code, item_name, sort_seq, amount, quantity, taxable, nontax,"
                + " nontax_kind, basis_text FROM pay_result_item WHERE enter_cd = ? AND run_id = ?"
                + " ORDER BY emp_id, sort_seq", (rs, n) -> {
                    long q = rs.getLong(6);
                    Long quantity = rs.wasNull() ? null : q;
                    return new ItemRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getLong(5),
                            quantity, rs.getLong(7), rs.getLong(8), rs.getString(9), rs.getString(10));
                }, enterCd, runId);
    }

    public List<WarningRow> warnings(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, seq, item_code, warn_code, message FROM pay_result_warning"
                + " WHERE enter_cd = ? AND run_id = ? ORDER BY emp_id, seq",
                (rs, n) -> new WarningRow(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)), enterCd, runId);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
