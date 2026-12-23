package com.glassehr.attendance;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 근무 집계 담당자 수정 기록 DB 접근(#315, V110). 추가만 한다(수정·삭제 SQL 없음). 모든 SQL 에 법인(enterCd) 조건을 건다.
 */
@Repository
public class WorkSummaryOverrideStore {

    /** Oracle IN 목록 한도(1000)보다 작게 나눠 조회한다. */
    private static final int IN_CHUNK = 500;

    private final JdbcTemplate jdbc;

    public WorkSummaryOverrideStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 한 기록. cancelled 면 valueMinutes 는 null. */
    public record Entry(long overrideId, long empId, LocalDate workDate, WorkSummaryOverrideItem item,
            Integer valueMinutes, Integer calcMinutes, boolean cancelled, String reason, String source,
            String createdBy, LocalDateTime createdAt) {
    }

    public long insert(String enterCd, long empId, LocalDate date, WorkSummaryOverrideItem item, Integer value,
            Integer calc, boolean cancelled, String reason, String source, String by) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO work_summary_override (enter_cd, emp_id,"
                    + " work_date, item, value_minutes, calc_minutes, cancel_yn, reason, source, created_by, created_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                    + " CAST(SYSTIMESTAMP AT TIME ZONE 'Asia/Seoul' AS TIMESTAMP))", new String[] {"override_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, empId);
            ps.setDate(3, Date.valueOf(date));
            ps.setString(4, item.name());
            setInt(ps, 5, value);
            setInt(ps, 6, calc);
            ps.setString(7, cancelled ? "Y" : "N");
            ps.setString(8, reason);
            ps.setString(9, source);
            ps.setString(10, by);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    /**
     * 사원들의 [from, to] 현재 상태(항목마다 가장 나중 기록) 중 취소되지 않은 것 = 유효한 수정 값.
     */
    public List<Entry> active(String enterCd, Collection<Long> empIds, LocalDate from, LocalDate to) {
        List<Entry> out = new ArrayList<>();
        List<Long> ids = List.copyOf(empIds);
        for (int i = 0; i < ids.size(); i += IN_CHUNK) {
            List<Long> chunk = ids.subList(i, Math.min(ids.size(), i + IN_CHUNK));
            String in = String.join(",", chunk.stream().map(x -> "?").toList());
            List<Object> args = new ArrayList<>();
            args.add(enterCd);
            args.add(Date.valueOf(from));
            args.add(Date.valueOf(to));
            args.addAll(chunk);
            out.addAll(jdbc.query("SELECT " + COLS + " FROM (SELECT o.*, ROW_NUMBER() OVER (PARTITION BY emp_id,"
                    + " work_date, item ORDER BY override_id DESC) rn FROM work_summary_override o"
                    + " WHERE enter_cd = ? AND work_date >= ? AND work_date <= ? AND emp_id IN (" + in + "))"
                    + " WHERE rn = 1 AND cancel_yn = 'N' ORDER BY emp_id, work_date, item",
                    WorkSummaryOverrideStore::map, args.toArray()));
        }
        return out;
    }

    /** 한 사원·근무일의 모든 기록(변경 이력), 최근 것부터. */
    public List<Entry> history(String enterCd, long empId, LocalDate date) {
        return jdbc.query("SELECT " + COLS + " FROM work_summary_override WHERE enter_cd = ? AND emp_id = ?"
                + " AND work_date = ? ORDER BY override_id DESC", WorkSummaryOverrideStore::map, enterCd, empId,
                Date.valueOf(date));
    }

    private static final String COLS = "override_id, emp_id, work_date, item, value_minutes, calc_minutes,"
            + " cancel_yn, reason, source, created_by, created_at";

    private static Entry map(ResultSet rs, int i) throws SQLException {
        return new Entry(rs.getLong(1), rs.getLong(2), rs.getDate(3).toLocalDate(),
                WorkSummaryOverrideItem.valueOf(rs.getString(4)), intOrNull(rs, 5), intOrNull(rs, 6),
                "Y".equals(rs.getString(7)), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getTimestamp(11).toLocalDateTime());
    }

    private static Integer intOrNull(ResultSet rs, int col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    private static void setInt(PreparedStatement ps, int idx, Integer v) throws SQLException {
        if (v == null) {
            ps.setNull(idx, Types.NUMERIC);
        } else {
            ps.setInt(idx, v);
        }
    }
}
