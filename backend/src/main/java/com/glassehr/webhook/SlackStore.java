package com.glassehr.webhook;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 슬랙 알림 설정·전송 기록 DB 접근(#208). 테이블: V074 tenant_slack_config·tenant_slack_delivery.
 * 고객사·법인 조건은 부르는 쪽({@link SlackService})이 세션에서 꺼낸 값으로 넘긴다.
 */
@Repository
public class SlackStore {

    private final JdbcTemplate jdbc;

    public SlackStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 저장된 설정. urlEnc 는 암호문(마스터 키 urlKeyVersion, context = 고객사). */
    public record Config(String tenantId, byte[] urlEnc, int urlKeyVersion, String events, String sensitiveLeaveLabel,
            boolean enabled, String updatedBy, LocalDateTime updatedAt) {
    }

    /** 휴가 신청 알림 문장에 쓰는 값. 휴가 종류는 읽지 않는다(민감 휴가 표시 이름으로만 보낸다). */
    public record LeaveInfo(String empName, LocalDate startDate, LocalDate endDate) {
    }

    /** 전송할 한 건과 그 고객사 설정. */
    public record Pending(long deliveryId, String enterCd, String tenantId, String eventType, String text, int attempts,
            Config config) {
    }

    public record DeliveryRow(long deliveryId, String event, String text, String status, int attempts,
            LocalDateTime nextAttemptAt, LocalDateTime lastAttemptAt, Integer lastHttpStatus, String lastError,
            LocalDateTime createdAt, LocalDateTime deliveredAt) {
    }

    private static final String CONFIG_COLUMNS = "tenant_id, webhook_url_enc, url_key_version, events,"
            + " sensitive_leave_label, enabled_yn, updated_by, updated_at";

    private static Config config(java.sql.ResultSet rs, int offset) throws java.sql.SQLException {
        return new Config(rs.getString(offset), rs.getBytes(offset + 1), rs.getInt(offset + 2), rs.getString(offset + 3),
                rs.getString(offset + 4), "Y".equals(rs.getString(offset + 5)), rs.getString(offset + 6),
                rs.getTimestamp(offset + 7).toLocalDateTime());
    }

    public Optional<Config> config(String tenantId) {
        return jdbc.query("SELECT " + CONFIG_COLUMNS + " FROM tenant_slack_config WHERE tenant_id = ?",
                (rs, i) -> config(rs, 1), tenantId).stream().findFirst();
    }

    public List<Config> allConfigs() {
        return jdbc.query("SELECT " + CONFIG_COLUMNS + " FROM tenant_slack_config", (rs, i) -> config(rs, 1));
    }

    public void save(Config c) {
        int n = jdbc.update("UPDATE tenant_slack_config SET webhook_url_enc = ?, url_key_version = ?, events = ?,"
                + " sensitive_leave_label = ?, enabled_yn = ?, updated_by = ?, updated_at = SYSTIMESTAMP WHERE tenant_id = ?",
                c.urlEnc(), c.urlKeyVersion(), c.events(), c.sensitiveLeaveLabel(), c.enabled() ? "Y" : "N",
                c.updatedBy(), c.tenantId());
        if (n == 0) {
            jdbc.update("INSERT INTO tenant_slack_config (tenant_id, webhook_url_enc, url_key_version, events,"
                    + " sensitive_leave_label, enabled_yn, updated_by) VALUES (?, ?, ?, ?, ?, ?, ?)", c.tenantId(),
                    c.urlEnc(), c.urlKeyVersion(), c.events(), c.sensitiveLeaveLabel(), c.enabled() ? "Y" : "N",
                    c.updatedBy());
        }
    }

    /** 마스터 키 교체 뒤 다시 암호화한 주소만 바꾼다. */
    public void updateUrl(String tenantId, byte[] urlEnc, int keyVersion) {
        jdbc.update("UPDATE tenant_slack_config SET webhook_url_enc = ?, url_key_version = ? WHERE tenant_id = ?",
                urlEnc, keyVersion, tenantId);
    }

    public Optional<String> tenantOf(String enterCd) {
        return jdbc.query("SELECT tenant_id FROM enter_company WHERE enter_cd = ?", (rs, i) -> rs.getString(1), enterCd)
                .stream().findFirst();
    }

    public Optional<LeaveInfo> leave(String enterCd, long reqId) {
        return jdbc.query("SELECT e.emp_name, r.start_date, r.end_date FROM family_leave_request r JOIN employee e"
                + " ON e.enter_cd = r.enter_cd AND e.emp_id = r.emp_id WHERE r.enter_cd = ? AND r.req_id = ?",
                (rs, i) -> new LeaveInfo(rs.getString(1), rs.getDate(2).toLocalDate(), rs.getDate(3).toLocalDate()),
                enterCd, reqId).stream().findFirst();
    }

    public void insert(String tenantId, String enterCd, String eventType, String text, LocalDateTime now) {
        jdbc.update("INSERT INTO tenant_slack_delivery (tenant_id, enter_cd, event_type, message_text, delivery_status,"
                + " attempt_count, next_attempt_at, created_at) VALUES (?, ?, ?, ?, 'PENDING', 0, ?, ?)", tenantId, enterCd,
                eventType, text, Timestamp.valueOf(now), Timestamp.valueOf(now));
    }

    /** 보낼 때가 된 전송(법인·ID). */
    public record Due(String enterCd, long deliveryId) {
    }

    /** 보낼 때가 된 전송(오래된 것부터 limit 건). */
    public List<Due> due(LocalDateTime now, int limit) {
        return jdbc.query("SELECT enter_cd, delivery_id FROM tenant_slack_delivery WHERE delivery_status = 'PENDING'"
                + " AND next_attempt_at <= ? ORDER BY next_attempt_at, delivery_id FETCH FIRST " + limit + " ROWS ONLY",
                (rs, i) -> new Due(rs.getString(1), rs.getLong(2)), Timestamp.valueOf(now));
    }

    /** 다른 서버의 잡과 겹치지 않게 next_attempt_at 을 미뤄 잡는다. 1행이면 내 것. */
    public boolean claim(Due d, LocalDateTime now, LocalDateTime leaseUntil) {
        return jdbc.update("UPDATE tenant_slack_delivery SET next_attempt_at = ? WHERE enter_cd = ? AND delivery_id = ?"
                + " AND delivery_status = 'PENDING' AND next_attempt_at <= ?", Timestamp.valueOf(leaseUntil),
                d.enterCd(), d.deliveryId(), Timestamp.valueOf(now)) == 1;
    }

    public Optional<Pending> pending(Due d) {
        return jdbc.query("SELECT d.delivery_id, d.enter_cd, d.tenant_id, d.event_type, d.message_text, d.attempt_count, c."
                + CONFIG_COLUMNS.replace(", ", ", c.") + " FROM tenant_slack_delivery d JOIN tenant_slack_config c"
                + " ON c.tenant_id = d.tenant_id WHERE d.enter_cd = ? AND d.delivery_id = ?",
                (rs, i) -> new Pending(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getInt(6), config(rs, 7)), d.enterCd(), d.deliveryId()).stream().findFirst();
    }

    public void retry(Pending p, int attempts, LocalDateTime next, LocalDateTime now, Integer httpStatus, String error) {
        jdbc.update("UPDATE tenant_slack_delivery SET attempt_count = ?, next_attempt_at = ?, last_attempt_at = ?,"
                + " last_http_status = ?, last_error = ? WHERE enter_cd = ? AND delivery_id = ?", attempts,
                Timestamp.valueOf(next), Timestamp.valueOf(now), httpStatus, error, p.enterCd(), p.deliveryId());
    }

    public void finish(Pending p, String status, int attempts, LocalDateTime now, Integer httpStatus, String error) {
        jdbc.update("UPDATE tenant_slack_delivery SET delivery_status = ?, attempt_count = ?, next_attempt_at = NULL,"
                + " last_attempt_at = ?, last_http_status = ?, last_error = ?, delivered_at = ? WHERE enter_cd = ?"
                + " AND delivery_id = ?", status, attempts, Timestamp.valueOf(now), httpStatus, error,
                "SUCCEEDED".equals(status) ? Timestamp.valueOf(now) : null, p.enterCd(), p.deliveryId());
    }

    /** 연동을 끄면 그 고객사 모든 법인의 기다리던 전송을 보내지 않고 끝낸다. */
    public void failPending(String tenantId, String reason) {
        jdbc.update("UPDATE tenant_slack_delivery SET delivery_status = 'FAILED', next_attempt_at = NULL, last_error = ?"
                + " WHERE enter_cd IN (SELECT enter_cd FROM enter_company WHERE tenant_id = ?) AND tenant_id = ?"
                + " AND delivery_status = 'PENDING'", reason, tenantId, tenantId);
    }

    /** 세션 고객사·현재 법인의 최근 전송 기록. */
    public List<DeliveryRow> recent(String tenantId, String enterCd, int limit) {
        return jdbc.query("SELECT delivery_id, event_type, message_text, delivery_status, attempt_count, next_attempt_at,"
                + " last_attempt_at, last_http_status, last_error, created_at, delivered_at FROM tenant_slack_delivery"
                + " WHERE tenant_id = ? AND enter_cd = ? ORDER BY delivery_id DESC FETCH FIRST " + limit + " ROWS ONLY",
                (rs, i) -> new DeliveryRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5),
                        time(rs.getTimestamp(6)), time(rs.getTimestamp(7)), (Integer) rs.getObject(8, Integer.class),
                        rs.getString(9), time(rs.getTimestamp(10)), time(rs.getTimestamp(11))), tenantId, enterCd);
    }

    private static LocalDateTime time(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
