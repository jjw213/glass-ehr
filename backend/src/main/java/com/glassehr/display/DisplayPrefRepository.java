package com.glassehr.display;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 사용자별 화면 설정(V118 user_display_pref, #390). 사용자 = 주체 법인 + 로그인 ID. */
@Repository
public class DisplayPrefRepository {

    /** 저장된 내 설정. scene 은 sunset·dawn·night. */
    public record Pref(String scene, boolean night) {
    }

    private final JdbcTemplate jdbc;

    public DisplayPrefRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Pref> find(String enterCd, String loginId) {
        List<Pref> rows = jdbc.query(
                "SELECT scene, night_yn FROM user_display_pref WHERE enter_cd = ? AND login_id = ?",
                (rs, i) -> new Pref(rs.getString("scene"), "Y".equals(rs.getString("night_yn"))), enterCd, loginId);
        return rows.stream().findFirst();
    }

    public void save(String enterCd, String loginId, Pref pref, Instant now) {
        String night = pref.night() ? "Y" : "N";
        Timestamp at = Timestamp.from(now);
        int updated = jdbc.update(
                "UPDATE user_display_pref SET scene = ?, night_yn = ?, updated_at = ? WHERE enter_cd = ? AND login_id = ?",
                pref.scene(), night, at, enterCd, loginId);
        if (updated == 0) {
            jdbc.update("INSERT INTO user_display_pref (enter_cd, login_id, scene, night_yn, updated_at) VALUES (?, ?, ?, ?, ?)",
                    enterCd, loginId, pref.scene(), night, at);
        }
    }
}
