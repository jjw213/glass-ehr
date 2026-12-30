package com.glassehr.workperiod;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 작업 기간·이력·마감 후 수정 요청 DB 접근(#219). 테이블: V076 work_period·work_period_hist·work_period_correction.
 * 법인 조건은 부르는 쪽이 세션(또는 결재 문서)의 법인으로 넘긴다.
 */
@Repository
public class WorkPeriodStore {

    static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");

    private final JdbcTemplate jdbc;

    public WorkPeriodStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record HistRow(long histId, String action, String fromStage, String toStage, String reason,
            String actorLoginId, Long actorEmpId, LocalDateTime actedAt) {
    }

    public record CorrectionRow(long correctionId, WorkPeriodKind kind, YearMonth month, long requesterEmpId,
            String requesterName, String requesterLoginId, String content, String status, LocalDateTime requestedAt,
            LocalDateTime decidedAt, String resolution, String resolveNote, String resolvedBy,
            LocalDateTime resolvedAt) {
    }

    static String month(YearMonth m) {
        return m.format(MONTH);
    }

    /**
     * 근태 마감과 마감일에 의존하는 정책 저장이 공유하는 법인 단위 잠금.
     * 마감 월 행은 아직 없을 수도 있으므로 항상 존재하는 법인 행을 잠근다.
     */
    public void lockAttendancePolicyBoundary(String enterCd) {
        lockPeriodBoundary(enterCd);
    }

    /** 월 행이 아직 없는 기간까지 포함해 법인별 마감 경계를 보호한다. */
    void lockPeriodBoundary(String enterCd) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    /** 저장된 단계. 행이 없으면 빈 값(= 첫 단계). 잠그지 않는다. */
    public Optional<String> stage(String enterCd, WorkPeriodKind kind, YearMonth m) {
        return jdbc.queryForList("SELECT stage FROM work_period WHERE enter_cd = ? AND period_kind = ? AND period_month = ?",
                String.class, enterCd, kind.name(), month(m)).stream().findFirst();
    }

    /** 행이 없으면 첫 단계로 만들고, 행을 잠근 뒤 현재 단계를 돌려준다(같은 기간 단계 변경을 줄 세운다). */
    public String lockStage(String enterCd, WorkPeriodKind kind, YearMonth m, String actor) {
        try {
            jdbc.update("MERGE INTO work_period t USING (SELECT ? enter_cd, ? period_kind, ? period_month FROM dual) s"
                    + " ON (t.enter_cd = s.enter_cd AND t.period_kind = s.period_kind AND t.period_month = s.period_month)"
                    + " WHEN NOT MATCHED THEN INSERT (enter_cd, period_kind, period_month, stage, updated_by)"
                    + " VALUES (s.enter_cd, s.period_kind, s.period_month, ?, ?)",
                    enterCd, kind.name(), month(m), kind.firstStage(), actor);
        } catch (DuplicateKeyException e) {
            // 동시에 다른 요청이 먼저 만들었다. 아래에서 그 행을 잠근다.
        }
        return jdbc.queryForObject("SELECT stage FROM work_period WHERE enter_cd = ? AND period_kind = ?"
                + " AND period_month = ? FOR UPDATE", String.class, enterCd, kind.name(), month(m));
    }

    /** {@link #lockStage}로 잠근 행의 단계를 바꾸고 이력(감사 기록)을 남긴다. */
    public void changeStage(String enterCd, WorkPeriodKind kind, YearMonth m, String action, String from, String to,
            String reason, String actorLoginId, Long actorEmpId) {
        jdbc.update("UPDATE work_period SET stage = ?, updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ?"
                + " AND period_kind = ? AND period_month = ?", to, actorLoginId, enterCd, kind.name(), month(m));
        jdbc.update("INSERT INTO work_period_hist (enter_cd, period_kind, period_month, action, from_stage, to_stage,"
                + " reason, actor_login_id, actor_emp_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, kind.name(),
                month(m), action, from, to, reason, actorLoginId, actorEmpId);
    }

    /** 잠긴 단계({@link WorkPeriodKind#isLocked})인 가장 늦은 월. 없으면 빈 값. 잠그지 않는다. */
    public Optional<YearMonth> latestLocked(String enterCd, WorkPeriodKind kind) {
        List<String> locked = kind.stages().subList(kind.indexOf(kind.lockStage()), kind.stages().size());
        String in = String.join(", ", java.util.Collections.nCopies(locked.size(), "?"));
        List<Object> args = new ArrayList<>(List.of(enterCd, kind.name()));
        args.addAll(locked);
        String max = jdbc.queryForObject("SELECT MAX(period_month) FROM work_period WHERE enter_cd = ?"
                + " AND period_kind = ? AND stage IN (" + in + ")", String.class, args.toArray());
        return Optional.ofNullable(max).map(v -> YearMonth.parse(v, MONTH));
    }

    public List<HistRow> history(String enterCd, WorkPeriodKind kind, YearMonth m) {
        return jdbc.query("SELECT hist_id, action, from_stage, to_stage, reason, actor_login_id, actor_emp_id, acted_at"
                + " FROM work_period_hist WHERE enter_cd = ? AND period_kind = ? AND period_month = ? ORDER BY hist_id",
                (rs, i) -> new HistRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), nullableLong(rs, 7), rs.getTimestamp(8).toLocalDateTime()),
                enterCd, kind.name(), month(m));
    }

    public long insertCorrection(String enterCd, WorkPeriodKind kind, YearMonth m, long empId, String loginId,
            String content) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO work_period_correction (enter_cd, period_kind,"
                    + " period_month, requester_emp_id, requester_login_id, content, status)"
                    + " VALUES (?, ?, ?, ?, ?, ?, 'PENDING')", new String[] {"correction_id"});
            ps.setString(1, enterCd);
            ps.setString(2, kind.name());
            ps.setString(3, month(m));
            ps.setLong(4, empId);
            ps.setString(5, loginId);
            ps.setString(6, content);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private static final String CORRECTION_SELECT = "SELECT c.correction_id, c.period_kind, c.period_month,"
            + " c.requester_emp_id, e.emp_name, c.requester_login_id, c.content, c.status, c.requested_at, c.decided_at,"
            + " c.resolution, c.resolve_note, c.resolved_by, c.resolved_at FROM work_period_correction c"
            + " JOIN employee e ON e.enter_cd = c.enter_cd AND e.emp_id = c.requester_emp_id";

    private static CorrectionRow correction(ResultSet rs, int i) throws SQLException {
        return new CorrectionRow(rs.getLong(1), WorkPeriodKind.valueOf(rs.getString(2)),
                YearMonth.parse(rs.getString(3), MONTH), rs.getLong(4), rs.getString(5), rs.getString(6),
                rs.getString(7), rs.getString(8), time(rs.getTimestamp(9)), time(rs.getTimestamp(10)), rs.getString(11),
                rs.getString(12), rs.getString(13), time(rs.getTimestamp(14)));
    }

    /** 상태 변경은 조건부 UPDATE({@link #decideCorrection}·{@link #resolveCorrection})로 한 번만 되므로 잠그지 않는다. */
    public Optional<CorrectionRow> correction(String enterCd, long id) {
        return jdbc.query(CORRECTION_SELECT + " WHERE c.enter_cd = ? AND c.correction_id = ?",
                WorkPeriodStore::correction, enterCd, id).stream().findFirst();
    }

    /** 법인의 수정 요청 목록. status 가 null 이면 전체. kinds 가 비면 빈 목록. */
    public List<CorrectionRow> corrections(String enterCd, String status, Collection<WorkPeriodKind> kinds) {
        if (kinds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        args.add(enterCd);
        StringBuilder sql = new StringBuilder(CORRECTION_SELECT).append(" WHERE c.enter_cd = ? AND c.period_kind IN (");
        int n = 0;
        for (WorkPeriodKind k : kinds) {
            sql.append(n++ == 0 ? "?" : ", ?");
            args.add(k.name());
        }
        sql.append(')');
        if (status != null) {
            sql.append(" AND c.status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY c.correction_id");
        return jdbc.query(sql.toString(), WorkPeriodStore::correction, args.toArray());
    }

    /** 결재 결과 반영. PENDING 일 때만 바꾼다. 바꾼 건수. */
    public int decideCorrection(String enterCd, long id, String status) {
        return jdbc.update("UPDATE work_period_correction SET status = ?, decided_at = SYSTIMESTAMP WHERE enter_cd = ?"
                + " AND correction_id = ? AND status = 'PENDING'", status, enterCd, id);
    }

    /** 담당자 처리. APPROVED 일 때만 바꾼다. 바꾼 건수. */
    public int resolveCorrection(String enterCd, long id, String resolution, String note, String actor) {
        return jdbc.update("UPDATE work_period_correction SET status = 'RESOLVED', resolution = ?, resolve_note = ?,"
                + " resolved_by = ?, resolved_at = SYSTIMESTAMP WHERE enter_cd = ? AND correction_id = ?"
                + " AND status = 'APPROVED'", resolution, note, actor, enterCd, id);
    }

    /** 법인별 기간 일정(V086 work_period_schedule). */
    public record ScheduleRow(String enterCd, WorkPeriodKind kind, int reviewDay, int closeDay, boolean autoAdvance,
            String updatedBy, LocalDateTime updatedAt) {
    }

    private static final String SCHEDULE_SELECT = "SELECT enter_cd, period_kind, review_day, close_day, auto_advance,"
            + " updated_by, updated_at FROM work_period_schedule";

    private static ScheduleRow schedule(ResultSet rs, int i) throws SQLException {
        return new ScheduleRow(rs.getString(1), WorkPeriodKind.valueOf(rs.getString(2)), rs.getInt(3), rs.getInt(4),
                "Y".equals(rs.getString(5)), rs.getString(6), time(rs.getTimestamp(7)));
    }

    public Optional<ScheduleRow> schedule(String enterCd, WorkPeriodKind kind) {
        return jdbc.query(SCHEDULE_SELECT + " WHERE enter_cd = ? AND period_kind = ?", WorkPeriodStore::schedule,
                enterCd, kind.name()).stream().findFirst();
    }

    /** 자동 진행이 켜진 일정(모든 법인, 배치용). */
    public List<ScheduleRow> autoSchedules(WorkPeriodKind kind) {
        return jdbc.query(SCHEDULE_SELECT + " WHERE period_kind = ? AND auto_advance = 'Y' ORDER BY enter_cd",
                WorkPeriodStore::schedule, kind.name());
    }

    public void saveSchedule(String enterCd, WorkPeriodKind kind, int reviewDay, int closeDay, boolean autoAdvance,
            String actor) {
        String auto = autoAdvance ? "Y" : "N";
        try {
            jdbc.update("MERGE INTO work_period_schedule t USING (SELECT ? enter_cd, ? period_kind FROM dual) s"
                    + " ON (t.enter_cd = s.enter_cd AND t.period_kind = s.period_kind)"
                    + " WHEN MATCHED THEN UPDATE SET review_day = ?, close_day = ?, auto_advance = ?, updated_by = ?,"
                    + " updated_at = SYSTIMESTAMP"
                    + " WHEN NOT MATCHED THEN INSERT (enter_cd, period_kind, review_day, close_day, auto_advance,"
                    + " updated_by) VALUES (s.enter_cd, s.period_kind, ?, ?, ?, ?)",
                    enterCd, kind.name(), reviewDay, closeDay, auto, actor, reviewDay, closeDay, auto, actor);
        } catch (DuplicateKeyException e) {
            // 동시에 다른 요청이 먼저 만들었다. 그 행을 이 값으로 바꾼다.
            jdbc.update("UPDATE work_period_schedule SET review_day = ?, close_day = ?, auto_advance = ?,"
                    + " updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND period_kind = ?",
                    reviewDay, closeDay, auto, actor, enterCd, kind.name());
        }
    }

    public void deleteSchedule(String enterCd, WorkPeriodKind kind) {
        jdbc.update("DELETE FROM work_period_schedule WHERE enter_cd = ? AND period_kind = ?", enterCd, kind.name());
    }

    private static Long nullableLong(ResultSet rs, int col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static LocalDateTime time(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
