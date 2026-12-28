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
