package com.glassehr.payroll;

import java.sql.Date;
import java.time.YearMonth;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 공단 고지 금액(pay_insurance_notice, V147). 귀속월은 그 달 1일로 저장한다. */
@Repository
public class InsuranceNoticeStore {

    public record Notice(long noticeId, long empId, String empNo, String empName, String insurance, long employeeAmount,
            long employerAmount) {
    }

    /** 보험별 합계(귀속월 요약). */
    public record Total(String insurance, int count, long employeeAmount, long employerAmount) {
    }

    private final JdbcTemplate jdbc;

    public InsuranceNoticeStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Date month(YearMonth m) {
        return Date.valueOf(m.atDay(1));
    }

    public List<Notice> list(String enterCd, YearMonth m) {
        return jdbc.query("SELECT n.notice_id, n.emp_id, e.emp_no, e.emp_name, n.insurance, n.employee_amount, n.employer_amount"
                + " FROM pay_insurance_notice n JOIN employee e ON e.enter_cd = n.enter_cd AND e.emp_id = n.emp_id"
                + " WHERE n.enter_cd = ? AND n.pay_month = ? ORDER BY e.emp_no, n.insurance",
                (rs, i) -> new Notice(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getLong(6), rs.getLong(7)), enterCd, month(m));
    }

    public List<Total> totals(String enterCd, YearMonth m) {
        return jdbc.query("SELECT insurance, COUNT(*), SUM(employee_amount), SUM(employer_amount) FROM pay_insurance_notice"
                + " WHERE enter_cd = ? AND pay_month = ? GROUP BY insurance ORDER BY insurance",
                (rs, i) -> new Total(rs.getString(1), rs.getInt(2), rs.getLong(3), rs.getLong(4)), enterCd, month(m));
    }

    /** 급여 계산용: 사원 → 보험 → [근로자, 사업주, (있는 경우) 고지포함정산액]. */
    public Map<Long, Map<String, long[]>> byEmployee(String enterCd, YearMonth m) {
        Map<Long, Map<String, long[]>> out = new HashMap<>();
        jdbc.query("SELECT emp_id, insurance, employee_amount, employer_amount, included_settle FROM pay_insurance_notice"
                + " WHERE enter_cd = ? AND pay_month = ?", rs -> {
                    out.computeIfAbsent(rs.getLong(1), k -> new HashMap<>())
                            .put(rs.getString(2), rs.getLong(5) == 0 ? new long[] {rs.getLong(3), rs.getLong(4)}
                                    : new long[] {rs.getLong(3), rs.getLong(4), rs.getLong(5)});
                }, enterCd, month(m));
        return out;
    }

    public Optional<Long> find(String enterCd, YearMonth m, long empId, String insurance) {
        return jdbc.queryForList("SELECT notice_id FROM pay_insurance_notice WHERE enter_cd = ? AND pay_month = ?"
                + " AND emp_id = ? AND insurance = ?", Long.class, enterCd, month(m), empId, insurance).stream().findFirst();
    }

    /** 같은 귀속월·사원·보험이 있으면 새 값으로 바꾸고, 없으면 넣는다. 행 번호를 돌려준다. */
    public long upsert(String enterCd, YearMonth m, long empId, String insurance, long employee, long employer, String actor) {
        return upsert(enterCd, m, empId, insurance, employee, employer, 0, actor);
    }

    long upsert(String enterCd, YearMonth m, long empId, String insurance, long employee, long employer,
            long included, String actor) {
        Optional<Long> cur = find(enterCd, m, empId, insurance);
        if (cur.isPresent()) {
            jdbc.update("UPDATE pay_insurance_notice SET employee_amount = ?, employer_amount = ?, included_settle = ?, updated_by = ?,"
                    + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND notice_id = ?", employee, employer, included, actor, enterCd,
                    cur.get());
            return cur.get();
        }
        jdbc.update("INSERT INTO pay_insurance_notice (enter_cd, pay_month, emp_id, insurance, employee_amount,"
                + " employer_amount, included_settle, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", enterCd, month(m), empId, insurance, employee,
                employer, included, actor);
        return find(enterCd, m, empId, insurance).orElseThrow();
    }

    public int delete(String enterCd, long noticeId) {
        return jdbc.update("DELETE FROM pay_insurance_notice WHERE enter_cd = ? AND notice_id = ?", enterCd, noticeId);
    }

    public int deleteMonth(String enterCd, YearMonth m) {
        return jdbc.update("DELETE FROM pay_insurance_notice WHERE enter_cd = ? AND pay_month = ?", enterCd, month(m));
    }
}
