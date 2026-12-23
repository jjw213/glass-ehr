package com.glassehr.attendance;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 외부 근태 가져오기(#356, V113) 저장소. 모든 쿼리는 법인 조건을 건다.
 * 출퇴근 원시 기록(attendance_punch)은 웹·휴대폰 기록을 지우지 않는다 — 여기서 지우는 것은 source = 'IMPORT' 행뿐이다.
 */
@Repository
public class ExternalAttendanceStore {

    private final JdbcTemplate jdbc;

    public ExternalAttendanceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record EmpMap(String extEmpNo, long empId, String empNo, String name, String updatedBy,
            LocalDateTime updatedAt) {
    }

    public record CodeMap(String kind, String extValue, String targetValue, String updatedBy, LocalDateTime updatedAt) {
    }

    /** 대조용 값(외부 시스템이 계산한 분, 없으면 null). */
    public record ReconRow(int rowNo, long empId, LocalDate workDate, String workType, Integer contractMinutes,
            Integer basicMinutes, Integer overtimeMinutes, Integer nightMinutes, Integer holidayMinutes) {
    }

    public record EmpDate(long empId, LocalDate date) {
    }

    // ---------------------------------------------------------------- 사원 매핑

    public List<EmpMap> empMaps(String enterCd) {
        return jdbc.query("SELECT m.ext_emp_no, m.emp_id, e.emp_no, e.emp_name, m.updated_by, m.updated_at"
                + " FROM att_import_emp_map m JOIN employee e ON e.enter_cd = m.enter_cd AND e.emp_id = m.emp_id"
                + " WHERE m.enter_cd = ? ORDER BY m.ext_emp_no", (rs, i) -> new EmpMap(rs.getString(1),
                        rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getTimestamp(6).toLocalDateTime()), enterCd);
    }

    public Optional<Long> mappedEmp(String enterCd, String extEmpNo) {
        return jdbc.queryForList("SELECT emp_id FROM att_import_emp_map WHERE enter_cd = ? AND ext_emp_no = ?",
                Long.class, enterCd, extEmpNo).stream().findFirst();
    }

    public void saveEmpMap(String enterCd, String extEmpNo, long empId, String actor, LocalDateTime now) {
        int n = jdbc.update("UPDATE att_import_emp_map SET emp_id = ?, updated_by = ?, updated_at = ?"
                + " WHERE enter_cd = ? AND ext_emp_no = ?", empId, actor, Timestamp.valueOf(now), enterCd, extEmpNo);
        if (n == 0) {
            jdbc.update("INSERT INTO att_import_emp_map (enter_cd, ext_emp_no, emp_id, updated_by, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?)", enterCd, extEmpNo, empId, actor, Timestamp.valueOf(now));
        }
    }

    public int deleteEmpMap(String enterCd, String extEmpNo) {
        return jdbc.update("DELETE FROM att_import_emp_map WHERE enter_cd = ? AND ext_emp_no = ?", enterCd, extEmpNo);
    }

    // ---------------------------------------------------------------- 코드 매핑

    public List<CodeMap> codeMaps(String enterCd) {
        return jdbc.query("SELECT map_kind, ext_value, target_value, updated_by, updated_at FROM att_import_code_map"
                + " WHERE enter_cd = ? ORDER BY map_kind, ext_value", (rs, i) -> new CodeMap(rs.getString(1),
                        rs.getString(2), rs.getString(3), rs.getString(4), rs.getTimestamp(5).toLocalDateTime()),
                enterCd);
    }

    public void saveCodeMap(String enterCd, String kind, String extValue, String targetValue, String actor,
            LocalDateTime now) {
        int n = jdbc.update("UPDATE att_import_code_map SET target_value = ?, updated_by = ?, updated_at = ?"
                + " WHERE enter_cd = ? AND map_kind = ? AND ext_value = ?", targetValue, actor, Timestamp.valueOf(now),
                enterCd, kind, extValue);
        if (n == 0) {
            jdbc.update("INSERT INTO att_import_code_map (enter_cd, map_kind, ext_value, target_value, updated_by,"
                    + " updated_at) VALUES (?, ?, ?, ?, ?, ?)", enterCd, kind, extValue, targetValue, actor,
                    Timestamp.valueOf(now));
        }
    }

    public int deleteCodeMap(String enterCd, String kind, String extValue) {
        return jdbc.update("DELETE FROM att_import_code_map WHERE enter_cd = ? AND map_kind = ? AND ext_value = ?",
                enterCd, kind, extValue);
    }

    public boolean commonCodeExists(String enterCd, String group, String code) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM common_code WHERE enter_cd = ? AND group_code = ?"
                + " AND code = ?", Integer.class, enterCd, group, code);
        return n != null && n > 0;
    }

    // ---------------------------------------------------------------- 출퇴근(IMPORT)

    /** 그 사원·날짜에 웹·휴대폰으로 직접 찍은 기록(IMPORT 아닌 것)이 있는지. */
    public boolean hasDirectPunch(String enterCd, long empId, LocalDate date) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM attendance_punch WHERE enter_cd = ? AND emp_id = ?"
                + " AND work_date = ? AND source <> 'IMPORT'", Integer.class, enterCd, empId, Date.valueOf(date));
        return n != null && n > 0;
    }

    /** 그 사원·날짜의 이전 가져오기 기록을 지운다(다시 가져올 때). 지운 행 수. */
    public int deleteImported(String enterCd, long empId, LocalDate importDate) {
        return jdbc.update("DELETE FROM attendance_punch WHERE enter_cd = ? AND emp_id = ? AND source = 'IMPORT'"
                + " AND import_date = ?", enterCd, empId, Date.valueOf(importDate));
    }

    /** 다시 가져오면 지워질 그 사원·날짜의 기존 가져오기 기록의 근무일(자정 넘긴 퇴근 포함) 달. */
    public List<java.time.YearMonth> importedMonths(String enterCd, long empId, LocalDate importDate) {
        return jdbc.query("SELECT DISTINCT TRUNC(work_date, 'MM') FROM attendance_punch WHERE enter_cd = ?"
                + " AND emp_id = ? AND source = 'IMPORT' AND import_date = ?", (rs, i) -> java.time.YearMonth.from(
                        rs.getDate(1).toLocalDate()), enterCd, empId, Date.valueOf(importDate));
    }

    /** 가져온 출퇴근 한 건. work_date 는 punched_at 의 날짜(V021 ck_punch_work_date_same). */
    public long insertImported(String enterCd, long empId, AttendancePunch.Type type, LocalDateTime punchedAt,
            LocalDate importDate, String actor, LocalDateTime now) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO attendance_punch (enter_cd, emp_id, punch_type,"
                    + " punched_at, work_date, source, created_by, created_at, import_date)"
                    + " VALUES (?, ?, ?, ?, ?, 'IMPORT', ?, ?, ?)", new String[] {"punch_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, empId);
            ps.setString(3, type.name());
            ps.setTimestamp(4, Timestamp.valueOf(punchedAt));
            ps.setDate(5, Date.valueOf(punchedAt.toLocalDate()));
            ps.setString(6, actor);
            ps.setTimestamp(7, Timestamp.valueOf(now));
            ps.setDate(8, Date.valueOf(importDate));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    /** 이번 확정 트랜잭션이 넣은(아직 묶음이 없는) 가져온 기록에 묶음 번호를 잇는다. */
    public int linkBatch(String enterCd, long batchId) {
        return jdbc.update("UPDATE attendance_punch SET import_batch_id = ? WHERE enter_cd = ? AND source = 'IMPORT'"
                + " AND import_batch_id IS NULL", batchId, enterCd);
    }

    /** 묶음이 넣고 아직 남아 있는 가져온 기록의 사원·날짜. */
    public List<EmpDate> batchDates(String enterCd, long batchId) {
        return jdbc.query("SELECT DISTINCT emp_id, import_date FROM attendance_punch WHERE enter_cd = ?"
                + " AND import_batch_id = ? AND source = 'IMPORT'", (rs, i) -> new EmpDate(rs.getLong(1),
                        rs.getDate(2).toLocalDate()), enterCd, batchId);
    }

    /** 묶음이 넣고 아직 남아 있는 가져온 기록의 근무일(자정 넘긴 퇴근 포함) 달. */
    public List<java.time.YearMonth> batchMonths(String enterCd, long batchId) {
        return jdbc.query("SELECT DISTINCT TRUNC(work_date, 'MM') FROM attendance_punch WHERE enter_cd = ?"
                + " AND import_batch_id = ? AND source = 'IMPORT'", (rs, i) -> java.time.YearMonth.from(
                        rs.getDate(1).toLocalDate()), enterCd, batchId);
    }

    public int deleteBatch(String enterCd, long batchId) {
        jdbc.update("DELETE FROM att_import_row WHERE enter_cd = ? AND batch_id = ?", enterCd, batchId);
        return jdbc.update("DELETE FROM attendance_punch WHERE enter_cd = ? AND import_batch_id = ?"
                + " AND source = 'IMPORT'", enterCd, batchId);
    }

    public void insertRows(String enterCd, long batchId, List<ReconRow> rows) {
        List<Object[]> args = new ArrayList<>();
        for (ReconRow r : rows) {
            args.add(new Object[] {enterCd, batchId, r.rowNo(), r.empId(), Date.valueOf(r.workDate()), r.workType(),
                r.contractMinutes(), r.basicMinutes(), r.overtimeMinutes(), r.nightMinutes(), r.holidayMinutes()});
        }
        jdbc.batchUpdate("INSERT INTO att_import_row (enter_cd, batch_id, row_no, emp_id, work_date, work_type,"
                + " contract_minutes, basic_minutes, overtime_minutes, night_minutes, holiday_minutes)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", args);
    }
}
