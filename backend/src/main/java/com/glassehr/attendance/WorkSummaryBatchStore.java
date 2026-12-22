package com.glassehr.attendance;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 근무 집계 자동 배치 설정·실행 기록 DB 접근(#313, V108). 모든 SQL 에 법인(enterCd) 조건을 건다.
 */
@Repository
public class WorkSummaryBatchStore {

    private final JdbcTemplate jdbc;

    public WorkSummaryBatchStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 당일 첫 출근보다 앞선 퇴근은 전날 야간근무에 귀속될 수 있다(PunchService.record). */
    boolean hasOvernightOut(String enterCd, LocalDate date) {
        return !jdbc.queryForList("""
                SELECT 1 FROM attendance_punch o
                 WHERE o.enter_cd = ? AND o.work_date = ? AND o.punch_type = 'OUT'
                   AND NOT EXISTS (
                       SELECT 1 FROM attendance_punch i
                        WHERE i.enter_cd = o.enter_cd AND i.emp_id = o.emp_id
                          AND i.work_date = o.work_date AND i.punch_type = 'IN'
                          AND i.punched_at < o.punched_at)
                   AND ROWNUM = 1
                """, Integer.class, enterCd, Date.valueOf(date)).isEmpty();
    }

    /** 저장된 설정. runTimes = 'HH:mm' 쉼표 목록. */
    public record SettingRow(boolean enabled, String runTimes, String updatedBy, LocalDateTime updatedAt) {
    }

    public record RunRow(long runId, LocalDate targetDate, String slot, LocalDateTime startedAt,
            LocalDateTime finishedAt, int targets, int processed, int failed, int skipped, String status,
            String message) {
    }

    public Optional<SettingRow> setting(String enterCd) {
        return jdbc.query("SELECT use_yn, run_times, updated_by, updated_at FROM work_summary_batch_setting"
                + " WHERE enter_cd = ?", (rs, i) -> new SettingRow("Y".equals(rs.getString(1)), rs.getString(2),
                        rs.getString(3), rs.getTimestamp(4).toLocalDateTime()), enterCd).stream().findFirst();
    }

    /** 설정을 넣거나 바꾸고 변경 기록을 남긴다(같은 트랜잭션에서 부른다). */
    public void saveSetting(String enterCd, boolean enabled, String runTimes, String by, LocalDateTime at) {
        String yn = enabled ? "Y" : "N";
        int n = jdbc.update("UPDATE work_summary_batch_setting SET use_yn = ?, run_times = ?, updated_by = ?,"
                + " updated_at = ? WHERE enter_cd = ?", yn, runTimes, by, Timestamp.valueOf(at), enterCd);
        if (n == 0) {
            jdbc.update("INSERT INTO work_summary_batch_setting (enter_cd, use_yn, run_times, updated_by, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?)", enterCd, yn, runTimes, by, Timestamp.valueOf(at));
        }
        jdbc.update("INSERT INTO work_summary_batch_setting_log (enter_cd, use_yn, run_times, changed_by, changed_at)"
                + " VALUES (?, ?, ?, ?, ?)", enterCd, yn, runTimes, by, Timestamp.valueOf(at));
    }

    /** 이 법인의 이 대상일에 이미 기록(선점)된 시각 슬롯들. */
    public List<String> claimedSlots(String enterCd, LocalDate targetDate) {
        return jdbc.queryForList("SELECT slot_time FROM work_summary_batch_run WHERE enter_cd = ? AND target_date = ?",
                String.class, enterCd, Date.valueOf(targetDate));
    }

    /**
     * 실행 기록 행을 넣어 슬롯을 선점한다. 다른 서버가 먼저 넣었으면(유일 제약) 빈 값 — 실행하지 않는다.
     */
    public Optional<Long> claim(String enterCd, LocalDate targetDate, String slot, LocalDateTime at) {
        KeyHolder key = new GeneratedKeyHolder();
        try {
            jdbc.update(con -> {
                PreparedStatement ps = con.prepareStatement("INSERT INTO work_summary_batch_run (enter_cd, target_date,"
                        + " slot_time, started_at, status) VALUES (?, ?, ?, ?, 'RUNNING')", new String[] {"run_id"});
                ps.setString(1, enterCd);
                ps.setDate(2, Date.valueOf(targetDate));
                ps.setString(3, slot);
                ps.setTimestamp(4, Timestamp.valueOf(at));
                return ps;
            }, key);
        } catch (DuplicateKeyException e) {
            return Optional.empty();
        }
        return Optional.of(key.getKey().longValue());
    }

    public void finish(String enterCd, long runId, LocalDateTime at, int targets, int processed, int failed,
            int skipped, String status, String message) {
        jdbc.update("UPDATE work_summary_batch_run SET finished_at = ?, target_count = ?, processed_count = ?,"
                + " failed_count = ?, skipped_count = ?, status = ?, message = ? WHERE enter_cd = ? AND run_id = ?",
                Timestamp.valueOf(at), targets, processed, failed, skipped, status, message, enterCd, runId);
    }

    /** 최근 실행 기록(시작 시각 역순). */
    public List<RunRow> recentRuns(String enterCd, int limit) {
        return jdbc.query("SELECT run_id, target_date, slot_time, started_at, finished_at, target_count,"
                + " processed_count, failed_count, skipped_count, status, message FROM work_summary_batch_run"
                + " WHERE enter_cd = ? ORDER BY started_at DESC, run_id DESC FETCH FIRST " + limit + " ROWS ONLY",
                (rs, i) -> {
                    Timestamp fin = rs.getTimestamp(5);
                    return new RunRow(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getString(3),
                            rs.getTimestamp(4).toLocalDateTime(), fin == null ? null : fin.toLocalDateTime(),
                            rs.getInt(6), rs.getInt(7), rs.getInt(8), rs.getInt(9), rs.getString(10),
                            rs.getString(11));
                }, enterCd);
    }
}
