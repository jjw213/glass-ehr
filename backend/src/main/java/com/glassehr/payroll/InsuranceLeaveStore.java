package com.glassehr.payroll;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** 4대보험 휴직 처리 기간(V154 pay_insurance_leave, #493) 읽기·쓰기. 모든 조회에 법인 조건을 붙인다. */
@Repository
public class InsuranceLeaveStore {

    /** status: ACTIVE(적용)·PROPOSED(발령에서 제안, 담당자 확인 전)·CANCELLED(휴직 취소). endDate 포함, null 이면 계속. */
    public record Row(long leaveId, long empId, String empNo, String empName, String insurance, String leaveKind,
            LocalDate startDate, LocalDate endDate, LocalDate plannedEndDate, LocalDate reportDate, boolean reduction,
            String status, String memo, Long sourceApptId, Long endedByApptId, boolean edited,
            @com.fasterxml.jackson.annotation.JsonIgnore String preReturnStatus, LocalDate installmentRequestDate) {
        public Row(long leaveId, long empId, String empNo, String empName, String insurance, String leaveKind,
                LocalDate startDate, LocalDate endDate, LocalDate plannedEndDate, LocalDate reportDate, boolean reduction,
                String status, String memo, Long sourceApptId, Long endedByApptId, boolean edited, String preReturnStatus) {
            this(leaveId, empId, empNo, empName, insurance, leaveKind, startDate, endDate, plannedEndDate,
                    reportDate, reduction, status, memo, sourceApptId, endedByApptId, edited, preReturnStatus, null);
        }

        boolean overlaps(LocalDate from, LocalDate to) {
            return (to == null || !startDate.isAfter(to)) && (endDate == null || !endDate.isBefore(from));
        }
    }

    private static final String SELECT = "SELECT l.leave_id, l.emp_id, e.emp_no, e.emp_name, l.insurance, l.leave_kind,"
            + " l.start_date, l.end_date, l.planned_end_date, l.report_date, l.reduction_yn, l.status, l.memo,"
            + " l.source_appt_id, l.ended_by_appt_id, l.edited_yn, l.pre_return_status, l.installment_request_date FROM pay_insurance_leave l JOIN employee e"
            + " ON e.enter_cd = l.enter_cd AND e.emp_id = l.emp_id WHERE l.enter_cd = ?";

    private final JdbcTemplate jdbc;

    public InsuranceLeaveStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), day(rs, 7), day(rs, 8), day(rs, 9), day(rs, 10), "Y".equals(rs.getString(11)),
                rs.getString(12), rs.getString(13), rs.getObject(14) == null ? null : rs.getLong(14),
                rs.getObject(15) == null ? null : rs.getLong(15), "Y".equals(rs.getString(16)), rs.getString(17), day(rs, 18));
    }

    /** empId 가 null 이면 법인 전체. pendingReport 면 신고일이 비고 취소되지 않은 행만. */
    public List<Row> list(String enterCd, Long empId, boolean pendingReport) {
        StringBuilder sql = new StringBuilder(SELECT);
        List<Object> args = new java.util.ArrayList<>(List.of(enterCd));
        if (empId != null) {
            sql.append(" AND l.emp_id = ?");
            args.add(empId);
        }
        if (pendingReport) {
            sql.append("""
                     AND l.report_date IS NULL AND l.status <> 'CANCELLED'
                     AND NOT EXISTS (SELECT 1 FROM pay_insurance_report r WHERE r.enter_cd=l.enter_cd
                         AND r.emp_id=l.emp_id AND r.source_kind='LEAVE' AND r.source_id=l.leave_id
                         AND r.insurance=l.insurance AND r.report_status='EXCLUDED' AND r.report_date IS NULL)
                    """);
        }
        sql.append(" ORDER BY l.start_date, e.emp_no, l.insurance");
        return jdbc.query(sql.toString(), InsuranceLeaveStore::map, args.toArray());
    }

    public Optional<Row> find(String enterCd, long id) {
        return jdbc.query(SELECT + " AND l.leave_id = ?", InsuranceLeaveStore::map, enterCd, id).stream().findFirst();
    }

    public List<Row> bySourceAppt(String enterCd, long apptId) {
        return jdbc.query(SELECT + " AND l.source_appt_id = ?", InsuranceLeaveStore::map, enterCd, apptId);
    }

    public List<Row> byEndedAppt(String enterCd, long apptId) {
        return jdbc.query(SELECT + " AND l.ended_by_appt_id = ?", InsuranceLeaveStore::map, enterCd, apptId);
    }

    public long insert(String enterCd, Row r, String actor) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO pay_insurance_leave (enter_cd, emp_id, insurance,"
                    + " leave_kind, start_date, end_date, planned_end_date, report_date, reduction_yn, status, memo,"
                    + " source_appt_id, ended_by_appt_id, edited_yn, pre_return_status, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"leave_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, r.empId());
            ps.setString(3, r.insurance());
            ps.setString(4, r.leaveKind());
            ps.setDate(5, Date.valueOf(r.startDate()));
            ps.setDate(6, sqlDay(r.endDate()));
            ps.setDate(7, sqlDay(r.plannedEndDate()));
            ps.setDate(8, sqlDay(r.reportDate()));
            ps.setString(9, r.reduction() ? "Y" : "N");
            ps.setString(10, r.status());
            ps.setString(11, r.memo());
            setLong(ps, 12, r.sourceApptId());
            setLong(ps, 13, r.endedByApptId());
            ps.setString(14, r.edited() ? "Y" : "N");
            ps.setString(15, r.preReturnStatus());
            ps.setString(16, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public int update(String enterCd, Row r, String actor) {
        return jdbc.update("UPDATE pay_insurance_leave SET insurance = ?, leave_kind = ?, start_date = ?, end_date = ?,"
                + " planned_end_date = ?, report_date = ?, reduction_yn = ?, status = ?, memo = ?, ended_by_appt_id = ?,"
                + " edited_yn = ?, pre_return_status = ?, updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND leave_id = ?",
                r.insurance(), r.leaveKind(), Date.valueOf(r.startDate()), sqlDay(r.endDate()),
                sqlDay(r.plannedEndDate()), sqlDay(r.reportDate()), r.reduction() ? "Y" : "N", r.status(), r.memo(),
                r.endedByApptId(), r.edited() ? "Y" : "N", r.preReturnStatus(), actor, enterCd, r.leaveId());
    }

    void requestDate(String enterCd, long id, LocalDate date) {
        jdbc.update("UPDATE pay_insurance_leave SET installment_request_date=? WHERE enter_cd=? AND leave_id=?",
                sqlDay(date), enterCd, id);
    }

    public int delete(String enterCd, long id) {
        return jdbc.update("DELETE FROM pay_insurance_leave WHERE enter_cd = ? AND leave_id = ?", enterCd, id);
    }

    private static LocalDate day(ResultSet rs, int i) throws SQLException {
        Date d = rs.getDate(i);
        return d == null ? null : d.toLocalDate();
    }

    private static Date sqlDay(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static void setLong(PreparedStatement ps, int i, Long v) throws SQLException {
        if (v == null) {
            ps.setNull(i, Types.NUMERIC);
        } else {
            ps.setLong(i, v);
        }
    }
}
