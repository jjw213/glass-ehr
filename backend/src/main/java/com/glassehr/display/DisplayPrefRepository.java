package com.glassehr.display;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 사용자별 화면 설정(V118 user_display_pref #390, V121 테마 열 #392). 사용자 = 주체 법인 + 로그인 ID.
 * 배경 장면·야간 모드와 테마는 따로 저장한다(한쪽을 저장해도 다른 쪽 열은 그대로). NULL = 회사 기본값.
 */
@Repository
public class DisplayPrefRepository {

    /** 저장된 내 배경 설정. scene 은 sunset·dawn·night. 테마만 저장했으면 둘 다 null. */
    public record Pref(String scene, Boolean night) {
    }

    /** 저장된 내 테마(#392). 각 값이 null 이면 회사 기본값. */
    public record ThemePref(String accent, String glass, String fontSize) {
    }

    private final JdbcTemplate jdbc;

    public DisplayPrefRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Pref> find(String enterCd, String loginId) {
        List<Pref> rows = jdbc.query(
                "SELECT scene, night_yn FROM user_display_pref WHERE enter_cd = ? AND login_id = ?",
                (rs, i) -> {
                    String night = rs.getString("night_yn");
                    return new Pref(rs.getString("scene"), night == null ? null : "Y".equals(night));
                }, enterCd, loginId);
        return rows.stream().findFirst();
    }

    public Optional<ThemePref> findTheme(String enterCd, String loginId) {
        List<ThemePref> rows = jdbc.query(
                "SELECT accent, glass, font_size FROM user_display_pref WHERE enter_cd = ? AND login_id = ?",
                (rs, i) -> new ThemePref(rs.getString("accent"), rs.getString("glass"), rs.getString("font_size")),
                enterCd, loginId);
        return rows.stream().findFirst();
    }

    public void save(String enterCd, String loginId, Pref pref, Instant now) {
        String night = pref.night() == null ? null : pref.night() ? "Y" : "N";
        Timestamp at = Timestamp.from(now);
        int updated = jdbc.update(
                "UPDATE user_display_pref SET scene = ?, night_yn = ?, updated_at = ? WHERE enter_cd = ? AND login_id = ?",
                pref.scene(), night, at, enterCd, loginId);
        if (updated == 0) {
            jdbc.update("INSERT INTO user_display_pref (enter_cd, login_id, scene, night_yn, updated_at) VALUES (?, ?, ?, ?, ?)",
                    enterCd, loginId, pref.scene(), night, at);
        }
    }

    public void saveTheme(String enterCd, String loginId, ThemePref theme, Instant now) {
        Timestamp at = Timestamp.from(now);
        int updated = jdbc.update(
                "UPDATE user_display_pref SET accent = ?, glass = ?, font_size = ?, updated_at = ? "
                        + "WHERE enter_cd = ? AND login_id = ?",
                theme.accent(), theme.glass(), theme.fontSize(), at, enterCd, loginId);
        if (updated == 0) {
            jdbc.update("INSERT INTO user_display_pref (enter_cd, login_id, accent, glass, font_size, updated_at) "
                    + "VALUES (?, ?, ?, ?, ?, ?)", enterCd, loginId, theme.accent(), theme.glass(), theme.fontSize(), at);
        }
    }
}
