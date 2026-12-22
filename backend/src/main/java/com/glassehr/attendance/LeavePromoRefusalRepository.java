package com.glassehr.attendance;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 노무수령 거부 통지 기록(V104 leave_promo_refusal, #291). 증빙이라 추가만 한다: 수정·삭제 메서드를 두지 않고,
 * 사원 확인 시각만 비어 있을 때 한 번 기록한다({@link #acknowledge}). 모든 SQL 에 법인 조건을 건다(#126).
 */
@Repository
public class LeavePromoRefusalRepository {

    private static final String COLUMNS = """
            refusal_id, emp_id, designated_date, promo_notice_id, channel, punch_id, notified_at, notified_by,
            notice_text, acknowledged_at""";

    private final NamedParameterJdbcTemplate jdbc;

    public LeavePromoRefusalRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 통지 한 건. channel PUNCH / MANUAL. */
    public record Row(Long refusalId, long empId, LocalDate designatedDate, long promoNoticeId, String channel,
            Long punchId, LocalDateTime notifiedAt, String notifiedBy, String noticeText,
            LocalDateTime acknowledgedAt) {
    }

    public Optional<Row> findOne(String enterCd, long empId, LocalDate date) {
        return jdbc.query("SELECT " + COLUMNS + " FROM leave_promo_refusal"
                + " WHERE enter_cd = :enter AND emp_id = :emp AND designated_date = :d",
                new MapSqlParameterSource().addValue("enter", enterCd).addValue("emp", empId)
                        .addValue("d", java.sql.Date.valueOf(date)),
                (rs, i) -> row(rs)).stream().findFirst();
    }

    public Optional<Row> findByEnterCdAndId(String enterCd, long refusalId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM leave_promo_refusal"
                + " WHERE enter_cd = :enter AND refusal_id = :id",
                new MapSqlParameterSource().addValue("enter", enterCd).addValue("id", refusalId),
                (rs, i) -> row(rs)).stream().findFirst();
    }

    public List<Row> findByDate(String enterCd, LocalDate date) {
        return jdbc.query("SELECT " + COLUMNS + " FROM leave_promo_refusal"
                + " WHERE enter_cd = :enter AND designated_date = :d ORDER BY emp_id",
                new MapSqlParameterSource().addValue("enter", enterCd).addValue("d", java.sql.Date.valueOf(date)),
                (rs, i) -> row(rs));
    }

    /**
     * 추가. 같은 사원·지정일 통지가 이미 있으면(동시 요청 포함, uq_lp_refusal_once) 넣지 않고 빈 값.
     *
     * @return 새 refusal_id
     */
    public Optional<Long> insert(String enterCd, Row r) {
        KeyHolder keys = new GeneratedKeyHolder();
        try {
            jdbc.update("""
                    INSERT INTO leave_promo_refusal (enter_cd, emp_id, designated_date, promo_notice_id, channel,
                        punch_id, notified_at, notified_by, notice_text)
                    VALUES (:enter, :emp, :d, :notice, :channel, :punch, :at, :by, :text)
                    """, new MapSqlParameterSource()
                    .addValue("enter", enterCd)
                    .addValue("emp", r.empId())
                    .addValue("d", java.sql.Date.valueOf(r.designatedDate()))
                    .addValue("notice", r.promoNoticeId())
                    .addValue("channel", r.channel())
                    .addValue("punch", r.punchId())
                    .addValue("at", Timestamp.valueOf(r.notifiedAt()))
                    .addValue("by", r.notifiedBy())
                    .addValue("text", r.noticeText()), keys, new String[] {"refusal_id"});
        } catch (DuplicateKeyException e) {
            return Optional.empty();
        }
        return Optional.of(Optional.ofNullable(keys.getKey()).orElseThrow().longValue());
    }

    /** 사원 확인 시각 최초 기록. 이미 확인했거나 본인 통지가 아니면 0. */
    public int acknowledge(String enterCd, long refusalId, long empId, LocalDateTime at) {
        return jdbc.update("""
                UPDATE leave_promo_refusal SET acknowledged_at = :at
                 WHERE enter_cd = :enter AND refusal_id = :id AND emp_id = :emp AND acknowledged_at IS NULL
                """, new MapSqlParameterSource().addValue("enter", enterCd).addValue("id", refusalId)
                .addValue("emp", empId).addValue("at", Timestamp.valueOf(at)));
    }

    /** 간주 모드 안내 메시지(#291)를 이 대화방에 같은 본문으로 이미 보냈나(배치 재실행 시 중복 방지). */
    public boolean reminderSent(String enterCd, long threadId, String kind, long refId, String body) {
        Integer n = jdbc.queryForObject("""
                SELECT COUNT(*) FROM msg_message
                 WHERE enter_cd = :enter AND thread_id = :thread AND msg_kind = :kind AND ref_id = :ref
                   AND body = :body
                """, new MapSqlParameterSource().addValue("enter", enterCd).addValue("thread", threadId)
                .addValue("kind", kind).addValue("ref", refId).addValue("body", body), Integer.class);
        return n != null && n > 0;
    }

    private static Row row(ResultSet rs) throws SQLException {
        long punch = rs.getLong("punch_id");
        Long punchId = rs.wasNull() ? null : punch;
        Timestamp ack = rs.getTimestamp("acknowledged_at");
        return new Row(rs.getLong("refusal_id"), rs.getLong("emp_id"),
                rs.getDate("designated_date").toLocalDate(), rs.getLong("promo_notice_id"), rs.getString("channel"),
                punchId, rs.getTimestamp("notified_at").toLocalDateTime(), rs.getString("notified_by"),
                rs.getString("notice_text"), ack == null ? null : ack.toLocalDateTime());
    }
}
