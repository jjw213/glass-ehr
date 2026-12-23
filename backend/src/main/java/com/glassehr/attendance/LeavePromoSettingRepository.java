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

/**
 * leave_promo_setting·leave_promo_setting_hist·leave_promo_auto_log(V109, #303). 모든 쿼리는 enter_cd 조건을 건다.
 * 자동 발송 기록은 알림 전달 시각만 갱신한다.
 */
@Repository
public class LeavePromoSettingRepository {

    /**
     * 한 적용시작일의 설정. targetRule 은 대상자 조건 JSON(null = 전체).
     * first/secondTemplateId 는 1차·2차 통지문 양식(null = 그 종류의 사용 중 양식).
     */
    public record Row(LocalDate effectiveFrom, boolean enabled, boolean underOneYear, String targetRule,
            boolean refusal, String sendMode, String secondDateRule, int remindDays, Long firstTemplateId,
            Long secondTemplateId, String updatedBy, LocalDateTime updatedAt) {
    }

    /** 변경 기록 한 행. oldJson null = 그 적용시작일 신규. */
    public record Change(long histId, LocalDate effectiveFrom, String oldJson, String newJson, String changedBy,
            LocalDateTime changedAt) {
    }

    /** 자동 발송 배치 기록 한 행. */
    public record AutoLog(long logId, long empId, String track, LocalDate useEndDate, String action, LocalDate runDate,
            Long noticeId, String detail, LocalDateTime createdAt) {
    }

    private static final String COLS = "effective_from, enabled_yn, under_one_year_yn, target_rule, refusal_yn,"
            + " send_mode, second_date_rule, remind_days, first_template_id, second_template_id, updated_by, updated_at";
    private static final RowMapper<Row> ROW = (rs, i) -> new Row(rs.getDate(1).toLocalDate(),
            "Y".equals(rs.getString(2)), "Y".equals(rs.getString(3)), rs.getString(4), "Y".equals(rs.getString(5)),
            rs.getString(6), rs.getString(7), rs.getInt(8), rs.getObject(9, Long.class), rs.getObject(10, Long.class),
            rs.getString(11), rs.getTimestamp(12).toLocalDateTime());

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
    public List<Row> findAllByEnterCd(String enterCd) {
        return jdbc.query("SELECT " + COLS + " FROM leave_promo_setting WHERE enter_cd = ?"
                + " ORDER BY effective_from DESC", ROW, enterCd);
    }

    /** 같은 적용시작일 행을 잠그고 읽는다(동시 저장 시 변경 기록이 어긋나지 않게). */
    public Optional<Row> lock(String enterCd, LocalDate effectiveFrom) {
        return jdbc.query("SELECT " + COLS + " FROM leave_promo_setting WHERE enter_cd = ? AND effective_from = ?"
                + " FOR UPDATE", ROW, enterCd, Date.valueOf(effectiveFrom)).stream().findFirst();
    }

    public void insert(String enterCd, Row r) {
        jdbc.update("INSERT INTO leave_promo_setting (enter_cd, " + COLS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                enterCd, Date.valueOf(r.effectiveFrom()), yn(r.enabled()), yn(r.underOneYear()), r.targetRule(),
                yn(r.refusal()), r.sendMode(), r.secondDateRule(), r.remindDays(), r.firstTemplateId(),
                r.secondTemplateId(), r.updatedBy(), Timestamp.valueOf(r.updatedAt()));
    }

