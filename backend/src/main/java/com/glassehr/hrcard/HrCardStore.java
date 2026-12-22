package com.glassehr.hrcard;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 인사기록카드 출력(#295)에 쓰는 이름 조회와 출력 기록(V106 hr_card_print_log). 출력 기록은 추가만 한다
 * (수정·삭제 메서드를 두지 않는다). 모든 조회는 법인 조건을 건다.
 */
@Repository
public class HrCardStore {

    private final JdbcTemplate jdbc;

    public HrCardStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 발령 한 줄(확정된 발령만). 이름은 발령일 기준 부서 이름과 공통코드 이름. */
    public record AppointmentRow(LocalDate effectiveDate, String typeName, String deptName, String gradeName,
            String titleName, String reason) {
    }

    /** 출력 기록 한 줄. */
    public record PrintLog(long printId, String batchId, long empId, String empNo, String empName,
            String outputKind, boolean rrnFull, String printedBy, LocalDateTime printedAt) {
    }

    /** 공통코드 그룹의 코드 → 이름. */
    public Map<String, String> codeNames(String enterCd, String group) {
        Map<String, String> names = new HashMap<>();
        jdbc.query("SELECT code, code_name FROM common_code WHERE enter_cd = ? AND group_code = ?",
                rs -> {
                    names.put(rs.getString(1), rs.getString(2));
                }, enterCd, group);
        return names;
    }

    /** 법인 이름. */
    public String enterName(String enterCd) {
        return jdbc.queryForList("SELECT enter_name FROM enter_company WHERE enter_cd = ?", String.class, enterCd)
                .stream().findFirst().orElse(enterCd);
    }

    /** 그날 부서 이름. 없으면 null. */
    public String deptName(String enterCd, Long deptId, LocalDate asOf) {
        if (deptId == null) {
            return null;
        }
        return jdbc.queryForList("SELECT dept_name FROM org_dept_hist WHERE enter_cd = ? AND dept_id = ?"
                + " AND valid_from <= ? AND (valid_to IS NULL OR ? < valid_to)"
                + " ORDER BY valid_from DESC FETCH FIRST 1 ROWS ONLY", String.class,
                enterCd, deptId, Date.valueOf(asOf), Date.valueOf(asOf)).stream().findFirst().orElse(null);
    }

    public List<AppointmentRow> appointments(String enterCd, long empId) {
        return jdbc.query("SELECT a.effective_date,"
                + " (SELECT c.code_name FROM common_code c WHERE c.enter_cd = a.enter_cd"
                + "   AND c.group_code = 'APPOINTMENT_TYPE' AND c.code = a.appt_type_code),"
                + " (SELECT h.dept_name FROM org_dept_hist h WHERE h.enter_cd = a.enter_cd AND h.dept_id = a.after_dept_id"
                + "   AND h.valid_from <= a.effective_date AND (h.valid_to IS NULL OR a.effective_date < h.valid_to)"
                + "   ORDER BY h.valid_from DESC FETCH FIRST 1 ROWS ONLY),"
                + " (SELECT g.code_name FROM common_code g WHERE g.enter_cd = a.enter_cd AND g.group_code = 'JOB_GRADE'"
                + "   AND g.code = a.after_job_grade_code),"
                + " (SELECT t.code_name FROM common_code t WHERE t.enter_cd = a.enter_cd AND t.group_code = 'JOB_TITLE'"
                + "   AND t.code = a.after_job_title_code),"
                + " a.reason"
                + " FROM hr_appointment a WHERE a.enter_cd = ? AND a.emp_id = ? AND a.confirmed_yn = 'Y'"
                + " ORDER BY a.effective_date, a.appt_id",
                (rs, i) -> new AppointmentRow(rs.getDate(1).toLocalDate(), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)),
                enterCd, empId);
    }

    /** 한 번의 출력에서 대상 사원마다 한 행. */
    public void insertLogs(String enterCd, String batchId, List<Long> empIds, String outputKind, boolean rrnFull,
            String printedBy, LocalDateTime at, String clientIp) {
        jdbc.batchUpdate("INSERT INTO hr_card_print_log (enter_cd, batch_id, emp_id, output_kind, rrn_full_yn,"
                + " printed_by, printed_at, client_ip) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                empIds, empIds.size(), (ps, empId) -> {
                    ps.setString(1, enterCd);
                    ps.setString(2, batchId);
                    ps.setLong(3, empId);
                    ps.setString(4, outputKind);
                    ps.setString(5, rrnFull ? "Y" : "N");
                    ps.setString(6, printedBy);
                    ps.setTimestamp(7, Timestamp.valueOf(at));
                    ps.setString(8, clientIp);
                });
    }

    /** 기간(from 이상, to 미만) 출력 기록. empId 가 있으면 그 사원만. 최근 것부터 limit 건. */
    public List<PrintLog> logs(String enterCd, Long empId, LocalDateTime from, LocalDateTime to, int limit) {
        String sql = "SELECT l.print_id, l.batch_id, l.emp_id, e.emp_no, e.emp_name, l.output_kind, l.rrn_full_yn,"
                + " l.printed_by, l.printed_at FROM hr_card_print_log l"
                + " JOIN employee e ON e.enter_cd = l.enter_cd AND e.emp_id = l.emp_id"
                + " WHERE l.enter_cd = ? AND l.printed_at >= ? AND l.printed_at < ?"
                + (empId == null ? "" : " AND l.emp_id = ?")
                + " ORDER BY l.printed_at DESC, l.print_id DESC FETCH FIRST " + limit + " ROWS ONLY";
        Object[] args = empId == null
                ? new Object[] {enterCd, Timestamp.valueOf(from), Timestamp.valueOf(to)}
                : new Object[] {enterCd, Timestamp.valueOf(from), Timestamp.valueOf(to), empId};
        return jdbc.query(sql, (rs, i) -> new PrintLog(rs.getLong(1), rs.getString(2), rs.getLong(3),
                rs.getString(4), rs.getString(5), rs.getString(6), "Y".equals(rs.getString(7)), rs.getString(8),
                rs.getTimestamp(9).toLocalDateTime()), args);
    }
}
