package com.glassehr.attendance;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 근태 실적 기준 정책 DB 접근(#284, V089 attendance_record_policy·attendance_record_policy_ver).
 * 모든 SQL 에 법인(enterCd) 조건을 건다. 내용 행은 추가만 한다(변경 = 새 적용 시작일 행).
 */
@Repository
public class AttendanceRecordPolicyStore {

    private final JdbcTemplate jdbc;

    public AttendanceRecordPolicyStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 내용 행 하나. targetRule 은 저장 JSON(NULL = 모든 재직 사원).
     * end = 정책의 적용 종료(#310, 정책 단위라 같은 정책의 모든 행에 같은 값). null 이면 계속 적용.
     */
    public record VersionRow(long policyId, boolean defaultPolicy, LocalDate effectiveFrom, String name, Integer priority,
            String targetRule, String recordMode, String missingPunch, boolean lateAuto, int lateGraceMinutes,
            boolean earlyLeaveAuto, int earlyLeaveGraceMinutes, boolean mobileGps, boolean active,
            String changeReason, String createdBy, LocalDateTime createdAt, PolicyEnd end, boolean gpsOutsideAllowed,
            int gpsAccuracyLimitM, boolean aggregateOnPunch) {

        /** 타각 즉시 집계(#313, V108) 없이 — DB 기본값('N')과 같다. */
        public VersionRow(long policyId, boolean defaultPolicy, LocalDate effectiveFrom, String name, Integer priority,
                String targetRule, String recordMode, String missingPunch, boolean lateAuto, int lateGraceMinutes,
                boolean earlyLeaveAuto, int earlyLeaveGraceMinutes, boolean mobileGps, boolean active,
                String changeReason, String createdBy, LocalDateTime createdAt, PolicyEnd end, boolean gpsOutsideAllowed,
                int gpsAccuracyLimitM) {
            this(policyId, defaultPolicy, effectiveFrom, name, priority, targetRule, recordMode, missingPunch, lateAuto,
                    lateGraceMinutes, earlyLeaveAuto, earlyLeaveGraceMinutes, mobileGps, active, changeReason, createdBy,
                    createdAt, end, gpsOutsideAllowed, gpsAccuracyLimitM, false);
        }

        /** 휴대폰 GPS 세부 설정(#73, V095) 없이 — DB 기본값(반경 밖 허용, 100m)과 같다. */
        public VersionRow(long policyId, boolean defaultPolicy, LocalDate effectiveFrom, String name, Integer priority,
                String targetRule, String recordMode, String missingPunch, boolean lateAuto, int lateGraceMinutes,
                boolean earlyLeaveAuto, int earlyLeaveGraceMinutes, boolean mobileGps, boolean active,
                String changeReason, String createdBy, LocalDateTime createdAt, PolicyEnd end) {
            this(policyId, defaultPolicy, effectiveFrom, name, priority, targetRule, recordMode, missingPunch, lateAuto,
                    lateGraceMinutes, earlyLeaveAuto, earlyLeaveGraceMinutes, mobileGps, active, changeReason, createdBy,
                    createdAt, end, true, AttendanceRecordPolicyService.DEFAULT_GPS_ACCURACY_LIMIT_M);
        }
    }

    /** 정책 종료(#310, V090). effectiveTo 부터 적용 안 함. */
    public record PolicyEnd(LocalDate effectiveTo, String reason, String endedBy, LocalDateTime endedAt) {
    }

    /** 법인의 모든 정책 내용 행(정책 ID·적용 시작일 순). */
    public List<VersionRow> versions(String enterCd) {
        return jdbc.query("SELECT p.policy_id, p.default_yn, v.effective_from, v.policy_name, v.priority, v.target_rule,"
                + " v.record_mode, v.missing_punch, v.late_auto_yn, v.late_grace_minutes, v.early_leave_auto_yn,"
                + " v.early_leave_grace_minutes, v.mobile_gps_yn, v.use_yn, v.change_reason, v.created_by, v.created_at,"
                + " p.effective_to, p.end_reason, p.ended_by, p.ended_at, v.gps_outside_allowed_yn, v.gps_accuracy_limit_m,"
                + " v.aggregate_on_punch_yn"
                + " FROM attendance_record_policy p JOIN attendance_record_policy_ver v"
                + " ON v.enter_cd = p.enter_cd AND v.policy_id = p.policy_id"
                + " WHERE p.enter_cd = ? ORDER BY p.policy_id, v.effective_from",
                AttendanceRecordPolicyStore::row, enterCd);
    }

    /** 정책이 있으면 기본 정책 여부. 다른 법인 정책이면 빈 값. */
    public Optional<Boolean> isDefault(String enterCd, long policyId) {
        return jdbc.queryForList("SELECT default_yn FROM attendance_record_policy WHERE enter_cd = ? AND policy_id = ?",
                String.class, enterCd, policyId).stream().findFirst().map("Y"::equals);
    }

    /** 정책 행을 잠근다(같은 정책 변경을 줄 세운다). */
    public void lock(String enterCd, long policyId) {
        jdbc.queryForList("SELECT policy_id FROM attendance_record_policy WHERE enter_cd = ? AND policy_id = ? FOR UPDATE",
                Long.class, enterCd, policyId);
    }

    public boolean hasVersion(String enterCd, long policyId, LocalDate effectiveFrom) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM attendance_record_policy_ver WHERE enter_cd = ?"
                + " AND policy_id = ? AND effective_from = ?", Integer.class, enterCd, policyId, Date.valueOf(effectiveFrom));
        return n != null && n > 0;
    }

    /** 정책을 만든다(기본 정책은 끝나지 않은 기본 정책이 없을 때만, V090 유니크 색인). 새 정책 ID. */
    public long insertPolicy(String enterCd, boolean defaultPolicy, String by) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO attendance_record_policy (enter_cd, default_yn,"
                    + " created_by) VALUES (?, ?, ?)", new String[] {"policy_id"});
            ps.setString(1, enterCd);
            ps.setString(2, yn(defaultPolicy));
            ps.setString(3, by);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    /** 정책을 종료한다(#310). 이미 종료된 정책이면 바뀐 행 0. */
    public int end(String enterCd, long policyId, PolicyEnd end) {
        return jdbc.update("UPDATE attendance_record_policy SET effective_to = ?, end_reason = ?, ended_by = ?,"
                + " ended_at = ? WHERE enter_cd = ? AND policy_id = ? AND effective_to IS NULL",
                Date.valueOf(end.effectiveTo()), end.reason(), end.endedBy(), Timestamp.valueOf(end.endedAt()),
                enterCd, policyId);
    }

    /** 아직 적용 전인 정책을 내용 행과 함께 지운다(#310). */
    public void delete(String enterCd, long policyId) {
        jdbc.update("DELETE FROM attendance_record_policy_ver WHERE enter_cd = ? AND policy_id = ?", enterCd, policyId);
        jdbc.update("DELETE FROM attendance_record_policy WHERE enter_cd = ? AND policy_id = ?", enterCd, policyId);
    }

    /** 종료·삭제 기록(#310, 추가만). action = END / DELETE. */
    public void insertLog(String enterCd, long policyId, String action, String name, boolean defaultPolicy,
            LocalDate effectiveTo, String reason, String by, LocalDateTime at) {
        jdbc.update("INSERT INTO attendance_record_policy_log (enter_cd, policy_id, action, policy_name, default_yn,"
                + " effective_to, reason, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, policyId,
                action, name, yn(defaultPolicy), effectiveTo == null ? null : Date.valueOf(effectiveTo), reason, by,
                Timestamp.valueOf(at));
    }

    public void insertVersion(String enterCd, VersionRow v) {
        jdbc.update("INSERT INTO attendance_record_policy_ver (enter_cd, policy_id, effective_from, policy_name, priority,"
                + " target_rule, record_mode, missing_punch, late_auto_yn, late_grace_minutes, early_leave_auto_yn,"
                + " early_leave_grace_minutes, mobile_gps_yn, use_yn, change_reason, created_by, created_at,"
                + " gps_outside_allowed_yn, gps_accuracy_limit_m, aggregate_on_punch_yn)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                enterCd, v.policyId(), Date.valueOf(v.effectiveFrom()), v.name(), v.priority(), v.targetRule(),
                v.recordMode(), v.missingPunch(), yn(v.lateAuto()), v.lateGraceMinutes(), yn(v.earlyLeaveAuto()),
                v.earlyLeaveGraceMinutes(), yn(v.mobileGps()), yn(v.active()), v.changeReason(), v.createdBy(),
                Timestamp.valueOf(v.createdAt()), yn(v.gpsOutsideAllowed()), v.gpsAccuracyLimitM(),
                yn(v.aggregateOnPunch()));
    }

    private static String yn(boolean b) {
        return b ? "Y" : "N";
    }

    private static VersionRow row(ResultSet rs, int i) throws SQLException {
        int prio = rs.getInt(5);
        Integer priority = rs.wasNull() ? null : prio;
        Date to = rs.getDate(18);
        Timestamp endedAt = rs.getTimestamp(21);
        PolicyEnd end = to == null ? null : new PolicyEnd(to.toLocalDate(), rs.getString(19), rs.getString(20),
                endedAt == null ? null : endedAt.toLocalDateTime());
        return new VersionRow(rs.getLong(1), "Y".equals(rs.getString(2)), rs.getDate(3).toLocalDate(), rs.getString(4),
                priority, rs.getString(6), rs.getString(7), rs.getString(8), "Y".equals(rs.getString(9)), rs.getInt(10),
                "Y".equals(rs.getString(11)), rs.getInt(12), "Y".equals(rs.getString(13)), "Y".equals(rs.getString(14)),
                rs.getString(15), rs.getString(16), rs.getTimestamp(17).toLocalDateTime(), end,
                "Y".equals(rs.getString(22)), rs.getInt(23), "Y".equals(rs.getString(24)));
    }
}
