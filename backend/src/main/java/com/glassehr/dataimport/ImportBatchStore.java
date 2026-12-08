package com.glassehr.dataimport;

import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** 가져오기 묶음(import_batch)과 묶음이 만든 건(import_batch_item) 기록(V072). 모든 조회는 법인 조건을 건다. */
@Repository
public class ImportBatchStore {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final JdbcTemplate jdbc;

    public ImportBatchStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 묶음 목록·되돌리기 응답. 만든 건의 이름(사번 등)은 넣지 않고 건수만. */
    public record BatchView(long batchId, String target, String fileName, int rowCount, String status,
            String createdBy, LocalDateTime createdAt, String undoneBy, LocalDateTime undoneAt) {
    }

    /** empId: 그 건의 사원(V073, #207). V072 때 만든 사원 묶음 행은 마이그레이션이 ref_id 로 채웠다. */
    public record Item(int rowNo, long refId, String refLabel, Long empId) {
    }

    /** 사원 화면 "가져온 기록"(#207). target: 대상 이름(EMPLOYEE·APPOINTMENT·CONTRACT), refId: 대상 행 id. */
    public record ImportedRecord(String target, long batchId, long refId, String refLabel, String fileName,
            String createdBy, LocalDateTime createdAt) {
    }

    /** 그 사원에 대해 가져온 건 중 되돌리지 않은 묶음의 것, 최근 묶음부터. 법인 조건을 건다(다른 법인 사원이면 빈 목록). */
    List<ImportedRecord> byEmployee(String enterCd, long empId) {
        return jdbc.query("SELECT b.target, b.batch_id, i.ref_id, i.ref_label, b.file_name, b.created_by, b.created_at"
                + " FROM import_batch_item i JOIN import_batch b ON b.enter_cd = i.enter_cd AND b.batch_id = i.batch_id"
                + " WHERE i.enter_cd = ? AND i.emp_id = ? AND b.status = 'APPLIED' ORDER BY b.batch_id DESC, i.seq",
                (rs, n) -> new ImportedRecord(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), toLocal(rs.getTimestamp(7))), enterCd, empId);
    }

    long create(String enterCd, String target, String fileName, int rowCount, String actorId) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO import_batch (enter_cd, target, file_name,"
                    + " row_count, status, created_by, created_at) VALUES (?, ?, ?, ?, 'APPLIED', ?, ?)",
                    new String[] {"batch_id"});
            ps.setString(1, enterCd);
            ps.setString(2, target);
            ps.setString(3, fileName);
            ps.setInt(4, rowCount);
            ps.setString(5, actorId);
            ps.setTimestamp(6, Timestamp.valueOf(LocalDateTime.now(SEOUL)));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    void addItems(String enterCd, long batchId, List<Item> items) {
        List<Object[]> args = new java.util.ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            args.add(new Object[] {enterCd, batchId, i + 1, it.rowNo(), it.refId(), it.refLabel(), it.empId()});
        }
        jdbc.batchUpdate("INSERT INTO import_batch_item (enter_cd, batch_id, seq, row_no, ref_id, ref_label, emp_id)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)", args);
    }

    /** 묶음 상태를 행 잠금과 함께 읽는다(같은 묶음을 동시에 두 번 되돌리지 않게). 다른 법인·대상이면 빈 값. */
    Optional<String> lockStatus(String enterCd, String target, long batchId) {
        return jdbc.queryForList("SELECT status FROM import_batch WHERE enter_cd = ? AND target = ? AND batch_id = ?"
                + " FOR UPDATE", String.class, enterCd, target, batchId).stream().findFirst();
    }

    /** 나중에 만든 건부터(되돌리기 순서). */
    List<Item> items(String enterCd, long batchId) {
        return jdbc.query("SELECT row_no, ref_id, ref_label, emp_id FROM import_batch_item WHERE enter_cd = ?"
                + " AND batch_id = ? ORDER BY seq DESC", (rs, i) -> new Item(rs.getInt(1), rs.getLong(2),
                        rs.getString(3), rs.getObject(4) == null ? null : rs.getLong(4)), enterCd, batchId);
    }

    void markUndone(String enterCd, long batchId, String actorId) {
        jdbc.update("UPDATE import_batch SET status = 'UNDONE', undone_by = ?, undone_at = ? WHERE enter_cd = ?"
                + " AND batch_id = ?", actorId, Timestamp.valueOf(LocalDateTime.now(SEOUL)), enterCd, batchId);
    }

    /** 최근 묶음부터 limit 개. */
    List<BatchView> list(String enterCd, String target, int limit) {
        return jdbc.query("SELECT batch_id, target, file_name, row_count, status, created_by, created_at, undone_by,"
                + " undone_at FROM import_batch WHERE enter_cd = ? AND target = ? ORDER BY batch_id DESC"
                + " FETCH FIRST " + limit + " ROWS ONLY", (rs, i) -> new BatchView(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getInt(4), rs.getString(5), rs.getString(6), toLocal(rs.getTimestamp(7)),
                        rs.getString(8), toLocal(rs.getTimestamp(9))), enterCd, target);
    }

    Optional<BatchView> find(String enterCd, String target, long batchId) {
        return jdbc.query("SELECT batch_id, target, file_name, row_count, status, created_by, created_at, undone_by,"
                + " undone_at FROM import_batch WHERE enter_cd = ? AND target = ? AND batch_id = ?",
                (rs, i) -> new BatchView(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5), rs.getString(6), toLocal(rs.getTimestamp(7)), rs.getString(8),
                        toLocal(rs.getTimestamp(9))), enterCd, target, batchId).stream().findFirst();
    }

    private static LocalDateTime toLocal(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
