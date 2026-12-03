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

    /** 대상자 후보(이름·사번 검색). */
    public record CandidateRow(String loginId, long empId, String empNo, String name) {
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

    /**
     * 법인의 사용 중·재직 사원 연결 계정 중 이름·사번에 검색어가 들어간 것(최대 limit 개, 이름 순).
     * 권한 조건은 서비스가 거른다.
     */
    public List<CandidateRow> searchCandidates(String enterCd, String q, int limit) {
        String like = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        return jdbc.query("SELECT u.login_id, e.emp_id, e.emp_no, e.emp_name FROM app_user u"
                + " JOIN employee e ON e.enter_cd = u.enter_cd AND e.emp_id = u.emp_id"
                + " WHERE u.enter_cd = ? AND u.active_yn = 'Y' AND e.emp_status <> 'RETIRED'"
                + " AND (e.emp_name LIKE ? ESCAPE '\\' OR e.emp_no LIKE ? ESCAPE '\\')"
                + " ORDER BY e.emp_name, e.emp_no FETCH FIRST " + limit + " ROWS ONLY",
                (rs, i) -> new CandidateRow(rs.getString("login_id"), rs.getLong("emp_id"), rs.getString("emp_no"),
                        rs.getString("emp_name")), enterCd, like, like);
    }
}
