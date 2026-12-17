package com.glassehr.attendance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 휴대폰 GPS 출퇴근(#73, V095) 테이블 접근: 위치정보 수집 동의 이력, 사업장 기준점·반경(유효기간), 좌표 원문(짧게 보관),
 * 위치정보 보관 설정. 모든 조회는 법인(enter_cd)으로 거른다. 좌표 값은 로그에 남기지 않는다.
 */
@Repository
public class MobileGpsStore {

    private final JdbcTemplate jdbc;

    public MobileGpsStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 동의 이력 한 행. action = AGREE / WITHDRAW. */
    public record ConsentRow(long consentId, String version, String action, LocalDateTime actedAt) {
    }

    /** 사업장 기준점 한 행. 유효기간 [validFrom, validTo). */
    public record GeofenceRow(long geofenceId, String siteCode, double latitude, double longitude, int radiusM,
            LocalDate validFrom, LocalDate validTo, String createdBy, LocalDateTime createdAt) {
    }

    /** 위치정보 보관 설정(회사 설정). 행이 없으면 기본값. */
    public record Retention(int coordRetentionDays, int consentRetentionYears, boolean saved) {
    }

    /** 사업장(사용 중) 코드·이름. */
    public record Site(String siteCode, String siteName) {
    }

    // ------------------------------------------------------------------ 동의

    public Optional<ConsentRow> latestConsent(String enterCd, long empId) {
        return jdbc.query("SELECT consent_id, consent_version, action, acted_at FROM location_consent"
                + " WHERE enter_cd = ? AND emp_id = ? ORDER BY acted_at DESC, consent_id DESC FETCH FIRST 1 ROWS ONLY",
                MobileGpsStore::consent, enterCd, empId).stream().findFirst();
    }

    public List<ConsentRow> consentHistory(String enterCd, long empId) {
        return jdbc.query("SELECT consent_id, consent_version, action, acted_at FROM location_consent"
                + " WHERE enter_cd = ? AND emp_id = ? ORDER BY acted_at DESC, consent_id DESC",
                MobileGpsStore::consent, enterCd, empId);
    }

    public void insertConsent(String enterCd, long empId, String version, String action, LocalDateTime at, String ip) {
        jdbc.update("INSERT INTO location_consent (enter_cd, emp_id, consent_version, action, acted_at, ip)"
                + " VALUES (?, ?, ?, ?, ?, ?)", enterCd, empId, version, action, Timestamp.valueOf(at), ip);
    }

    private static ConsentRow consent(ResultSet rs, int i) throws SQLException {
        return new ConsentRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toLocalDateTime());
    }

    // ------------------------------------------------------------------ 사업장 기준점

    /** 그날 적용되는 사업장 기준점(valid_from <= date < valid_to). */
    public Optional<GeofenceRow> geofenceOn(String enterCd, String siteCode, LocalDate date) {
        return jdbc.query(GEOFENCE_SELECT + " AND site_code = ? AND valid_from <= ?"
                + " AND (valid_to IS NULL OR valid_to > ?) ORDER BY valid_from DESC FETCH FIRST 1 ROWS ONLY",
                MobileGpsStore::geofence, enterCd, siteCode, Date.valueOf(date), Date.valueOf(date)).stream().findFirst();
    }

    public List<GeofenceRow> geofences(String enterCd) {
        return jdbc.query(GEOFENCE_SELECT + " ORDER BY site_code, valid_from DESC",
                MobileGpsStore::geofence, enterCd);
    }

    public List<Site> activeSites(String enterCd) {
        return jdbc.query("SELECT site_code, site_name FROM biz_site WHERE enter_cd = ? AND use_yn = 'Y'"
                + " ORDER BY site_code", (rs, i) -> new Site(rs.getString(1), rs.getString(2)), enterCd);
    }

    /** 사업장 기준점 행 잠금(같은 사업장의 동시 변경을 줄 세운다). */
    public void lockSite(String enterCd, String siteCode) {
        jdbc.query("SELECT site_code FROM biz_site WHERE enter_cd = ? AND site_code = ? FOR UPDATE",
                (rs, i) -> rs.getString(1), enterCd, siteCode);
    }

    /** 새 기준점 추가. 같은 사업장에서 validFrom 전에 시작해 열려 있는(또는 validFrom 뒤에 끝나는) 행을 validFrom 에 닫는다. */
    public void insertGeofence(String enterCd, String siteCode, double lat, double lng, int radiusM, LocalDate validFrom,
            String by, LocalDateTime at) {
        jdbc.update("UPDATE work_site_geofence SET valid_to = ? WHERE enter_cd = ? AND site_code = ?"
                + " AND valid_from < ? AND (valid_to IS NULL OR valid_to > ?)", Date.valueOf(validFrom), enterCd,
                siteCode, Date.valueOf(validFrom), Date.valueOf(validFrom));
        jdbc.update("INSERT INTO work_site_geofence (enter_cd, site_code, latitude, longitude, radius_m, valid_from,"
                + " created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", enterCd, siteCode, coord(lat), coord(lng),
                radiusM, Date.valueOf(validFrom), by, Timestamp.valueOf(at));
    }

    /** 같은 날 시작한 기준점을 고친다(같은 날 잘못 넣은 값 바로잡기). */
    public int updateGeofence(String enterCd, String siteCode, LocalDate validFrom, double lat, double lng, int radiusM,
            String by, LocalDateTime at) {
        return jdbc.update("UPDATE work_site_geofence SET latitude = ?, longitude = ?, radius_m = ?, created_by = ?,"
                + " created_at = ? WHERE enter_cd = ? AND site_code = ? AND valid_from = ?", coord(lat), coord(lng),
                radiusM, by, Timestamp.valueOf(at), enterCd, siteCode, Date.valueOf(validFrom));
    }

    /** 이 사업장에서 가장 늦게 시작한 기준점의 시작일. */
    public Optional<LocalDate> lastGeofenceFrom(String enterCd, String siteCode) {
        LocalDate d = jdbc.query("SELECT MAX(valid_from) FROM work_site_geofence WHERE enter_cd = ? AND site_code = ?",
                (rs, i) -> rs.getDate(1) == null ? null : rs.getDate(1).toLocalDate(), enterCd, siteCode).get(0);
        return Optional.ofNullable(d);
    }

    private static final String GEOFENCE_SELECT = "SELECT geofence_id, site_code, latitude, longitude, radius_m,"
            + " valid_from, valid_to, created_by, created_at FROM work_site_geofence WHERE enter_cd = ?";

    private static GeofenceRow geofence(ResultSet rs, int i) throws SQLException {
        Date to = rs.getDate(7);
        return new GeofenceRow(rs.getLong(1), rs.getString(2), rs.getDouble(3), rs.getDouble(4), rs.getInt(5),
                rs.getDate(6).toLocalDate(), to == null ? null : to.toLocalDate(), rs.getString(8),
                rs.getTimestamp(9).toLocalDateTime());
    }

    /** NUMBER(9, 6) 에 맞춰 소수 6자리(약 0.1m)로 반올림. */
    static BigDecimal coord(double v) {
        return BigDecimal.valueOf(v).setScale(6, RoundingMode.HALF_UP);
    }

    // ------------------------------------------------------------------ 좌표 원문·보관 설정

    /** 좌표 원문을 출퇴근 기록과 분리해 보관한다. purgeAfter 이후 매일 배치가 지운다. */
    public void insertLocation(String enterCd, long punchId, double lat, double lng, LocalDate purgeAfter) {
        jdbc.update("INSERT INTO attendance_punch_location (enter_cd, punch_id, latitude, longitude, purge_after)"
                + " VALUES (?, ?, ?, ?, ?)", enterCd, punchId, coord(lat), coord(lng), Date.valueOf(purgeAfter));
    }

    public Retention retention(String enterCd) {
        return jdbc.query("SELECT coord_retention_days, consent_retention_years FROM location_retention_setting"
                + " WHERE enter_cd = ?", (rs, i) -> new Retention(rs.getInt(1), rs.getInt(2), true), enterCd)
                .stream().findFirst().orElse(new Retention(MobileGpsService.DEFAULT_COORD_RETENTION_DAYS,
                        MobileGpsService.DEFAULT_CONSENT_RETENTION_YEARS, false));
    }

    public void saveRetention(String enterCd, int days, int years, String by, LocalDateTime at) {
        int n = jdbc.update("UPDATE location_retention_setting SET coord_retention_days = ?, consent_retention_years = ?,"
                + " updated_by = ?, updated_at = ? WHERE enter_cd = ?", days, years, by, Timestamp.valueOf(at), enterCd);
        if (n == 0) {
            jdbc.update("INSERT INTO location_retention_setting (enter_cd, coord_retention_days, consent_retention_years,"
                    + " updated_by, updated_at) VALUES (?, ?, ?, ?, ?)", enterCd, days, years, by, Timestamp.valueOf(at));
        }
    }

    /** 보관 기한(purge_after)이 오늘 이전이거나 오늘인 좌표 원문을 법인마다 지운다. 지운 건수만 돌려준다. */
    public int purgeLocations(LocalDate today) {
        int n = 0;
        for (String enterCd : jdbc.queryForList("SELECT enter_cd FROM enter_company ORDER BY enter_cd", String.class)) {
            n += jdbc.update("DELETE FROM attendance_punch_location WHERE enter_cd = ? AND purge_after <= ?", enterCd,
                    Date.valueOf(today));
        }
        return n;
    }

    /**
     * 퇴직 후 보관 기간(법인 설정, 없으면 기본값)이 지난 사원의 동의 이력을 지운다. 퇴직일 + N년 < 오늘이면 지운다.
     */
    public int purgeConsents(LocalDate today, int defaultYears) {
        return jdbc.update("DELETE FROM location_consent c WHERE EXISTS (SELECT 1 FROM employee e"
                + " WHERE e.enter_cd = c.enter_cd AND e.emp_id = c.emp_id AND e.retire_date IS NOT NULL"
                + " AND ADD_MONTHS(e.retire_date, 12 * NVL((SELECT s.consent_retention_years"
                + " FROM location_retention_setting s WHERE s.enter_cd = c.enter_cd), ?)) < ?)",
                defaultYears, Date.valueOf(today));
    }
}
