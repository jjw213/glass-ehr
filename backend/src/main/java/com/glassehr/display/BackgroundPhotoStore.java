package com.glassehr.display;

import java.io.ByteArrayInputStream;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 배경 사진 DB 접근(#391, V120 enter_background·user_background). 모든 조회·변경에 법인(개인은 법인+로그인 ID) 조건을 건다.
 * 법인·사용자는 부르는 쪽이 세션에서 꺼낸 값이다. 본문 조회는 내용 해시까지 맞아야 준다(옛 주소는 404).
 * <p>본문은 #370 과 같이 BLOB 스트림으로 한 번씩만 묶는다(MERGE 에 두 번 묶으면 Oracle 이 큰 값을 거부).
 */
@Repository
public class BackgroundPhotoStore {

    /** 사진 정보(본문 제외). */
    public record Meta(String sha256, int width, int height, String focus, int dim, LocalDateTime updatedAt) {
    }

    private final JdbcTemplate jdbc;

    public BackgroundPhotoStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Meta meta(java.sql.ResultSet rs, String timeCol) throws SQLException {
        return new Meta(rs.getString("sha256"), rs.getInt("width_px"), rs.getInt("height_px"), rs.getString("focus_pos"),
                rs.getInt("dim_pct"), rs.getTimestamp(timeCol).toLocalDateTime());
    }

    private static String col(boolean small) {
        return small ? "small_jpeg" : "large_jpeg";
    }

    // ---------------------------------------------------------------- 회사(APP·LOGIN)

    public Optional<Meta> company(String enterCd, String kind) {
        return jdbc.query("SELECT sha256, width_px, height_px, focus_pos, dim_pct, uploaded_at FROM enter_background"
                + " WHERE enter_cd = ? AND bg_kind = ?", (rs, i) -> meta(rs, "uploaded_at"), enterCd, kind)
                .stream().findFirst();
    }

    public Optional<byte[]> companyContent(String enterCd, String kind, String sha256, boolean small) {
        return jdbc.query("SELECT " + col(small) + " FROM enter_background WHERE enter_cd = ? AND bg_kind = ? AND sha256 = ?",
                (rs, i) -> rs.getBytes(1), enterCd, kind, sha256).stream().findFirst();
    }

    public void saveCompany(String enterCd, String kind, BackgroundPhotoProcessor.Processed p, String sha256,
            String focus, int dim, String actor, LocalDateTime now) {
        int updated = jdbc.update("UPDATE enter_background SET large_jpeg = ?, small_jpeg = ?, sha256 = ?, width_px = ?,"
                + " height_px = ?, focus_pos = ?, dim_pct = ?, uploaded_by = ?, uploaded_at = ?"
                + " WHERE enter_cd = ? AND bg_kind = ?", ps -> {
                    bindPhoto(ps, 1, p, sha256, focus, dim);
                    ps.setString(8, actor);
                    ps.setTimestamp(9, Timestamp.valueOf(now));
                    ps.setString(10, enterCd);
                    ps.setString(11, kind);
                });
        if (updated > 0) {
            return;
        }
        jdbc.update("INSERT INTO enter_background (large_jpeg, small_jpeg, sha256, width_px, height_px, focus_pos, dim_pct,"
                + " uploaded_by, uploaded_at, enter_cd, bg_kind) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", ps -> {
                    bindPhoto(ps, 1, p, sha256, focus, dim);
                    ps.setString(8, actor);
                    ps.setTimestamp(9, Timestamp.valueOf(now));
                    ps.setString(10, enterCd);
                    ps.setString(11, kind);
                });
    }

    /** 사진은 그대로 두고 초점·어둡게 하기만 바꾼다. 바뀐 행 수(0 이면 사진 없음). */
    public int styleCompany(String enterCd, String kind, String focus, int dim, String actor, LocalDateTime now) {
        return jdbc.update("UPDATE enter_background SET focus_pos = ?, dim_pct = ?, uploaded_by = ?, uploaded_at = ?"
                + " WHERE enter_cd = ? AND bg_kind = ?", focus, dim, actor, Timestamp.valueOf(now), enterCd, kind);
    }

    public int deleteCompany(String enterCd, String kind) {
        return jdbc.update("DELETE FROM enter_background WHERE enter_cd = ? AND bg_kind = ?", enterCd, kind);
    }

    // ---------------------------------------------------------------- 서비스 기본(#412, V126 service_background)

    /** 서비스 기본 로그인 배경 정보. 고객사·법인 키 없음(운영자만 바꾼다). */
    public Optional<Meta> service() {
        return jdbc.query("SELECT sha256, width_px, height_px, focus_pos, dim_pct, uploaded_at FROM service_background"
                + " WHERE bg_kind = 'LOGIN'", (rs, i) -> meta(rs, "uploaded_at")).stream().findFirst();
    }

    public Optional<byte[]> serviceContent(String sha256, boolean small) {
        return jdbc.query("SELECT " + col(small) + " FROM service_background WHERE bg_kind = 'LOGIN' AND sha256 = ?",
                (rs, i) -> rs.getBytes(1), sha256).stream().findFirst();
    }

    public void saveService(BackgroundPhotoProcessor.Processed p, String sha256, String focus, int dim, String actor,
            LocalDateTime now) {
        int updated = jdbc.update("UPDATE service_background SET large_jpeg = ?, small_jpeg = ?, sha256 = ?, width_px = ?,"
                + " height_px = ?, focus_pos = ?, dim_pct = ?, uploaded_by = ?, uploaded_at = ? WHERE bg_kind = 'LOGIN'",
                ps -> {
                    bindPhoto(ps, 1, p, sha256, focus, dim);
                    ps.setString(8, actor);
                    ps.setTimestamp(9, Timestamp.valueOf(now));
                });
        if (updated > 0) {
            return;
        }
        jdbc.update("INSERT INTO service_background (large_jpeg, small_jpeg, sha256, width_px, height_px, focus_pos,"
                + " dim_pct, uploaded_by, uploaded_at, bg_kind) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'LOGIN')", ps -> {
                    bindPhoto(ps, 1, p, sha256, focus, dim);
                    ps.setString(8, actor);
                    ps.setTimestamp(9, Timestamp.valueOf(now));
                });
    }

    /** 사진은 그대로 두고 초점·어둡게 하기만 바꾼다. 바뀐 행 수(0 이면 사진 없음). */
    public int styleService(String focus, int dim, String actor, LocalDateTime now) {
        return jdbc.update("UPDATE service_background SET focus_pos = ?, dim_pct = ?, uploaded_by = ?, uploaded_at = ?"
                + " WHERE bg_kind = 'LOGIN'", focus, dim, actor, Timestamp.valueOf(now));
    }

    public int deleteService() {
        return jdbc.update("DELETE FROM service_background WHERE bg_kind = 'LOGIN'");
    }

    // ---------------------------------------------------------------- 개인

    public Optional<Meta> user(String enterCd, String loginId) {
        return jdbc.query("SELECT sha256, width_px, height_px, focus_pos, dim_pct, updated_at FROM user_background"
                + " WHERE enter_cd = ? AND login_id = ?", (rs, i) -> meta(rs, "updated_at"), enterCd, loginId)
                .stream().findFirst();
    }

    public Optional<byte[]> userContent(String enterCd, String loginId, String sha256, boolean small) {
        return jdbc.query("SELECT " + col(small) + " FROM user_background WHERE enter_cd = ? AND login_id = ? AND sha256 = ?",
                (rs, i) -> rs.getBytes(1), enterCd, loginId, sha256).stream().findFirst();
    }

    public void saveUser(String enterCd, String loginId, BackgroundPhotoProcessor.Processed p, String sha256,
            String focus, int dim, LocalDateTime now) {
        int updated = jdbc.update("UPDATE user_background SET large_jpeg = ?, small_jpeg = ?, sha256 = ?, width_px = ?,"
                + " height_px = ?, focus_pos = ?, dim_pct = ?, updated_at = ? WHERE enter_cd = ? AND login_id = ?", ps -> {
                    bindPhoto(ps, 1, p, sha256, focus, dim);
                    ps.setTimestamp(8, Timestamp.valueOf(now));
                    ps.setString(9, enterCd);
                    ps.setString(10, loginId);
                });
        if (updated > 0) {
            return;
        }
        jdbc.update("INSERT INTO user_background (large_jpeg, small_jpeg, sha256, width_px, height_px, focus_pos, dim_pct,"
                + " updated_at, enter_cd, login_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", ps -> {
                    bindPhoto(ps, 1, p, sha256, focus, dim);
                    ps.setTimestamp(8, Timestamp.valueOf(now));
                    ps.setString(9, enterCd);
                    ps.setString(10, loginId);
                });
    }

    public int styleUser(String enterCd, String loginId, String focus, int dim, LocalDateTime now) {
        return jdbc.update("UPDATE user_background SET focus_pos = ?, dim_pct = ?, updated_at = ?"
                + " WHERE enter_cd = ? AND login_id = ?", focus, dim, Timestamp.valueOf(now), enterCd, loginId);
    }

    public int deleteUser(String enterCd, String loginId) {
        return jdbc.update("DELETE FROM user_background WHERE enter_cd = ? AND login_id = ?", enterCd, loginId);
    }

    /** 퇴직 처리한 사원(#391)과 연결된 계정의 개인 사진을 지운다. */
    public int deleteForEmployee(String enterCd, long empId) {
        return jdbc.update("DELETE FROM user_background WHERE (enter_cd, login_id) IN"
                + " (SELECT enter_cd, login_id FROM app_user WHERE enter_cd = ? AND emp_id = ?)", enterCd, empId);
    }

    /**
     * 비활성화된 계정, 퇴직일이 지난 사원의 계정에 남은 개인 사진을 지운다(매일 정리). 계정 삭제는 FK ON DELETE CASCADE 가 지운다.
     * 계정 비활성화는 앱 밖(운영 DB 작업 등)에서도 일어날 수 있어 퇴직 처리 때 지우는 것과 함께 매일 다시 확인한다.
     */
    public int deleteInactive(LocalDate today) {
        return jdbc.update("DELETE FROM user_background ub WHERE EXISTS (SELECT 1 FROM app_user u"
                + " WHERE u.enter_cd = ub.enter_cd AND u.login_id = ub.login_id AND (u.active_yn = 'N'"
                + " OR EXISTS (SELECT 1 FROM employee e WHERE e.enter_cd = u.enter_cd AND e.emp_id = u.emp_id"
                + " AND e.retire_date IS NOT NULL AND e.retire_date <= ?)))", java.sql.Date.valueOf(today));
    }

    /** 내 사진 쓰기(user_display_pref.photo_yn). 행이 없으면 null. */
    public Boolean photoUse(String enterCd, String loginId) {
        List<String> rows = jdbc.queryForList("SELECT photo_yn FROM user_display_pref WHERE enter_cd = ? AND login_id = ?",
                String.class, enterCd, loginId);
        return rows.isEmpty() ? null : "Y".equals(rows.get(0));
    }

    /** 내 사진 쓰기를 바꾼다. 화면 설정 행이 없으면 지금 적용 중인 장면·야간 모드로 행을 만든다. */
    public void setPhotoUse(String enterCd, String loginId, boolean use, String sceneIfNew, boolean nightIfNew,
            LocalDateTime now) {
        String yn = use ? "Y" : "N";
        int updated = jdbc.update("UPDATE user_display_pref SET photo_yn = ?, updated_at = ? WHERE enter_cd = ? AND login_id = ?",
                yn, Timestamp.valueOf(now), enterCd, loginId);
        if (updated == 0) {
            jdbc.update("INSERT INTO user_display_pref (enter_cd, login_id, scene, night_yn, photo_yn, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?)", enterCd, loginId, sceneIfNew, nightIfNew ? "Y" : "N", yn,
                    Timestamp.valueOf(now));
        }
    }

    private static void bindPhoto(PreparedStatement ps, int from, BackgroundPhotoProcessor.Processed p, String sha256,
            String focus, int dim) throws SQLException {
        ps.setBinaryStream(from, new ByteArrayInputStream(p.large()), p.large().length);
        ps.setBinaryStream(from + 1, new ByteArrayInputStream(p.small()), p.small().length);
        ps.setString(from + 2, sha256);
        ps.setInt(from + 3, p.width());
        ps.setInt(from + 4, p.height());
        ps.setString(from + 5, focus);
        ps.setInt(from + 6, dim);
    }
}
