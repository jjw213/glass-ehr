package com.glassehr.payroll;

import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 4대보험 예수금 관리(V149): 급여대장 보험 합계, 공단 고지 총액, 부서의 코스트센터. 귀속월은 pay_run 과 같은 'YYYYMM'. */
@Repository
public class InsuranceLedgerStore {

    static final DateTimeFormatter YM = DateTimeFormatter.ofPattern("yyyyMM");
    /** 예수금에 넣는 급여 차수 단계: 확정 이후. */
    static final List<String> INCLUDED_STAGES = List.of("CONFIRMED", "PAID");

    public record RunRow(long runId, String runName, String stage, boolean included) {
    }

    /** 사원·보험별 근로자 공제(정산 포함)·회사 부담 합계(그 달 포함 차수 전부). */
    public record EmpSum(long empId, String insurance, long employee, long employer) {
    }

    /** 귀속월·보험별 합계(누적 차액용). */
    public record MonthSum(String month, String insurance, long employee, long employer) {
    }

    public record Remit(String month, String insurance, long noticeTotal, String memo) {
    }

    public record DeptCc(String code, String name) {
    }

    private final JdbcTemplate jdbc;

    public InsuranceLedgerStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static String ym(YearMonth m) {
        return m.format(YM);
    }

    private static String stagesIn() {
        return "('" + String.join("', '", INCLUDED_STAGES) + "')";
    }

    public List<RunRow> runs(String enterCd, YearMonth m) {
        return jdbc.query("SELECT run_id, run_name, stage FROM pay_run WHERE enter_cd = ? AND pay_month = ? ORDER BY run_seq",
                (rs, n) -> new RunRow(rs.getLong(1), rs.getString(2), rs.getString(3),
                        INCLUDED_STAGES.contains(rs.getString(3))), enterCd, ym(m));
    }

    public record Member(long empId, String empNo, String empName, String siteCode, String siteName) {}