    public void update(String enterCd, Row r) {
        jdbc.update("UPDATE leave_promo_setting SET enabled_yn = ?, under_one_year_yn = ?, target_rule = ?,"
                + " refusal_yn = ?, send_mode = ?, second_date_rule = ?, remind_days = ?, first_template_id = ?,"
                + " second_template_id = ?, updated_by = ?, updated_at = ? WHERE enter_cd = ? AND effective_from = ?",
                yn(r.enabled()), yn(r.underOneYear()), r.targetRule(), yn(r.refusal()), r.sendMode(),
                r.secondDateRule(), r.remindDays(), r.firstTemplateId(), r.secondTemplateId(), r.updatedBy(),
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

    /** 그 묶음·종류의 자동 발송 기록이 이미 있는지(중복 발송·중복 알림 방지). */
    public boolean autoLogged(String enterCd, long empId, String track, LocalDate useEndDate, String action) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM leave_promo_auto_log WHERE enter_cd = ? AND emp_id = ?"
                + " AND track = ? AND use_end_date = ? AND action = ?", Integer.class, enterCd, empId, track,
                Date.valueOf(useEndDate), action);
        return n != null && n > 0;
    }

    /**
     * 자동 발송 기록 추가. 같은 묶음·종류가 이미 있으면 uq_lp_auto_log 위반(DuplicateKeyException).
     *
     * @return log_id
     */
    public long insertAutoLog(String enterCd, long empId, String track, LocalDate useEndDate, String action,
            LocalDate runDate, Long noticeId, String detail, LocalDateTime now) {
        jdbc.update("INSERT INTO leave_promo_auto_log (enter_cd, emp_id, track, use_end_date, action, run_date,"
                + " notice_id, detail, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, empId, track,
                Date.valueOf(useEndDate), action, Date.valueOf(runDate), noticeId, detail, Timestamp.valueOf(now));
        Long id = jdbc.queryForObject("SELECT log_id FROM leave_promo_auto_log WHERE enter_cd = ? AND emp_id = ?"
                + " AND track = ? AND use_end_date = ? AND action = ?", Long.class, enterCd, empId, track,
                Date.valueOf(useEndDate), action);
        return id == null ? 0L : id;
    }

    /** 자동 발송 기록. 최근 것부터 100건. */
    public List<AutoLog> findAutoLogs(String enterCd) {
        return jdbc.query("SELECT log_id, emp_id, track, use_end_date, action, run_date, notice_id, detail, created_at"
                + " FROM leave_promo_auto_log WHERE enter_cd = ? ORDER BY created_at DESC, log_id DESC"
                + " FETCH FIRST 100 ROWS ONLY",
                (rs, i) -> new AutoLog(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getDate(4).toLocalDate(),
                        rs.getString(5), rs.getDate(6).toLocalDate(), (Long) rs.getObject(7, Long.class),
                        rs.getString(8), rs.getTimestamp(9).toLocalDateTime()), enterCd);
    }

    private static String yn(boolean b) {
        return b ? "Y" : "N";
    }

    public record PendingAlert(long logId, String line) {
    }

    public Optional<String> activeLogin(String enterCd, long empId) {
        return jdbc.queryForList("SELECT login_id FROM app_user WHERE enter_cd = ? AND emp_id = ? AND active_yn = 'Y'",
                String.class, enterCd, empId).stream().findFirst();
    }

    public List<PendingAlert> lockPendingAlerts(String enterCd) {
        return jdbc.query("""
                SELECT l.log_id, e.emp_no, e.emp_name, l.detail
                  FROM leave_promo_auto_log l
                  JOIN employee e ON e.enter_cd = l.enter_cd AND e.emp_id = l.emp_id
                 WHERE l.enter_cd = ? AND l.action <> 'FIRST_SENT' AND l.delivered_at IS NULL
                 ORDER BY l.log_id
                   FOR UPDATE OF l.delivered_at SKIP LOCKED
                """, (rs, i) -> new PendingAlert(rs.getLong(1),
                rs.getString(2) + " " + rs.getString(3) + " — " + rs.getString(4)), enterCd);
    }

    public void markDelivered(String enterCd, List<PendingAlert> alerts, LocalDateTime now) {
        jdbc.batchUpdate("UPDATE leave_promo_auto_log SET delivered_at = ? WHERE enter_cd = ? AND log_id = ?",
                alerts, 100, (ps, alert) -> {
                    ps.setTimestamp(1, Timestamp.valueOf(now));
                    ps.setString(2, enterCd);
                    ps.setLong(3, alert.logId());
                });
    }
}
