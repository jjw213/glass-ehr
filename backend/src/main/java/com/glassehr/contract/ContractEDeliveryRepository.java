package com.glassehr.contract;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 근로계약서 전자 교부·확인 기록(V107 contract_e_delivery, #296). 증빙이라 삭제 메서드를 두지 않는다.
 * 상태 변경은 PENDING → CONFIRMED(확인 기록 1회), PENDING → VOID(확인 전 계약 수정)만 한다. 모든 SQL 에 법인 조건을 건다.
 */
@Repository
public class ContractEDeliveryRepository {

    public static final String PENDING = "PENDING";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String VOID = "VOID";
    /** 확인 방식: 직원이 '내용을 확인했습니다'를 누름. 전자서명을 더하면 값만 늘린다(V107 ck_ced_confirm). */
    public static final String METHOD_CONFIRM = "CONFIRM";

    private static final String COLUMNS = """
            delivery_id, contract_id, emp_id, issue_id, doc_sha256, status, delivered_at, delivered_by, remind_count,
            last_notified_at, first_viewed_at, confirm_method, confirmed_at, confirm_ip, confirm_device, confirm_sha256,
            voided_at""";

    private final NamedParameterJdbcTemplate jdbc;

    public ContractEDeliveryRepository(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Row(long deliveryId, long contractId, long empId, long issueId, String docSha256, String status,
            LocalDateTime deliveredAt, String deliveredBy, int remindCount, LocalDateTime lastNotifiedAt,
            LocalDateTime firstViewedAt, String confirmMethod, LocalDateTime confirmedAt, String confirmIp,
            String confirmDevice, String confirmSha256, LocalDateTime voidedAt) {
    }

    public Optional<Row> find(String enterCd, long deliveryId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM contract_e_delivery WHERE enter_cd = :enter AND delivery_id = :id",
                p(enterCd).addValue("id", deliveryId), (rs, i) -> row(rs)).stream().findFirst();
    }

    /** 확인 기록용: 행을 잠가 읽는다(같은 교부를 두 번 확인하지 않게). */
    public Optional<Row> findForUpdate(String enterCd, long deliveryId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM contract_e_delivery WHERE enter_cd = :enter AND delivery_id = :id"
                + " FOR UPDATE", p(enterCd).addValue("id", deliveryId), (rs, i) -> row(rs)).stream().findFirst();
    }

    /** 계약의 무효 아닌 교부(PENDING·CONFIRMED). */
    public Optional<Row> findActiveByContract(String enterCd, long contractId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM contract_e_delivery WHERE enter_cd = :enter"
                + " AND contract_id = :c AND status <> 'VOID'", p(enterCd).addValue("c", contractId),
                (rs, i) -> row(rs)).stream().findFirst();
    }

    /** 사원의 교부 기록(무효 포함), 최근 순. */
    public List<Row> findByEmp(String enterCd, long empId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM contract_e_delivery WHERE enter_cd = :enter AND emp_id = :emp"
                + " ORDER BY delivered_at DESC, delivery_id DESC", p(enterCd).addValue("emp", empId), (rs, i) -> row(rs));
    }

    /** 미확인(PENDING) 교부, 오래된 순. */
    public List<Row> findPending(String enterCd) {
        return jdbc.query("SELECT " + COLUMNS + " FROM contract_e_delivery WHERE enter_cd = :enter AND status = 'PENDING'"
                + " ORDER BY delivered_at, delivery_id", p(enterCd), (rs, i) -> row(rs));
    }

    public long insert(String enterCd, long contractId, long empId, long issueId, String sha, LocalDateTime at,
            String by) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update("""
                INSERT INTO contract_e_delivery (enter_cd, contract_id, emp_id, issue_id, doc_sha256, status,
                    delivered_at, delivered_by, remind_count, last_notified_at)
                VALUES (:enter, :c, :emp, :issue, :sha, 'PENDING', :at, :by, 0, :at)
                """, p(enterCd).addValue("c", contractId).addValue("emp", empId).addValue("issue", issueId)
                .addValue("sha", sha).addValue("at", Timestamp.valueOf(at)).addValue("by", by), keys,
                new String[] {"delivery_id"});
        return Optional.ofNullable(keys.getKey()).orElseThrow().longValue();
    }

    /** 직원이 처음 열람한 시각(처음 한 번만). */
    public void markViewed(String enterCd, long deliveryId, LocalDateTime at) {
        jdbc.update("UPDATE contract_e_delivery SET first_viewed_at = :at WHERE enter_cd = :enter"
                + " AND delivery_id = :id AND first_viewed_at IS NULL",
                p(enterCd).addValue("id", deliveryId).addValue("at", Timestamp.valueOf(at)));
    }

    /** 확인 기록(PENDING 일 때만). @return 바뀐 행 수 */
    public int confirm(String enterCd, long deliveryId, String method, LocalDateTime at, String ip, String device,
            String sha) {
        return jdbc.update("""
                UPDATE contract_e_delivery
                   SET status = 'CONFIRMED', confirm_method = :method, confirmed_at = :at, confirm_ip = :ip,
                       confirm_device = :device, confirm_sha256 = :sha,
                       first_viewed_at = COALESCE(first_viewed_at, :at)
                 WHERE enter_cd = :enter AND delivery_id = :id AND status = 'PENDING'
                """, p(enterCd).addValue("id", deliveryId).addValue("method", method)
                .addValue("at", Timestamp.valueOf(at)).addValue("ip", ip).addValue("device", device)
                .addValue("sha", sha));
    }

    /** 확인 전 교부를 무효로(계약 수정). @return 바뀐 행 수 */
    public int voidPending(String enterCd, long contractId, LocalDateTime at) {
        return jdbc.update("UPDATE contract_e_delivery SET status = 'VOID', voided_at = :at WHERE enter_cd = :enter"
                + " AND contract_id = :c AND status = 'PENDING'",
                p(enterCd).addValue("c", contractId).addValue("at", Timestamp.valueOf(at)));
    }

    /** 재알림 기록(PENDING 일 때만). */
    public int markReminded(String enterCd, long deliveryId, LocalDateTime at) {
        return jdbc.update("UPDATE contract_e_delivery SET remind_count = remind_count + 1, last_notified_at = :at"
                + " WHERE enter_cd = :enter AND delivery_id = :id AND status = 'PENDING'",
                p(enterCd).addValue("id", deliveryId).addValue("at", Timestamp.valueOf(at)));
    }

    private static MapSqlParameterSource p(String enterCd) {
        return new MapSqlParameterSource().addValue("enter", enterCd);
    }

    private static LocalDateTime ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toLocalDateTime();
    }

    private static Row row(ResultSet rs) throws SQLException {
        return new Row(rs.getLong("delivery_id"), rs.getLong("contract_id"), rs.getLong("emp_id"),
                rs.getLong("issue_id"), rs.getString("doc_sha256"), rs.getString("status"), ts(rs, "delivered_at"),
                rs.getString("delivered_by"), rs.getInt("remind_count"), ts(rs, "last_notified_at"),
                ts(rs, "first_viewed_at"), rs.getString("confirm_method"), ts(rs, "confirmed_at"),
                rs.getString("confirm_ip"), rs.getString("confirm_device"), rs.getString("confirm_sha256"),
                ts(rs, "voided_at"));
    }
}
