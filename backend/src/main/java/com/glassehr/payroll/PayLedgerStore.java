package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentService;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 급여대장 확정본(V149 pay_ledger_confirm·pay_ledger_emp·pay_ledger_line)과 대장에 필요한 이름 조회(#420).
 * 확정본은 넣기와 읽기만 있다 — 고치거나 지우는 메서드를 두지 않는다(설계 8.3 "확정 뒤 행은 고치지 않는다").
 * 모든 조회에 법인 조건을 붙인다.
 */
@Repository
public class PayLedgerStore {

    private final JdbcTemplate jdbc;
    private final AppointmentService appointments;
    private final PaySalaryTableStore salaryTables;

    public PayLedgerStore(JdbcTemplate jdbc, AppointmentService appointments, PaySalaryTableStore salaryTables) {
        this.salaryTables = salaryTables;
        this.appointments = appointments;
        this.jdbc = jdbc;
    }

    /** 확정본 머리. */
    public record Head(long runId, int confirmNo, String payMonth, String runKind, String runName, LocalDate payDate,
            long calcVersion, int empCount, long grossTotal, long deductionTotal, long netTotal, long employerTotal,
            String confirmedBy, LocalDateTime confirmedAt) {
    }

    /** 사원 한 명(확정 때 이름·부서·사업장·업무를 복사). 근로일수·시간은 근태 확정본이 없으면 null. */
    public record Emp(long empId, String empNo, String empName, LocalDate birthDate, LocalDate hireDate,
            LocalDate retireDate, String siteCode, String siteName, Long deptId, String deptName, String jobDesc,
            Integer workDays, Long workMinutes, Long overtimeMin, Long nightMin, Long holidayMin, long gross,
            long taxable, long nontax, long deductionTotal, long net, long employerAmount) {
    }

    /** 항목 한 줄. kind = PAY·DEDUCT·EMPLOYER. */
    public record Line(long empId, String kind, String itemCode, String itemName, long amount, Long quantity,
            String basis, Long nontax) {
        public Line(long empId, String kind, String itemCode, String itemName, long amount, Long quantity, String basis) {
            this(empId, kind, itemCode, itemName, amount, quantity, basis, null);
        }
    }

    /** 근태 월 마감 확정본의 사원별 일수·분(시행령 제27조 제1항 제6호~제8호 원자료). */
    public record Work(Integer workDays, Long workMinutes, Long overtimeMin, Long nightMin, Long holidayMin) {
    }

    // ---- 확정본 쓰기(넣기만) ----

    public int nextConfirmNo(String enterCd, long runId) {
        Integer n = jdbc.queryForObject("SELECT NVL(MAX(confirm_no), 0) + 1 FROM pay_ledger_confirm"
                + " WHERE enter_cd = ? AND run_id = ?", Integer.class, enterCd, runId);
        return n == null ? 1 : n;
    }

    public void insert(String enterCd, Head h, List<Emp> emps, List<Line> lines) {
        jdbc.update("INSERT INTO pay_ledger_confirm (enter_cd, run_id, confirm_no, pay_month, run_kind, run_name,"
                + " pay_date, calc_version, emp_count, gross_total, deduction_total, net_total, employer_total,"
                + " confirmed_by, ext_batch_id, ext_diff_count) SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
                + " ext_batch_id, ext_diff_count FROM pay_run WHERE enter_cd=? AND run_id=?", enterCd, h.runId(),
                h.confirmNo(), h.payMonth(), h.runKind(), h.runName(), Date.valueOf(h.payDate()), h.calcVersion(),
                h.empCount(), h.grossTotal(), h.deductionTotal(), h.netTotal(), h.employerTotal(), h.confirmedBy(), enterCd, h.runId());
        LocalDate monthEnd = YearMonth.parse(h.payMonth(), PayRunStore.YYYYMM).atEndOfMonth();
        var assignments = appointments.assignmentsOn(enterCd, monthEnd);
        Map<String, String> gradeNames = new HashMap<>();
        salaryTables.grades(enterCd).forEach(g -> gradeNames.put(g.code(), g.name()));
        Map<Long, String> historicalNames = null;
        int processed = 0;
        PayRunJobs.progress(0, emps.size());
        for (Emp e : emps) {
            var assignment = assignments.get(e.empId());
            String grade = assignment == null ? null : assignment.jobGradeCode();
            Long deptId = assignment == null ? null : assignment.deptId();
            // live에서 이미 귀속월 말일 이름을 읽었다. 전보 등으로 부서가 다를 때만 이력을 다시 조회한다.
            String deptName = null;
            if (Objects.equals(deptId, e.deptId())) {
                deptName = e.deptName();
            } else if (deptId != null) {
                if (historicalNames == null) historicalNames = deptNames(enterCd, monthEnd);
                deptName = historicalNames.get(deptId);
            }
            jdbc.update("INSERT INTO pay_ledger_emp (enter_cd, run_id, confirm_no, emp_id, emp_no, emp_name,"
                    + " birth_date, hire_date, retire_date, site_code, site_name, dept_id, dept_name, job_desc,"
                    + " work_days, work_minutes, overtime_min, night_min, holiday_min, gross, taxable, nontax,"
                    + " deduction_total, net, employer_amount, job_grade_code, job_grade_name)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    enterCd, h.runId(), h.confirmNo(), e.empId(), e.empNo(), e.empName(), date(e.birthDate()),
                    date(e.hireDate()), date(e.retireDate()), e.siteCode(), cut(e.siteName(), 100), deptId,
                    cut(deptName, 200), cut(e.jobDesc(), 500), e.workDays(), e.workMinutes(), e.overtimeMin(),
                    e.nightMin(), e.holidayMin(), e.gross(), e.taxable(), e.nontax(), e.deductionTotal(), e.net(),
                    e.employerAmount(), grade, gradeNames.get(grade));
            PayRunJobs.progress(++processed, emps.size());
        }
        jdbc.update("""
                UPDATE pay_ledger_emp e SET unpaid_leave_yn = 'Y'
                 WHERE e.enter_cd = ? AND e.run_id = ? AND e.confirm_no = ? AND e.gross = 0
                   AND EXISTS (SELECT 1 FROM pay_result_warning w WHERE w.enter_cd = e.enter_cd
                       AND w.run_id = e.run_id AND w.emp_id = e.emp_id AND w.warn_code = 'UNPAID_LEAVE_MONTH')
                """, enterCd, h.runId(), h.confirmNo());
        // 재계산·신청 변경 뒤에도 각 확정본의 신고 금액을 그대로 재현한다.
        jdbc.update("""
                MERGE INTO pay_ledger_emp e
                USING (SELECT enter_cd, run_id, emp_id, report_taxable, report_nontax FROM pay_result
                        WHERE enter_cd = ? AND run_id = ? AND report_taxable IS NOT NULL) p
                   ON (e.enter_cd = p.enter_cd AND e.run_id = p.run_id AND e.emp_id = p.emp_id AND e.confirm_no = ?)
                WHEN MATCHED THEN UPDATE SET e.report_taxable = p.report_taxable, e.report_nontax = p.report_nontax
                """, enterCd, h.runId(), h.confirmNo());
        Map<Long, Integer> seq = new HashMap<>();
        for (Line l : lines) {
            int s = seq.merge(l.empId(), 1, Integer::sum) - 1;
            jdbc.update("INSERT INTO pay_ledger_line (enter_cd, run_id, confirm_no, emp_id, seq, line_kind, item_code,"
                    + " item_name, amount, quantity, basis_text, nontax_amount) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd,
                    h.runId(), h.confirmNo(), l.empId(), s, l.kind(), l.itemCode(), cut(l.itemName(), 100),
                    l.amount(), l.quantity(), cut(l.basis(), 1000), l.nontax());
        }
    }

    // ---- 확정본 읽기 ----

    /** 그 차수의 마지막 확정본 머리(없으면 빈 값). */
    public Optional<Head> latest(String enterCd, long runId) {
        return jdbc.query("SELECT run_id, confirm_no, pay_month, run_kind, run_name, pay_date, calc_version, emp_count,"
                + " gross_total, deduction_total, net_total, employer_total, confirmed_by, confirmed_at"
                + " FROM pay_ledger_confirm WHERE enter_cd = ? AND run_id = ? ORDER BY confirm_no DESC",
                PayLedgerStore::head, enterCd, runId).stream().findFirst();
    }

    public boolean exists(String enterCd, long runId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_ledger_confirm WHERE enter_cd = ? AND run_id = ?",
                Integer.class, enterCd, runId);
        return n != null && n > 0;
    }

    public List<Emp> emps(String enterCd, long runId, int confirmNo) {
        return jdbc.query("SELECT emp_id, emp_no, emp_name, birth_date, hire_date, retire_date, site_code, site_name,"
                + " dept_id, dept_name, job_desc, work_days, work_minutes, overtime_min, night_min, holiday_min, gross,"
                + " taxable, nontax, deduction_total, net, employer_amount FROM pay_ledger_emp"
                + " WHERE enter_cd = ? AND run_id = ? AND confirm_no = ? ORDER BY emp_no",
                (rs, n) -> new Emp(rs.getLong(1), rs.getString(2), rs.getString(3), local(rs, 4), local(rs, 5),
                        local(rs, 6), rs.getString(7), rs.getString(8), longOrNull(rs, 9), rs.getString(10),
                        rs.getString(11), rs.getObject(12) == null ? null : rs.getInt(12), longOrNull(rs, 13),
                        longOrNull(rs, 14), longOrNull(rs, 15), longOrNull(rs, 16), rs.getLong(17), rs.getLong(18),
                        rs.getLong(19), rs.getLong(20), rs.getLong(21), rs.getLong(22)),
                enterCd, runId, confirmNo);
    }

    public List<Line> lines(String enterCd, long runId, int confirmNo) {
        return jdbc.query("SELECT emp_id, line_kind, item_code, item_name, amount, quantity, basis_text, nontax_amount"
                + " FROM pay_ledger_line WHERE enter_cd = ? AND run_id = ? AND confirm_no = ? ORDER BY emp_id, seq",
                (rs, n) -> new Line(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                        longOrNull(rs, 6), rs.getString(7), longOrNull(rs, 8)), enterCd, runId, confirmNo);
    }

    /**
     * 비교 기준: 이 차수보다 앞 귀속월의 확정·지급된 정기 차수 가운데 가장 늦은 것(확정본이 있는 것만).
     */
    public Optional<Long> previousRegular(String enterCd, String payMonth) {
        return jdbc.queryForList("SELECT r.run_id FROM pay_run r WHERE r.enter_cd = ? AND r.run_kind = 'REGULAR'"
                + " AND r.pay_month < ? AND r.stage IN ('CONFIRMED', 'PAID') AND EXISTS (SELECT 1 FROM"
                + " pay_ledger_confirm c WHERE c.enter_cd = r.enter_cd AND c.run_id = r.run_id)"
                + " ORDER BY r.pay_month DESC", Long.class, enterCd, payMonth).stream().findFirst();
    }

    public record Choice(long runId, String payMonth, int runSeq, String runName) {}

    public List<Choice> choices(String enterCd, long runId) {
        return jdbc.query("""
                SELECT r.run_id, r.pay_month, r.run_seq, r.run_name FROM pay_run r
                WHERE r.enter_cd = ? AND r.run_id <> ? AND r.stage IN ('CONFIRMED', 'PAID')
                  AND EXISTS (SELECT 1 FROM pay_ledger_confirm c WHERE c.enter_cd = r.enter_cd AND c.run_id = r.run_id)
                ORDER BY r.pay_month DESC, r.run_seq DESC
                """, (rs, n) -> new Choice(rs.getLong(1), rs.getString(2), rs.getInt(3), rs.getString(4)), enterCd, runId);
    }

    // ---- 대장에 쓸 이름·근태 (읽기만) ----

    /**
     * 부서 이름은 이력 테이블(V008 org_dept_hist)에만 있다(#492). 기준일에 유효한 이력의 이름,
     * 그날 유효한 이력이 없으면(기준일 전 폐지·이후 신설) 가장 최근 이력의 이름을 쓴다.
     */
    public Map<Long, String> deptNames(String enterCd, LocalDate asOf) {
        Map<Long, String> out = new HashMap<>();
        Date day = Date.valueOf(asOf);
        jdbc.query("SELECT dept_id, dept_name FROM (SELECT h.dept_id, h.dept_name, ROW_NUMBER() OVER ("
                + "PARTITION BY h.dept_id ORDER BY CASE WHEN h.valid_from <= ? AND (h.valid_to IS NULL"
                + " OR ? < h.valid_to) THEN 0 ELSE 1 END, h.valid_from DESC) rn"
                + " FROM org_dept_hist h WHERE h.enter_cd = ?) WHERE rn = 1",
                rs -> {
                    out.put(rs.getLong(1), rs.getString(2));
                }, day, day, enterCd);
        return out;
    }

    public Map<String, String> siteNames(String enterCd) {
        Map<String, String> out = new HashMap<>();
        jdbc.query("SELECT site_code, site_name FROM biz_site WHERE enter_cd = ?",
                rs -> {
                    out.put(rs.getString(1), rs.getString(2));
                }, enterCd);
        return out;
    }

    /**
     * 그 귀속월 근태 월 마감의 마지막 확정본(가장 큰 close_seq). 근태를 쓰지 않거나 마감 전이면 빈 지도.
     * 근로시간수는 인정 근로시간(recognized_minutes), 휴일 시간은 8시간 이내·초과를 더한다.
     */
    public Map<Long, Work> work(String enterCd, String payMonth) {
        Map<Long, Work> out = new HashMap<>();
        jdbc.query("SELECT emp_id, worked_days, recognized_minutes, overtime_minutes, night_minutes,"
                + " holiday_minutes + holiday_excess_minutes FROM attendance_month_close_emp"
                + " WHERE enter_cd = ? AND period_month = ? AND close_seq = (SELECT MAX(close_seq)"
                + " FROM attendance_month_close WHERE enter_cd = ? AND period_month = ?)",
                rs -> {
                    out.put(rs.getLong(1), new Work(rs.getInt(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                            rs.getLong(6)));
                }, enterCd, payMonth, enterCd, payMonth);
        return out;
    }

    private static Head head(ResultSet rs, int n) throws SQLException {
        return new Head(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getDate(6).toLocalDate(), rs.getLong(7), rs.getInt(8), rs.getLong(9), rs.getLong(10),
                rs.getLong(11), rs.getLong(12), rs.getString(13), rs.getTimestamp(14).toLocalDateTime());
    }

    private static LocalDate local(ResultSet rs, int i) throws SQLException {
        Date d = rs.getDate(i);
        return d == null ? null : d.toLocalDate();
    }

    private static Long longOrNull(ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        return rs.wasNull() ? null : v;
    }

    private static Date date(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
