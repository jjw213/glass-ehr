package com.glassehr.payroll;

import java.sql.Types;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 외부 급여 결과(V155, #423) 읽기·쓰기. 모든 조회에 법인 조건을 붙인다. 외부 사번 매핑은 외부 근태 가져오기의
 * att_import_emp_map(V113)을 읽기만 한다(같은 외부 시스템 사번을 한 번만 매핑).
 */
@Repository
public class PayExtStore {

    private final JdbcTemplate jdbc;

    public PayExtStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 외부 항목 매핑. ignore 면 itemCode 는 null. */
    public record ItemMap(String extCode, String itemCode, boolean ignore, String updatedBy, LocalDateTime updatedAt) {
    }

    /** 가져온 묶음(원본 파일 바이트는 싣지 않는다). */
    public record Batch(long batchId, long runId, String fileName, int empCount, String createdBy,
            LocalDateTime createdAt) {
    }

    /** 묶음의 사원·항목별 외부 금액(합친 뒤). */
    public record ExtRow(long empId, String itemCode, long amount) {
    }

    public record Installment(long sourceId, String referenceNo, long empId, String insurance, String payer,
            int installmentNo, long amount) {}

    List<Installment> installments(String enter, long runId) {
        return jdbc.query("""
                SELECT p.source_id,a.reference_no,p.emp_id,p.insurance,p.payer,p.installment_no,p.scheduled
                FROM pay_run r JOIN pay_run_target t ON t.enter_cd=r.enter_cd AND t.run_id=r.run_id
                JOIN pay_ins_installment_plan p ON p.enter_cd=t.enter_cd AND p.emp_id=t.emp_id
                    AND p.due_month=TO_DATE(r.pay_month||'01','YYYYMMDD')
                JOIN pay_ins_adjustment a ON a.enter_cd=p.enter_cd AND a.adjustment_id=p.source_id
                    AND a.source_kind=p.source_kind
                WHERE r.enter_cd=? AND r.run_id=? AND r.run_kind='REGULAR'
                ORDER BY p.emp_id,p.source_id
                """, (rs, i) -> new Installment(rs.getLong(1), rs.getString(2), rs.getLong(3),
                rs.getString(4), rs.getString(5), rs.getInt(6), rs.getLong(7)), enter, runId);
    }

    void clearAdjustments(String enter, long runId) {
        jdbc.update("""
                DELETE FROM pay_ins_settlement WHERE enter_cd=? AND run_id=? AND source_kind IN ('GENERAL','ANNUAL')
                """, enter, runId);
    }

    // ---- 매핑 ----

    public List<ItemMap> itemMaps(String enterCd) {
        return jdbc.query("SELECT ext_code, item_code, ignore_yn, updated_by, updated_at FROM pay_ext_item_map"
                + " WHERE enter_cd = ? ORDER BY ext_code", (rs, n) -> new ItemMap(rs.getString(1), rs.getString(2),
                        "Y".equals(rs.getString(3)), rs.getString(4), rs.getTimestamp(5).toLocalDateTime()),
                enterCd);
    }

    public void saveItemMap(String enterCd, String extCode, String itemCode, boolean ignore, String actor) {
        var target = new SqlParameterValue(Types.VARCHAR, itemCode);
        jdbc.update("MERGE INTO pay_ext_item_map m USING (SELECT ? enter_cd, ? ext_code FROM dual) s"
                + " ON (m.enter_cd = s.enter_cd AND m.ext_code = s.ext_code)"
                + " WHEN MATCHED THEN UPDATE SET item_code = ?, ignore_yn = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHEN NOT MATCHED THEN INSERT (enter_cd, ext_code, item_code, ignore_yn, updated_by)"
                + " VALUES (s.enter_cd, s.ext_code, ?, ?, ?)",
                enterCd, extCode, target, ignore ? "Y" : "N", actor, target, ignore ? "Y" : "N", actor);
    }

    public int deleteItemMap(String enterCd, String extCode) {
        return jdbc.update("DELETE FROM pay_ext_item_map WHERE enter_cd = ? AND ext_code = ?", enterCd, extCode);
    }

    /** 외부 사번 → 사원 id(외부 근태 가져오기와 같은 매핑). */
    public Map<String, Long> extEmpMaps(String enterCd) {
        Map<String, Long> out = new HashMap<>();
        jdbc.query("SELECT ext_emp_no, emp_id FROM att_import_emp_map WHERE enter_cd = ?",
                rs -> {
                    out.put(rs.getString(1), rs.getLong(2));
                }, enterCd);
        return out;
    }

    // ---- 묶음 ----

    public long insertBatch(String enterCd, long runId, String fileName, byte[] file, int empCount, String actor) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO pay_ext_batch (enter_cd, run_id, file_name, file_data, emp_count,"
                    + " created_by) VALUES (?, ?, ?, ?, ?, ?)", new String[] {"batch_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, runId);
            ps.setString(3, fileName);
            ps.setBytes(4, file);
            ps.setInt(5, empCount);
            ps.setString(6, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public void insertEmployees(String enterCd, long batchId, List<Long> empIds) {
        jdbc.batchUpdate("INSERT INTO pay_ext_batch_emp (enter_cd, batch_id, emp_id) VALUES (?, ?, ?)",
                empIds, 500, (ps, empId) -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, batchId);
                    ps.setLong(3, empId);
                });
    }

    public record Statement(long empId, Long gross, Long deduction, Long net, String basis,
            Integer days, Long minutes, Long overtime, Long night, Long holiday) {
        boolean matches(long pay, long deduct) {
            return gross != null && deduction != null && net != null
                    && gross == pay && deduction == deduct && net == pay - deduct;
        }
    }

    public void saveStatements(String enterCd, long batchId, List<Statement> statements) {
        jdbc.batchUpdate("UPDATE pay_ext_batch_emp SET gross=?, deduction_total=?, net=?, basis_text=?,"
                + " work_days=?, work_minutes=?, overtime_min=?, night_min=?, holiday_min=?"
                + " WHERE enter_cd=? AND batch_id=? AND emp_id=?", statements, 500, (ps, s) -> {
            ps.setObject(1, s.gross(), Types.NUMERIC);
            ps.setObject(2, s.deduction(), Types.NUMERIC);
            ps.setObject(3, s.net(), Types.NUMERIC);
            ps.setString(4, s.basis());
            ps.setObject(5, s.days(), Types.NUMERIC);
            ps.setObject(6, s.minutes(), Types.NUMERIC);
            ps.setObject(7, s.overtime(), Types.NUMERIC);
            ps.setObject(8, s.night(), Types.NUMERIC);
            ps.setObject(9, s.holiday(), Types.NUMERIC);
            ps.setString(10, enterCd);
            ps.setLong(11, batchId);
            ps.setLong(12, s.empId());
        });
    }

    public Map<Long, Statement> statements(String enterCd, long runId, long batchId) {
        Map<Long, Statement> out = new HashMap<>();
        jdbc.query("SELECT e.emp_id, e.gross, e.deduction_total, e.net, e.basis_text, e.work_days,"
                + " e.work_minutes, e.overtime_min, e.night_min, e.holiday_min FROM pay_ext_batch_emp e"
                + " JOIN pay_ext_batch b ON b.enter_cd=e.enter_cd AND b.batch_id=e.batch_id"
                + " WHERE b.enter_cd=? AND b.run_id=? AND b.batch_id=?", rs -> {
            long id = rs.getLong(1);
            out.put(id, new Statement(id, rs.getObject(2, Long.class), rs.getObject(3, Long.class),
                    rs.getObject(4, Long.class), rs.getString(5), rs.getObject(6, Integer.class),
                    rs.getObject(7, Long.class), rs.getObject(8, Long.class), rs.getObject(9, Long.class),
                    rs.getObject(10, Long.class)));
        }, enterCd, runId, batchId);
        return out;
    }

    public List<Long> employeeIds(String enterCd, long batchId) {
        return jdbc.queryForList("SELECT emp_id FROM pay_ext_batch_emp WHERE enter_cd = ? AND batch_id = ?",
                Long.class, enterCd, batchId);
    }

    public void insertRows(String enterCd, long batchId, List<ExtRow> rows) {
        jdbc.batchUpdate("INSERT INTO pay_ext_row (enter_cd, batch_id, emp_id, item_code, amount) VALUES (?, ?, ?, ?, ?)",
                rows, 500, (ps, r) -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, batchId);
                    ps.setLong(3, r.empId());
                    ps.setString(4, r.itemCode());
                    ps.setLong(5, r.amount());
                });
    }

    private static final String BATCH_COLUMNS = "batch_id, run_id, file_name, emp_count, created_by, created_at";

    /** 차수의 묶음(최근 것 먼저). */
    public List<Batch> batches(String enterCd, long runId) {
        return jdbc.query("SELECT " + BATCH_COLUMNS + " FROM pay_ext_batch WHERE enter_cd = ? AND run_id = ?"
                + " ORDER BY batch_id DESC", PayExtStore::batch, enterCd, runId);
    }

    public Optional<Batch> batch(String enterCd, long runId, long batchId) {
        return jdbc.query("SELECT " + BATCH_COLUMNS + " FROM pay_ext_batch WHERE enter_cd = ? AND run_id = ?"
                + " AND batch_id = ?", PayExtStore::batch, enterCd, runId, batchId).stream().findFirst();
    }

    public List<ExtRow> rows(String enterCd, long batchId) {
        return jdbc.query("SELECT emp_id, item_code, amount FROM pay_ext_row WHERE enter_cd = ? AND batch_id = ?",
                (rs, n) -> new ExtRow(rs.getLong(1), rs.getString(2), rs.getLong(3)), enterCd, batchId);
    }

    private static Batch batch(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Batch(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getInt(4), rs.getString(5),
                rs.getTimestamp(6).toLocalDateTime());
    }
}
