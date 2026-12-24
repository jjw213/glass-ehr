package com.glassehr.attendance;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    /** 묶음이 넣은 사원·날짜(남은 가져온 출퇴근 + 묶음의 행. 휴가·결근·간주 날은 출퇴근이 없다, #357). */
    public List<EmpDate> batchDates(String enterCd, long batchId) {
        return jdbc.query("SELECT emp_id, import_date FROM attendance_punch WHERE enter_cd = ?"
                + " AND import_batch_id = ? AND source = 'IMPORT'"
                + " UNION SELECT emp_id, work_date FROM att_import_row WHERE enter_cd = ? AND batch_id = ?",
                (rs, i) -> new EmpDate(rs.getLong(1), rs.getDate(2).toLocalDate()), enterCd, batchId, enterCd,
                batchId);
    }

    /** 묶음이 넣은 근무일(자정 넘긴 퇴근 포함)의 달. */
    public List<java.time.YearMonth> batchMonths(String enterCd, long batchId) {
        return jdbc.query("SELECT TRUNC(work_date, 'MM') FROM attendance_punch WHERE enter_cd = ?"
                + " AND import_batch_id = ? AND source = 'IMPORT'"
                + " UNION SELECT TRUNC(work_date, 'MM') FROM att_import_row WHERE enter_cd = ? AND batch_id = ?",
                (rs, i) -> java.time.YearMonth.from(rs.getDate(1).toLocalDate()), enterCd, batchId, enterCd,
                batchId);
    }

    /**
     * 묶음 되돌리기: 가져온 출퇴근·행·근태 구분 사용·가져온 날 속성은 지우고, 가져온 승인 결근·연장 신청은 취소(CANCELED)로
     * 바꾼다(신청 이력은 남긴다). 가져온 휴가는 원장 사용 취소가 필요해 {@link ExternalAttendanceRecords}가 되돌린다.
     */
    public int deleteBatch(String enterCd, long batchId) {
        jdbc.update("DELETE FROM att_import_row WHERE enter_cd = ? AND batch_id = ?", enterCd, batchId);
        jdbc.update("DELETE FROM attendance_type_use WHERE enter_cd = ? AND import_batch_id = ?", enterCd, batchId);
        jdbc.update("DELETE FROM att_import_day WHERE enter_cd = ? AND batch_id = ?", enterCd, batchId);
        jdbc.update("UPDATE attendance_exception_request SET status = 'CANCELED' WHERE enter_cd = ?"
                + " AND import_batch_id = ? AND status = 'APPROVED'", enterCd, batchId);
        jdbc.update("UPDATE overtime_request SET status = 'CANCELED' WHERE enter_cd = ? AND import_batch_id = ?"
                + " AND status = 'APPROVED'", enterCd, batchId);
        return jdbc.update("DELETE FROM attendance_punch WHERE enter_cd = ? AND import_batch_id = ?"
                + " AND source = 'IMPORT'", enterCd, batchId);
    }

    // ---------------------------------------------------------------- 가져오기 2(#357, V119)

    /** 근태 구분 코드의 사용 단위(attendance_type_detail). 사용 중인 근태 구분 코드가 아니면 비어 있다. */
    public record TypeUnits(boolean day, boolean halfDay, boolean hour) {
    }

    public Optional<TypeUnits> attendanceTypeUnits(String enterCd, String code) {
        return jdbc.query("SELECT d.unit_day_yn, d.unit_half_day_yn, d.unit_hour_yn FROM attendance_type_detail d"
                + " JOIN common_code c ON c.enter_cd = d.enter_cd AND c.group_code = 'ATTENDANCE_TYPE'"
                + " AND c.code = d.code WHERE d.enter_cd = ? AND d.code = ? AND c.use_yn = 'Y'",
                (rs, i) -> new TypeUnits("Y".equals(rs.getString(1)), "Y".equals(rs.getString(2)),
                        "Y".equals(rs.getString(3))), enterCd, code).stream().findFirst();
    }

    /**
     * 같은 사원·날짜를 다시 가져올 때 이전 가져오기가 넣은 결근·연장 승인은 취소하고, 근태 구분 사용·가져온 날 속성은
     * 지운다(직접 신청한 건은 건드리지 않는다).
     */
    public void clearImportedDay(String enterCd, long empId, LocalDate date) {
        Date d = Date.valueOf(date);
        jdbc.update("UPDATE attendance_exception_request SET status = 'CANCELED' WHERE enter_cd = ? AND emp_id = ?"
                + " AND work_date = ? AND import_batch_id IS NOT NULL AND status = 'APPROVED'", enterCd, empId, d);
        jdbc.update("UPDATE overtime_request SET status = 'CANCELED' WHERE enter_cd = ? AND emp_id = ?"
                + " AND work_date = ? AND import_batch_id IS NOT NULL AND status = 'APPROVED'", enterCd, empId, d);
        jdbc.update("DELETE FROM attendance_type_use WHERE enter_cd = ? AND emp_id = ? AND work_date = ?"
                + " AND source = 'IMPORT'", enterCd, empId, d);
        jdbc.update("DELETE FROM att_import_day WHERE enter_cd = ? AND emp_id = ? AND work_date = ?", enterCd, empId,
                d);
    }

    /** 승인된 결근(근태 예외 신청 ABSENT, 결재 없이). 코드는 그 법인의 결근 처리방식 근태 구분 코드(없으면 ABSENT). */
    public void insertAbsence(String enterCd, long empId, LocalDate date, long batchId, String actor,
            LocalDateTime now) {
        String code = jdbc.queryForList("SELECT code FROM common_code WHERE enter_cd = ? AND group_code ="
                + " 'ATTENDANCE_TYPE' AND process_type = 'ABSENT' ORDER BY code", String.class, enterCd).stream()
                .findFirst().orElse("ABSENT");
        jdbc.update("INSERT INTO attendance_exception_request (enter_cd, emp_id, work_date, exception_kind,"
                + " exception_code, reason, registered_by, status, requested_at, decided_at, import_batch_id)"
                + " VALUES (?, ?, ?, 'ABSENT', ?, ?, ?, 'APPROVED', ?, ?, ?)", enterCd, empId, Date.valueOf(date),
                code, ExternalAttendanceRecords.REASON, actor, Timestamp.valueOf(now), Timestamp.valueOf(now),
                batchId);
    }

    /**
     * 승인된 연장·휴일근로 신청(결재 없이, 휴게 0분, 보상 방식은 기본 가산수당). kind = OVERTIME·HOLIDAY. workDate 는 가져온
     * 행의 근로일이다(자정 넘긴 근무일정이면 start 가 다음 날일 수 있다, V119 ck_overtime_request_range).
     */
    public void insertOvertime(String enterCd, long empId, String kind, LocalDate workDate, LocalDateTime start,
            LocalDateTime end, long batchId, LocalDateTime now) {
        long planned = java.time.Duration.between(start, end).toMinutes();
        jdbc.update("INSERT INTO overtime_request (enter_cd, emp_id, work_kind, work_date, start_at, end_at,"
                + " break_minutes, planned_minutes, reason, status, requested_at, decided_at, import_batch_id)"
                + " VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?, 'APPROVED', ?, ?, ?)", enterCd, empId, kind,
                Date.valueOf(workDate), Timestamp.valueOf(start), Timestamp.valueOf(end), planned,
                ExternalAttendanceRecords.REASON, Timestamp.valueOf(now), Timestamp.valueOf(now), batchId);
    }

    /** 근태 구분 사용 기록(source IMPORT). unit = DAY·HALF_AM·HALF_PM·HOUR(minutes 필수). */
    public void insertTypeUse(String enterCd, long empId, LocalDate date, String code, String unit, Integer minutes,
            long batchId, String actor, LocalDateTime now) {
        jdbc.update("INSERT INTO attendance_type_use (enter_cd, emp_id, work_date, attendance_type_code, use_unit,"
                + " use_minutes, source, import_batch_id, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, 'IMPORT',"
                + " ?, ?, ?)", enterCd, empId, Date.valueOf(date), code, unit, minutes, batchId, actor,
                Timestamp.valueOf(now));
    }

    /** 가져온 날 속성(간주·행의 휴게·연장 미승인 표시 생략). 사원·날짜당 한 행. */
    public void insertImportDay(String enterCd, long empId, LocalDate date, long batchId, boolean deemed,
            LocalDateTime breakStart, LocalDateTime breakEnd, boolean overtimeApproved, String actor,
            LocalDateTime now) {
        jdbc.update("DELETE FROM att_import_day WHERE enter_cd = ? AND emp_id = ? AND work_date = ?", enterCd, empId,
                Date.valueOf(date));
        jdbc.update("INSERT INTO att_import_day (enter_cd, emp_id, work_date, batch_id, deemed_yn, break_start_at,"
                + " break_end_at, overtime_approved_yn, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                enterCd, empId, Date.valueOf(date), batchId, deemed ? "Y" : "N",
                breakStart == null ? null : Timestamp.valueOf(breakStart),
                breakEnd == null ? null : Timestamp.valueOf(breakEnd), overtimeApproved ? "Y" : "N", actor,
                Timestamp.valueOf(now));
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

    // ---------------------------------------------------------------- 대조(#358)

    /** 외부 근태 묶음 상태(APPLIED/UNDONE). 다른 법인·다른 대상 묶음이면 빈 값. */
    public Optional<String> batchStatus(String enterCd, long batchId) {
        return jdbc.queryForList("SELECT status FROM import_batch WHERE enter_cd = ? AND target = ? AND batch_id = ?",
                String.class, enterCd, ExternalAttendanceImportTarget.KEY, batchId).stream().findFirst();
    }

    /** 묶음의 대조용 행(행 번호 순). */
    public List<ReconRow> reconRows(String enterCd, long batchId) {
        return jdbc.query("SELECT row_no, emp_id, work_date, work_type, contract_minutes, basic_minutes,"
                + " overtime_minutes, night_minutes, holiday_minutes FROM att_import_row"
                + " WHERE enter_cd = ? AND batch_id = ? ORDER BY row_no",
                (rs, i) -> new ReconRow(rs.getInt(1), rs.getLong(2), rs.getDate(3).toLocalDate(), rs.getString(4),
                        rs.getObject(5, Integer.class), rs.getObject(6, Integer.class),
                        rs.getObject(7, Integer.class), rs.getObject(8, Integer.class),
                        rs.getObject(9, Integer.class)), enterCd, batchId);
    }

    /** 같은 사원·날짜를 나중에 적용 중인 다른 묶음으로 다시 가져온 경우: 사원·날짜 → 가장 나중 묶음 번호. */
    public Map<EmpDate, Long> laterBatches(String enterCd, long batchId) {
        Map<EmpDate, Long> out = new HashMap<>();
        jdbc.query("SELECT r.emp_id, r.work_date, MAX(o.batch_id) FROM att_import_row r"
                + " JOIN att_import_row o ON o.enter_cd = r.enter_cd AND o.emp_id = r.emp_id"
                + " AND o.work_date = r.work_date AND o.batch_id > r.batch_id"
                + " JOIN import_batch b ON b.enter_cd = o.enter_cd AND b.batch_id = o.batch_id AND b.status = 'APPLIED'"
                + " WHERE r.enter_cd = ? AND r.batch_id = ? GROUP BY r.emp_id, r.work_date",
                rs -> {
                    out.put(new EmpDate(rs.getLong(1), rs.getDate(2).toLocalDate()), rs.getLong(3));
                }, enterCd, batchId);
        return out;
    }
}
