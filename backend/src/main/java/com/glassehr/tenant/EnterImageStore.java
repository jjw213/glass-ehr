package com.glassehr.tenant;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 법인 이미지 DB 접근(#370, V114 enter_image·enter_image_log). 모든 조회·변경에 법인 조건을 건다.
 * 법인은 부르는 쪽이 세션에서 꺼낸 값이다. 기록(enter_image_log)은 넣기만 한다.
 */
@Repository
public class EnterImageStore {

    private final JdbcTemplate jdbc;

    public EnterImageStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 현재 이미지 정보(본문 제외). */
    public record Meta(String kind, String mimeType, int width, int height, long byteSize, String sha256,
            String uploadedBy, LocalDateTime uploadedAt) {
    }

    /** 현재 이미지 본문. */
    public record Content(String mimeType, byte[] bytes) {
    }

    /** 올리기·바꾸기·지우기 기록 한 줄. */
    public record LogRow(long logId, String kind, String action, String sha256, Long byteSize, String actedBy,
            LocalDateTime actedAt) {
    }

    private static final String META_COLS =
            "image_kind, mime_type, width_px, height_px, byte_size, sha256, uploaded_by, uploaded_at";

    public List<Meta> list(String enterCd) {
        return jdbc.query("SELECT " + META_COLS + " FROM enter_image WHERE enter_cd = ? ORDER BY image_kind",
                (rs, i) -> new Meta(rs.getString("image_kind"), rs.getString("mime_type"), rs.getInt("width_px"),
                        rs.getInt("height_px"), rs.getLong("byte_size"), rs.getString("sha256"),
                        rs.getString("uploaded_by"), rs.getTimestamp("uploaded_at").toLocalDateTime()),
                enterCd);
    }

    public Optional<Content> content(String enterCd, String kind) {
        return jdbc.query("SELECT mime_type, content FROM enter_image WHERE enter_cd = ? AND image_kind = ?",
                (rs, i) -> new Content(rs.getString("mime_type"), rs.getBytes("content")), enterCd, kind)
                .stream().findFirst();
    }

    /** 그 법인·종류의 이미지를 행 잠금으로 확인한다. 같은 종류를 동시에 바꿀 때 기록 순서를 맞춘다. */
    public boolean lockExisting(String enterCd, String kind) {
        return !jdbc.queryForList("SELECT image_kind FROM enter_image WHERE enter_cd = ? AND image_kind = ? FOR UPDATE",
                String.class, enterCd, kind).isEmpty();
    }

    /** 있으면 바꾸고 없으면 넣는다. */
    public void upsert(String enterCd, String kind, String mimeType, int width, int height, byte[] bytes,
            String sha256, String actor, LocalDateTime now) {
        jdbc.update("MERGE INTO enter_image t USING (SELECT ? enter_cd, ? image_kind FROM dual) s"
                + " ON (t.enter_cd = s.enter_cd AND t.image_kind = s.image_kind)"
                + " WHEN MATCHED THEN UPDATE SET content = ?, mime_type = ?, width_px = ?, height_px = ?, byte_size = ?,"
                + " sha256 = ?, uploaded_by = ?, uploaded_at = ?"
                + " WHEN NOT MATCHED THEN INSERT (enter_cd, image_kind, content, mime_type, width_px, height_px, byte_size,"
                + " sha256, uploaded_by, uploaded_at) VALUES (s.enter_cd, s.image_kind, ?, ?, ?, ?, ?, ?, ?, ?)",
                ps -> {
                    ps.setString(1, enterCd);
                    ps.setString(2, kind);
                    int i = 3;
                    for (int round = 0; round < 2; round++) {
                        ps.setBytes(i++, bytes);
                        ps.setString(i++, mimeType);
                        ps.setInt(i++, width);
                        ps.setInt(i++, height);
                        ps.setLong(i++, bytes.length);
                        ps.setString(i++, sha256);
                        ps.setString(i++, actor);
                        ps.setTimestamp(i++, Timestamp.valueOf(now));
                    }
                });
    }

    /** 지운 행 수(0 이면 없던 것). */
    public int delete(String enterCd, String kind) {
        return jdbc.update("DELETE FROM enter_image WHERE enter_cd = ? AND image_kind = ?", enterCd, kind);
    }

    public void insertLog(String enterCd, String kind, String action, String sha256, Long byteSize, String actor,
            LocalDateTime now, String clientIp) {
        jdbc.update("INSERT INTO enter_image_log (enter_cd, image_kind, action, sha256, byte_size, acted_by, acted_at,"
                + " client_ip) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", enterCd, kind, action, sha256, byteSize, actor,
                Timestamp.valueOf(now), clientIp);
    }

    /** 최근 기록부터 limit 건. */
    public List<LogRow> logs(String enterCd, int limit) {
        return jdbc.query("SELECT log_id, image_kind, action, sha256, byte_size, acted_by, acted_at FROM enter_image_log"
                + " WHERE enter_cd = ? ORDER BY acted_at DESC, log_id DESC FETCH FIRST ? ROWS ONLY",
                (rs, i) -> {
                    long size = rs.getLong("byte_size");
                    Long byteSize = rs.wasNull() ? null : size;
                    return new LogRow(rs.getLong("log_id"), rs.getString("image_kind"), rs.getString("action"),
                            rs.getString("sha256"), byteSize, rs.getString("acted_by"),
                            rs.getTimestamp("acted_at").toLocalDateTime());
                },
                enterCd, limit);
    }
}
