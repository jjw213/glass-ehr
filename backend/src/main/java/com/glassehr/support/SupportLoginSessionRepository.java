package com.glassehr.support;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 지원 전환 세션(V067 support_login_session, #197). 행은 지우지 않고(추가만), 종료 열은 {@code ended_at IS NULL}
 * 조건부 UPDATE 로 한 번만 바꾼다(docs/support-login-design.md 2.1). 시각은 서울 기준 LocalDateTime 으로 저장한다.
 */
@Repository
public class SupportLoginSessionRepository {

    /** 한 행. endedAt 이 null 이면 진행 중. */
    public record Row(long supportId, String tenantId, String enterCd, String actorLoginId, String actorEnterCd,
            long actorEmpId, String actorName, String subjectLoginId, long subjectEmpId, String subjectName, String reason,
            LocalDateTime startedAt, LocalDateTime expiresAt, LocalDateTime endedAt, String endReason) {
    }

    /** 새 행에 넣을 값. */
    public record NewRow(String tenantId, String enterCd, String actorLoginId, String actorEnterCd, long actorEmpId,
            String actorName, String subjectLoginId, long subjectEmpId, String subjectName, String actorPerms,
            String subjectPerms, String reason, LocalDateTime startedAt, LocalDateTime expiresAt, String clientIp) {
    }

    /** 대상자 후보(이름·사번 검색). loginId 는 사용 중 계정이 없으면 null. */
    public record CandidateRow(String loginId, long empId, String empNo, String name, boolean retired) {
    }

    private static final String COLS = "support_id, tenant_id, enter_cd, actor_login_id, actor_enter_cd, actor_emp_id,"
            + " actor_name, subject_login_id, subject_emp_id, subject_name, reason, started_at, expires_at, ended_at, end_reason";

    private static final RowMapper<Row> MAPPER = (rs, i) -> new Row(rs.getLong("support_id"), rs.getString("tenant_id"),
            rs.getString("enter_cd"), rs.getString("actor_login_id"), rs.getString("actor_enter_cd"), rs.getLong("actor_emp_id"),
            rs.getString("actor_name"), rs.getString("subject_login_id"), rs.getLong("subject_emp_id"),
            rs.getString("subject_name"), rs.getString("reason"), time(rs.getTimestamp("started_at")),
            time(rs.getTimestamp("expires_at")), time(rs.getTimestamp("ended_at")), rs.getString("end_reason"));

    private final JdbcTemplate jdbc;

    public SupportLoginSessionRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static LocalDateTime time(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }

    /**
     * 새 전환. 같은 관리자의 진행 중 전환이 있으면 유일 인덱스(uq_support_login_active)가 막아
     * {@link org.springframework.dao.DuplicateKeyException}.
     */
    public long insert(NewRow r) {
        GeneratedKeyHolder holder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO support_login_session (tenant_id, enter_cd, actor_login_id,"
                    + " actor_enter_cd, actor_emp_id, actor_name, subject_login_id, subject_emp_id, subject_name, actor_perms,"
                    + " subject_perms, reason, started_at, expires_at, client_ip)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"support_id"});
            ps.setString(1, r.tenantId());
            ps.setString(2, r.enterCd());
            ps.setString(3, r.actorLoginId());
            ps.setString(4, r.actorEnterCd());
            ps.setLong(5, r.actorEmpId());
            ps.setString(6, r.actorName());
            ps.setString(7, r.subjectLoginId());
            ps.setLong(8, r.subjectEmpId());
            ps.setString(9, r.subjectName());
            ps.setString(10, r.actorPerms());
            ps.setString(11, r.subjectPerms());
            ps.setString(12, r.reason());
            ps.setTimestamp(13, Timestamp.valueOf(r.startedAt()));
            ps.setTimestamp(14, Timestamp.valueOf(r.expiresAt()));
            ps.setString(15, r.clientIp());
            return ps;
        }, holder);
        Number id = holder.getKey();
        if (id == null) {
            throw new IllegalStateException("support_id 를 받지 못했어요");
        }
        return id.longValue();
    }

    /** 법인(전환 중 현재 법인 = 대상자 법인)의 전환 행. 다른 법인 행은 보이지 않는다. */
    public Optional<Row> find(String enterCd, long supportId) {
        return jdbc.query("SELECT " + COLS + " FROM support_login_session WHERE enter_cd = ? AND support_id = ?", MAPPER,
                enterCd, supportId).stream().findFirst();
    }

    /** 진행 중이면 끝낸다. 이번 호출이 끝냈으면 true(여러 서버가 동시에 끝내도 한 번만 true, 설계 6장). */
    public boolean end(String enterCd, long supportId, String endReason, LocalDateTime now) {
        return jdbc.update("UPDATE support_login_session SET ended_at = ?, end_reason = ?"
                + " WHERE enter_cd = ? AND support_id = ? AND ended_at IS NULL", Timestamp.valueOf(now), endReason, enterCd,
                supportId) == 1;
    }

    /** 대상자 본인의 전환 기록(최근 순, 최대 limit 개, #199 내 계정 접속 기록). */
    public List<Row> listBySubject(String enterCd, String subjectLoginId, int limit) {
        return jdbc.query("SELECT " + COLS + " FROM support_login_session WHERE enter_cd = ? AND subject_login_id = ?"
                + " ORDER BY started_at DESC, support_id DESC FETCH FIRST " + limit + " ROWS ONLY", MAPPER, enterCd,
                subjectLoginId);
    }

    /**
     * 법인의 전환 기록 중 시작 시각이 [from, to) 이고 조건(null 이면 조건 없음)에 맞는 것, 최근 순(최대 limit 개).
     * 관리자 전체 조회(#199).
     */
    public List<Row> search(String enterCd, LocalDateTime from, LocalDateTime to, String actorLoginId,
            String subjectLoginId, int limit) {
        return jdbc.query("SELECT " + COLS + " FROM support_login_session WHERE enter_cd = ?"
                + " AND started_at >= ? AND started_at < ?"
                + " AND (? IS NULL OR actor_login_id = ?) AND (? IS NULL OR subject_login_id = ?)"
                + " ORDER BY started_at DESC, support_id DESC FETCH FIRST " + limit + " ROWS ONLY", MAPPER, enterCd,
                Timestamp.valueOf(from), Timestamp.valueOf(to), actorLoginId, actorLoginId, subjectLoginId,
                subjectLoginId);
    }

    /** 전환 한 행을 가리키는 키. */
    public record Key(String enterCd, long supportId) {
    }

    /** 작업 기록 건수(대상 종류·결과별). targetType 은 없을 수 있다. */
    public record ActionCount(String targetType, String result, int count) {
    }

    private static final RowMapper<Key> KEY = (rs, i) -> new Key(rs.getString("enter_cd"), rs.getLong("support_id"));

    /** 요청 없이 만료 시각이 지난 진행 중 전환(설계 6장 예약 작업). 모든 고객사. */
    public List<Key> findExpiredOpen(LocalDateTime now, int limit) {
        return jdbc.query("SELECT enter_cd, support_id FROM support_login_session WHERE ended_at IS NULL AND expires_at <= ?"
                + " ORDER BY expires_at FETCH FIRST " + limit + " ROWS ONLY", KEY, Timestamp.valueOf(now));
    }

    /**
     * since 이후 끝났는데 종료 알림이 아직 없는 전환(알림 실패 재시도, 설계 6장).
     * 관리자가 다른 법인 소속인 전환은 메신저 알림 대상이 아니라 뺀다(SupportLoginNotifier.directPossible).
     */
    public List<Key> findUnnoticed(LocalDateTime since, int limit) {
        return jdbc.query("SELECT enter_cd, support_id FROM support_login_session WHERE ended_at IS NOT NULL"
                + " AND notice_message_id IS NULL AND actor_enter_cd = enter_cd AND ended_at >= ?"
                + " ORDER BY ended_at FETCH FIRST " + limit + " ROWS ONLY", KEY, Timestamp.valueOf(since));
    }

    /**
     * 종료 알림을 넣을 차례인지 확인하며 행을 잠근다(같은 값으로 UPDATE). 끝났고 알림이 아직 없으면 true.
     * 관리자가 다른 법인 소속이면 메신저 알림 대상이 아니라 false.
     * 다른 트랜잭션이 먼저 잡았으면 그 트랜잭션이 끝날 때까지 기다린 뒤 false(알림이 이미 들어갔으므로).
     */
    public boolean claimNotice(String enterCd, long supportId) {
        return jdbc.update("UPDATE support_login_session SET notice_message_id = NULL WHERE enter_cd = ? AND support_id = ?"
                + " AND ended_at IS NOT NULL AND notice_message_id IS NULL AND actor_enter_cd = enter_cd", enterCd,
                supportId) == 1;
    }

    /** 종료 알림 메시지 id 를 남긴다(한 번만). */
    public void setNotice(String enterCd, long supportId, long messageId) {
        jdbc.update("UPDATE support_login_session SET notice_message_id = ? WHERE enter_cd = ? AND support_id = ?"
                + " AND notice_message_id IS NULL", messageId, enterCd, supportId);
    }

    /** 전환 한 번의 작업 기록(V068 support_login_action) 건수. 값은 읽지 않는다. */
    public List<ActionCount> actionCounts(String enterCd, long supportId) {
        return jdbc.query("SELECT target_type, result, COUNT(*) AS n FROM support_login_action"
                + " WHERE enter_cd = ? AND support_id = ? GROUP BY target_type, result ORDER BY target_type, result",
                (rs, i) -> new ActionCount(rs.getString("target_type"), rs.getString("result"), rs.getInt("n")),
                enterCd, supportId);
    }

    /** 전환 한 번의 민감정보 열람 성공(V068 두 열람 로그의 support_id) 항목별 건수. */
    public List<ActionCount> privacyCounts(String enterCd, long supportId) {
        // 전환 중 열람 로그의 enter_cd = 대상 법인(V032 4.4) = 전환 법인.
        return jdbc.query("SELECT item_code, COUNT(*) AS n FROM ("
                + " SELECT item_code FROM privacy_access_log WHERE enter_cd = ? AND support_id = ? AND result = 'SUCCESS'"
                + " UNION ALL SELECT 'RRN' AS item_code FROM rrn_access_log"
                + " WHERE enter_cd = ? AND support_id = ? AND result = 'SUCCESS')"
                + " GROUP BY item_code ORDER BY item_code",
                (rs, i) -> new ActionCount(rs.getString("item_code"), null, rs.getInt("n")), enterCd, supportId, enterCd,
                supportId);
    }

    /**
     * 법인의 사원 중 이름·사번에 검색어가 들어간 것과 그 사원의 사용 중 로그인 계정(최대 limit 행, 이름 순).
     * 계정이 없는 사원(loginId null)·퇴사자도 돌려줘서 서비스가 빠진 사람을 이유별로 셀 수 있게 한다(#243).
     * 권한 조건은 서비스가 거른다.
     */
    public List<CandidateRow> searchCandidates(String enterCd, String q, int limit) {
        String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.query("SELECT u.login_id, e.emp_id, e.emp_no, e.emp_name, e.emp_status FROM employee e"
                + " LEFT JOIN app_user u ON u.enter_cd = e.enter_cd AND u.emp_id = e.emp_id AND u.active_yn = 'Y'"
                + " WHERE e.enter_cd = ?"
                + " AND (e.emp_name LIKE ? ESCAPE '\\' OR e.emp_no LIKE ? ESCAPE '\\')"
                + " ORDER BY e.emp_name, e.emp_no, u.login_id FETCH FIRST " + limit + " ROWS ONLY",
                (rs, i) -> new CandidateRow(rs.getString("login_id"), rs.getLong("emp_id"), rs.getString("emp_no"),
                        rs.getString("emp_name"), "RETIRED".equals(rs.getString("emp_status"))), enterCd, like, like);
    }
}