    // 외부 급여는 자격 등록 없이도 보험료 공제가 확정될 수 있어 퇴직 후 두 이력을 각각 확인한다.
    public List<Member> members(String enterCd, LocalDate date) {
        return jdbc.query("""
                SELECT e.emp_id, e.emp_no, e.emp_name, e.site_code, s.site_name
                FROM employee e LEFT JOIN biz_site s ON s.enter_cd = e.enter_cd AND s.site_code = e.site_code
                WHERE e.enter_cd = ? AND e.hire_date <= ? AND (e.retire_date IS NULL OR e.retire_date >= ?
                    OR EXISTS (SELECT 1 FROM pay_emp_insurance q WHERE q.enter_cd = e.enter_cd
                        AND q.emp_id = e.emp_id AND q.effective_from <= ?)
                    OR EXISTS (SELECT 1 FROM pay_result_insurance i
                        JOIN pay_run r ON r.enter_cd = i.enter_cd AND r.run_id = i.run_id
                        WHERE i.enter_cd = e.enter_cd AND i.emp_id = e.emp_id AND r.stage IN %s))
                ORDER BY e.emp_no
                """.formatted(stagesIn()), (rs, n) -> new Member(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)), enterCd, Date.valueOf(date), Date.valueOf(date), Date.valueOf(date));
    }

    public record Premium(String month, long runId, int runSeq, String runName, String stage, String insurance,
            long employee, long employer, long settlement) {}

    // V145 기본키 한 건 그대로. 자격·휴직 이력을 조인하면 같은 차수의 금액이 중복된다.
    public List<Premium> premiums(String enterCd, long empId) {
        return jdbc.query("SELECT r.pay_month, r.run_id, r.run_seq, r.run_name, r.stage, i.insurance,"
                + " i.employee_amount, i.employer_amount, i.settle_amount"
                + " FROM pay_result_insurance i JOIN pay_run r ON r.enter_cd = i.enter_cd AND r.run_id = i.run_id"
                + " WHERE i.enter_cd = ? AND i.emp_id = ? AND r.stage IN " + stagesIn()
                + " ORDER BY r.pay_month DESC, r.run_seq, r.run_id, i.insurance",
                (rs, n) -> new Premium(YearMonth.parse(rs.getString(1), YM).toString(), rs.getLong(2), rs.getInt(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getLong(7), rs.getLong(8), rs.getLong(9)),
                enterCd, empId);
    }

    public List<EmpSum> empSums(String enterCd, YearMonth m) {
        return jdbc.query("SELECT i.emp_id, i.insurance, SUM(i.employee_amount), SUM(i.employer_amount)"
                + " FROM pay_result_insurance i JOIN pay_run r ON r.enter_cd = i.enter_cd AND r.run_id = i.run_id"
                + " WHERE i.enter_cd = ? AND r.pay_month = ? AND r.stage IN " + stagesIn()
                + " GROUP BY i.emp_id, i.insurance",
                (rs, n) -> new EmpSum(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4)), enterCd, ym(m));
    }

    /** 귀속월 이하 모든 달의 보험별 합계(누적 잔액용). */
    public List<MonthSum> monthSumsUpTo(String enterCd, YearMonth m) {
        return jdbc.query("SELECT r.pay_month, i.insurance, SUM(i.employee_amount), SUM(i.employer_amount)"
                + " FROM pay_result_insurance i JOIN pay_run r ON r.enter_cd = i.enter_cd AND r.run_id = i.run_id"
                + " WHERE i.enter_cd = ? AND r.pay_month <= ? AND r.stage IN " + stagesIn()
                + " GROUP BY r.pay_month, i.insurance",
                (rs, n) -> new MonthSum(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getLong(4)), enterCd, ym(m));
    }

    public List<Remit> remitsUpTo(String enterCd, YearMonth m) {
        return jdbc.query("SELECT pay_month, insurance, notice_total, memo FROM pay_insurance_remit"
                + " WHERE enter_cd = ? AND pay_month <= ?",
                (rs, n) -> new Remit(rs.getString(1), rs.getString(2), rs.getLong(3), rs.getString(4)), enterCd, ym(m));
    }

    /** 공단 고지 금액 업로드(pay_insurance_notice, V147) 보험별 합계 — 고지 총액 입력의 참고 값. */
    public Map<String, Long> uploadedNoticeTotals(String enterCd, YearMonth m) {
        Map<String, Long> out = new HashMap<>();
        jdbc.query("SELECT insurance, SUM(employee_amount + employer_amount) FROM pay_insurance_notice"
                + " WHERE enter_cd = ? AND pay_month = ? GROUP BY insurance", rs -> {
                    out.put(rs.getString(1), rs.getLong(2));
                }, enterCd, Date.valueOf(m.atDay(1)));
        return out;
    }

    public void saveRemit(String enterCd, YearMonth m, String insurance, Long total, String memo, String actor) {
        if (total == null) {
            jdbc.update("DELETE FROM pay_insurance_remit WHERE enter_cd = ? AND pay_month = ? AND insurance = ?", enterCd,
                    ym(m), insurance);
            return;
        }
        int n = jdbc.update("UPDATE pay_insurance_remit SET notice_total = ?, memo = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND pay_month = ? AND insurance = ?", total, memo, actor, enterCd, ym(m), insurance);
        if (n == 0) {
            jdbc.update("INSERT INTO pay_insurance_remit (enter_cd, pay_month, insurance, notice_total, memo, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?)", enterCd, ym(m), insurance, total, memo, actor);
        }
    }

    /** 기준일 부서 → 코스트센터(없으면 맵에 없음). */
    public Map<Long, DeptCc> deptCostCenters(String enterCd, LocalDate day) {
        Map<Long, DeptCc> out = new HashMap<>();
        jdbc.query("SELECT h.dept_id, h.cost_center_code, c.cc_name FROM org_dept_hist h"
                + " JOIN cost_center c ON c.enter_cd = h.enter_cd AND c.cc_code = h.cost_center_code"
                + " WHERE h.enter_cd = ? AND h.valid_from <= ? AND (h.valid_to IS NULL OR ? < h.valid_to)", rs -> {
                    out.put(rs.getLong(1), new DeptCc(rs.getString(2), rs.getString(3)));
                }, enterCd, Date.valueOf(day), Date.valueOf(day));
        return out;
    }
}
