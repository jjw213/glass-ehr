package com.glassehr.payroll;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 인건비 통계(#516)용 읽기 전용 조회. 확정 이후(CONFIRMED·PAID) 차수의 마지막 급여대장 확정본과 기초 데이터만 읽는다.
 * 모든 조회는 법인(enter_cd)으로 거른다.
 */
@Repository
public class PayLaborCostStore {

    /** 확정본 사원 한 줄. calcMode = INTERNAL·EXTERNAL, 부서·직급은 귀속월 당시(확정본) 값. */
    public record LedgerRow(long runId, int confirmNo, String payMonth, String calcMode, long empId, Long deptId,
            String deptName, String gradeCode, String gradeName, long gross, long deduction, long net, long employer) {
    }

    /** 차수의 마지막 확정본 머리(급여대장 합계 대사용). */
    public record Head(long runId, int confirmNo, String payMonth, String runName, int empCount, long gross,
            long deduction, long net, long employer) {
    }

    /** 기초 데이터(pay_opening_month) 한 달. 회사 부담·조직 스냅샷은 없다. */
    public record OpeningRow(long empId, String payMonth, long gross, long deduction) {
    }

    /** 사원의 현재 조직. */
    public record CurrentOrg(Long deptId, String gradeCode, String gradeName) {
    }

    /** 확정 이후 차수 + 그 차수의 마지막 확정본만. */
    private static final String LATEST_CONFIRM = """
             WHERE c.enter_cd = ? AND r.stage IN ('CONFIRMED', 'PAID') AND c.pay_month BETWEEN ? AND ?
               AND c.confirm_no = (SELECT MAX(x.confirm_no) FROM pay_ledger_confirm x
                                    WHERE x.enter_cd = c.enter_cd AND x.run_id = c.run_id)
            """;

    private final JdbcTemplate jdbc;

    public PayLaborCostStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<LedgerRow> ledgerRows(String enterCd, String fromMonth, String toMonth) {
        return jdbc.query("""
                SELECT c.run_id, c.confirm_no, c.pay_month, r.calc_mode, e.emp_id, e.dept_id, e.dept_name,
                       e.job_grade_code, e.job_grade_name, e.gross, e.deduction_total, e.net, e.employer_amount
                  FROM pay_ledger_confirm c
                  JOIN pay_run r ON r.enter_cd = c.enter_cd AND r.run_id = c.run_id
                  JOIN pay_ledger_emp e ON e.enter_cd = c.enter_cd AND e.run_id = c.run_id AND e.confirm_no = c.confirm_no
                """ + LATEST_CONFIRM + " ORDER BY c.pay_month, c.run_id, e.emp_id",
                (rs, n) -> new LedgerRow(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                        rs.getObject(6, Long.class), rs.getString(7), rs.getString(8), rs.getString(9),
                        rs.getLong(10), rs.getLong(11), rs.getLong(12), rs.getLong(13)),
                enterCd, fromMonth, toMonth);
    }

    public List<Head> heads(String enterCd, String fromMonth, String toMonth) {
        return jdbc.query("""
                SELECT c.run_id, c.confirm_no, c.pay_month, c.run_name, c.emp_count, c.gross_total,
                       c.deduction_total, c.net_total, c.employer_total
                  FROM pay_ledger_confirm c
                  JOIN pay_run r ON r.enter_cd = c.enter_cd AND r.run_id = c.run_id
                """ + LATEST_CONFIRM + " ORDER BY c.pay_month, c.run_id",
                (rs, n) -> new Head(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getInt(5),
                        rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getLong(9)),
                enterCd, fromMonth, toMonth);
    }

    /** 기초 데이터. 공제 = 소득세·지방소득세·4대보험 근로자 부담(PayYearTotalService 와 같은 항목). */
    public List<OpeningRow> openingRows(String enterCd, String fromMonth, String toMonth) {
        return jdbc.query("""
                SELECT emp_id, pay_month, taxable + nontax,
                       income_tax + local_tax + np_emp + hi_emp + ltc_emp + ei_emp
                  FROM pay_opening_month WHERE enter_cd = ? AND pay_month BETWEEN ? AND ?
                 ORDER BY pay_month, emp_id
                """, (rs, n) -> new OpeningRow(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4)),
                enterCd, fromMonth, toMonth);
    }

    /** 사원의 현재 부서·직급(인사 정보). 부서 이름은 PayLedgerStore.deptNames 로 붙인다. */
    public Map<Long, CurrentOrg> currentOrg(String enterCd) {
        Map<Long, CurrentOrg> out = new HashMap<>();
        jdbc.query("""
                SELECT m.emp_id, m.current_dept_id, m.job_grade_code, c.code_name FROM employee m
                  LEFT JOIN common_code c ON c.enter_cd = m.enter_cd AND c.group_code = 'JOB_GRADE'
                       AND c.code = m.job_grade_code
                 WHERE m.enter_cd = ?
                """, rs -> {
                    out.put(rs.getLong(1), new CurrentOrg(rs.getObject(2, Long.class), rs.getString(3),
                            rs.getString(4)));
                }, enterCd);
        return out;
    }
}
