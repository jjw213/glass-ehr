package com.glassehr.attendance;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** leave_promo_setting·leave_promo_setting_hist(V108, #303). 모든 쿼리는 enter_cd 조건을 건다. 변경 기록은 추가만. */
@Repository
public class LeavePromoSettingRepository {

    /** 한 적용시작일의 설정. targetRule 은 대상자 조건 JSON(null = 전체). */
    public record Row(LocalDate effectiveFrom, boolean enabled, boolean underOneYear, String targetRule,
            boolean refusal, String updatedBy, LocalDateTime updatedAt) {
    }

    /** 변경 기록 한 행. oldJson null = 그 적용시작일 신규. */
    public record Change(long histId, LocalDate effectiveFrom, String oldJson, String newJson, String changedBy,
            LocalDateTime changedAt) {
    }

    private static final String COLS = "effective_from, enabled_yn, under_one_year_yn, target_rule, refusal_yn,"
            + " updated_by, updated_at";
    private static final RowMapper<Row> ROW = (rs, i) -> new Row(rs.getDate(1).toLocalDate(),
            "Y".equals(rs.getString(2)), "Y".equals(rs.getString(3)), rs.getString(4), "Y".equals(rs.getString(5)),
            rs.getString(6), rs.getTimestamp(7).toLocalDateTime());

    private final JdbcTemplate jdbc;

    public LeavePromoSettingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 그 날짜에 적용되는 설정(effective_from <= date 중 가장 늦은 것). */
    public Optional<Row> findEffective(String enterCd, LocalDate date) {
        return jdbc.query("SELECT " + COLS + " FROM leave_promo_setting WHERE enter_cd = ? AND effective_from <= ?"
                + " ORDER BY effective_from DESC FETCH FIRST 1 ROWS ONLY", ROW, enterCd, Date.valueOf(date))
                .stream().findFirst();
    }

    /** 법인의 모든 적용시작일 행. 늦은 것부터. */
    public List<Row> findAll(String enterCd) {
        return jdbc.query("SELECT " + COLS + " FROM leave_promo_setting WHERE enter_cd = ?"
                + " ORDER BY effective_from DESC", ROW, enterCd);
    }

    /** 같은 적용시작일 행을 잠그고 읽는다(동시 저장 시 변경 기록이 어긋나지 않게). */
    public Optional<Row> lock(String enterCd, LocalDate effectiveFrom) {
        return jdbc.query("SELECT " + COLS + " FROM leave_promo_setting WHERE enter_cd = ? AND effective_from = ?"
                + " FOR UPDATE", ROW, enterCd, Date.valueOf(effectiveFrom)).stream().findFirst();
    }

    public void insert(String enterCd, Row r) {
        jdbc.update("INSERT INTO leave_promo_setting (enter_cd, " + COLS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                enterCd, Date.valueOf(r.effectiveFrom()), yn(r.enabled()), yn(r.underOneYear()), r.targetRule(),
                yn(r.refusal()), r.updatedBy(), Timestamp.valueOf(r.updatedAt()));
    }

    public void update(String enterCd, Row r) {
        jdbc.update("UPDATE leave_promo_setting SET enabled_yn = ?, under_one_year_yn = ?, target_rule = ?,"
                + " refusal_yn = ?, updated_by = ?, updated_at = ? WHERE enter_cd = ? AND effective_from = ?",
                yn(r.enabled()), yn(r.underOneYear()), r.targetRule(), yn(r.refusal()), r.updatedBy(),
                Timestamp.valueOf(r.updatedAt()), enterCd, Date.valueOf(r.effectiveFrom()));
    }

    public void insertChange(String enterCd, LocalDate effectiveFrom, String oldJson, String newJson, String actor,
            LocalDateTime now) {
        jdbc.update("INSERT INTO leave_promo_setting_hist (enter_cd, effective_from, old_json, new_json, changed_by,"
                + " changed_at) VALUES (?, ?, ?, ?, ?, ?)", enterCd, Date.valueOf(effectiveFrom), oldJson, newJson,
                actor, Timestamp.valueOf(now));
    }

    /** 변경 기록. 최근 것부터 100건. */
    public List<Change> findChanges(String enterCd) {
        return jdbc.query("SELECT hist_id, effective_from, old_json, new_json, changed_by, changed_at"
                + " FROM leave_promo_setting_hist WHERE enter_cd = ? ORDER BY changed_at DESC, hist_id DESC"
                + " FETCH FIRST 100 ROWS ONLY",
                (rs, i) -> new Change(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getTimestamp(6).toLocalDateTime()), enterCd);
    }

    private static String yn(boolean b) {
        return b ? "Y" : "N";
    }
}
