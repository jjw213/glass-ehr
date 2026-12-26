package com.glassehr.ops;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 운영자 작업 감사 기록(#176, docs/saas-design.md 2장). 누가(운영자 아이디)·언제·어느 고객사·무엇을 했는지 남긴다.
 * 운영자는 모든 고객사 데이터를 볼 수 있으므로 조회도 남긴다(개인정보 보호법 제29조 접근 통제·접속기록 취지).
 * 트랜잭션 밖에서 바로 남겨, 로그인 실패처럼 뒤따르는 처리가 실패해도 기록은 남는다.
 */
@Service
public class OpsAudit {

    /**
     * 감사 기록 작업 종류. V132 ck_ops_audit_action 과 같은 값(V064 + 해지·내보내기·파기 #181 + 기본 로그인 배경 #412
     * + 모듈 구독 정책 #414 + 민감정보 삭제 안내·취소·실행 #432).
     */
    public enum Action {
        ACCOUNT_CREATE, LOGIN_SUCCESS, LOGIN_FAIL, LOGOUT, TENANT_LIST_VIEW, AUDIT_LOG_VIEW,
        TENANT_DETAIL_VIEW, TENANT_STATUS_CHANGE, TENANT_MODULE_CHANGE,
        RRN_KEY_VIEW, RRN_KEY_ROTATE, RRN_REENCRYPT, RRN_KEY_DESTROY,
        TRIAL_LIST_VIEW, TRIAL_APPROVE, TRIAL_REJECT, TRIAL_EXPIRE, TRIAL_DEMO_CLEAR,
        TENANT_TERMINATE, TENANT_TERMINATION_VIEW, TENANT_EXPORT_CREATE, TENANT_EXPORT_DOWNLOAD, TENANT_DESTROY,
        SERVICE_BACKGROUND_SAVE, SERVICE_BACKGROUND_DELETE, MODULE_POLICY_CHANGE,
        SENSITIVE_PURGE_NOTICE, SENSITIVE_PURGE_CANCEL, SENSITIVE_PURGE,
        /** 데모 서버의 데모 데이터 지우고 다시 만들기(V144, DemoDataService). */
        DEMO_DATA_REBUILD
    }

    /** 사람이 아닌 서버 작업(체험 만료 등)의 감사 기록 주체. */
    public static final String SYSTEM = "system";

    /** 조회 화면 한 줄. */
    public record Entry(long logId, String opsLoginId, String tenantId, String action, String detail, String clientIp,
            LocalDateTime occurredAt) {
    }

    /** 조회 화면에 한 번에 보여 주는 최근 기록 수. */
    static final int MAX_ROWS = 200;
    private static final int MAX_ID = 50;
    private static final int MAX_DETAIL = 200;

    private final JdbcTemplate jdbc;

    public OpsAudit(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(String opsLoginId, String tenantId, Action action, String detail, String clientIp) {
        jdbc.update("INSERT INTO ops_audit_log (ops_login_id, tenant_id, action_code, detail, client_ip)"
                + " VALUES (?, ?, ?, ?, ?)", cut(opsLoginId == null || opsLoginId.isBlank() ? "-" : opsLoginId, MAX_ID),
                tenantId, action.name(), detail == null ? null : cut(detail, MAX_DETAIL), cut(clientIp, 45));
    }

    /** 최근 기록(새것부터, {@link #MAX_ROWS}건). 고객사를 주면 그 고객사 기록만. */
    public List<Entry> recent(String tenantId) {
        List<Object> args = new ArrayList<>();
        String where = "";
        if (tenantId != null && !tenantId.isBlank()) {
            where = " WHERE tenant_id = ?";
            args.add(tenantId.strip());
        }
        args.add(MAX_ROWS);
        return jdbc.query("SELECT log_id, ops_login_id, tenant_id, action_code, detail, client_ip, occurred_at"
                + " FROM ops_audit_log" + where + " ORDER BY log_id DESC FETCH FIRST ? ROWS ONLY",
                (rs, i) -> {
                    Timestamp at = rs.getTimestamp("occurred_at");
                    return new Entry(rs.getLong("log_id"), rs.getString("ops_login_id"), rs.getString("tenant_id"),
                            rs.getString("action_code"), rs.getString("detail"), rs.getString("client_ip"),
                            at == null ? null : at.toLocalDateTime());
                }, args.toArray());
    }

    private static String cut(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
