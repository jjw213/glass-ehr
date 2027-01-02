package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 연말정산 기준 관리·소득 대사 저장소(#563, V178). 모든 SQL 은 세션 법인(enter_cd) 조건을 붙인다.
 * 급여 결과·기초 데이터·사원은 읽기만 한다(연말정산 묶음 공통 규칙).
 */
@Repository
public class YearEndSettlementStore {

    public record Setting(int year, int editionYear, String dependentSource, String periodBasis, String updatedBy) {
    }

    public record Employment(long empId, String empNo, String empName, LocalDate hireDate, LocalDate retireDate) {
    }

    public record Target(long targetId, int year, long empId, String empNo, String empName, String settleKind,
            LocalDate periodFrom, LocalDate periodTo, String stage, boolean excluded, String excludeReason) {
    }

    /** 급여 차수 사원 결과 한 행(단계 무관). 보험료는 정산액을 포함한 근로자 부담액(PayCalcStore.yearTotals 와 같은 기준). */
    public record RunRow(long empId, String payMonth, long runId, int runSeq, String runKind, String calcMode,
            String stage, long taxable, long nontax, long incomeTax, long localTax, long npEmp, long hiEmp, long ltcEmp,
            long eiEmp) {
    }

    public record OpeningRow(long empId, String payMonth, long openingId, long taxable, long nontax, long incomeTax,
            long localTax, long npEmp, long hiEmp, long ltcEmp, long eiEmp) {
    }

    /** 결과가 아직 없거나 확정 전인 차수의 대상 사원(미확정 차수 경고용). */
    public record PendingRun(long empId, String payMonth, long runId, int runSeq, String stage) {
    }

    public record PrevWork(long prevId, int year, long empId, String empNo, String empName, String companyName,
            String bizNo, LocalDate periodFrom, LocalDate periodTo, String evidenceNo, long totalPay, long taxable,
            long nontax, long incomeTax, long localTax, long npEmp, long hiEmp, long ltcEmp, long eiEmp,
            String inputSource) {
    }

    private final JdbcTemplate jdbc;

    public YearEndSettlementStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- 운영 설정 ----

    public Optional<Setting> setting(String enterCd, int year) {
        return jdbc.query("SELECT attr_year, edition_year, dependent_source, period_basis, updated_by"
                + " FROM ye_corp_setting WHERE enter_cd = ? AND attr_year = ?",
                (rs, n) -> new Setting(rs.getInt(1), rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5)),
                enterCd, year).stream().findFirst();
    }

    public void saveSetting(String enterCd, Setting s, String actor) {
        jdbc.update("MERGE INTO ye_corp_setting t USING (SELECT ? enter_cd, ? attr_year FROM dual) k"
                + " ON (t.enter_cd = k.enter_cd AND t.attr_year = k.attr_year)"
                + " WHEN MATCHED THEN UPDATE SET edition_year = ?, dependent_source = ?, period_basis = ?,"
                + " updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHEN NOT MATCHED THEN INSERT (enter_cd, attr_year, edition_year, dependent_source, period_basis,"
                + " updated_by) VALUES (?, ?, ?, ?, ?, ?)",
                enterCd, s.year(), s.editionYear(), s.dependentSource(), s.periodBasis(), actor,
                enterCd, s.year(), s.editionYear(), s.dependentSource(), s.periodBasis(), actor);
    }

    // ---- 대상자 ----

    /** 귀속연도 중 하루라도 재직한 사원(입사일 ≤ 12월 31일, 퇴직일 없음 또는 ≥ 1월 1일). */
    public List<Employment> employedIn(String enterCd, int year) {
        return jdbc.query("SELECT emp_id, emp_no, emp_name, hire_date, retire_date FROM employee"
                + " WHERE enter_cd = ? AND hire_date <= ? AND (retire_date IS NULL OR retire_date >= ?) ORDER BY emp_no",
                (rs, n) -> new Employment(rs.getLong(1), rs.getString(2), rs.getString(3), date(rs, 4), date(rs, 5)),
                enterCd, Date.valueOf(LocalDate.of(year, 12, 31)), Date.valueOf(LocalDate.of(year, 1, 1)));
    }

    public Optional<Employment> employment(String enterCd, long empId) {
        return jdbc.query("SELECT emp_id, emp_no, emp_name, hire_date, retire_date FROM employee"
                + " WHERE enter_cd = ? AND emp_id = ?",
                (rs, n) -> new Employment(rs.getLong(1), rs.getString(2), rs.getString(3), date(rs, 4), date(rs, 5)),
                enterCd, empId).stream().findFirst();
    }

    public Optional<Employment> employmentByNo(String enterCd, String empNo) {
        return jdbc.query("SELECT emp_id, emp_no, emp_name, hire_date, retire_date FROM employee"
                + " WHERE enter_cd = ? AND emp_no = ?",
                (rs, n) -> new Employment(rs.getLong(1), rs.getString(2), rs.getString(3), date(rs, 4), date(rs, 5)),
                enterCd, empNo).stream().findFirst();
    }

    private static final String TARGET_SQL = "SELECT t.target_id, t.attr_year, t.emp_id, e.emp_no, e.emp_name,"
            + " t.settle_kind, t.period_from, t.period_to, t.stage, t.excluded_yn, t.exclude_reason"
            + " FROM ye_target t JOIN employee e ON e.enter_cd = t.enter_cd AND e.emp_id = t.emp_id";

    public List<Target> targets(String enterCd, int year) {
        return jdbc.query(TARGET_SQL + " WHERE t.enter_cd = ? AND t.attr_year = ? ORDER BY e.emp_no",
                YearEndSettlementStore::target, enterCd, year);
    }

    public Optional<Target> target(String enterCd, long targetId) {
        return jdbc.query(TARGET_SQL + " WHERE t.enter_cd = ? AND t.target_id = ?",
                YearEndSettlementStore::target, enterCd, targetId).stream().findFirst();
    }

    public Optional<Target> targetOf(String enterCd, int year, long empId) {
        return jdbc.query(TARGET_SQL + " WHERE t.enter_cd = ? AND t.attr_year = ? AND t.emp_id = ?",
                YearEndSettlementStore::target, enterCd, year, empId).stream().findFirst();
    }

    public void insertTarget(String enterCd, int year, long empId, String kind, LocalDate from, LocalDate to,
            String actor) {
        jdbc.update("INSERT INTO ye_target (enter_cd, attr_year, emp_id, settle_kind, period_from, period_to, created_by)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)", enterCd, year, empId, kind, Date.valueOf(from), Date.valueOf(to), actor);
    }

    /** 작성 중(DRAFT) 대상자만 근무기간·구분을 사원 정보에 맞춘다. 바꾼 행 수. */
    public int refreshDraftTarget(String enterCd, long targetId, String kind, LocalDate from, LocalDate to,
            String actor) {
        return jdbc.update("UPDATE ye_target SET settle_kind = ?, period_from = ?, period_to = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND target_id = ? AND stage = 'DRAFT'",
                kind, Date.valueOf(from), Date.valueOf(to), actor, enterCd, targetId);
    }

    /** 확정 전 대상자만 제외·복원한다. 바꾼 행 수. */
    public int setExclusion(String enterCd, long targetId, boolean excluded, String reason, String actor) {
        return jdbc.update("UPDATE ye_target SET excluded_yn = ?, exclude_reason = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND target_id = ? AND stage <> 'CONFIRMED'",
                excluded ? "Y" : "N", excluded ? reason : null, actor, enterCd, targetId);
    }

    public void lockEnter(String enterCd) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    // ---- 현 근무지 소득(읽기만) ----

    /** 귀속연도 모든 차수의 사원 결과(단계 무관). empId 가 null 이면 법인 전체. */
    public List<RunRow> runRows(String enterCd, int year, Long empId) {
        return jdbc.query("SELECT p.emp_id, r.pay_month, r.run_id, r.run_seq, r.run_kind, r.calc_mode, r.stage,"
                + " p.taxable, p.nontax, NVL(p.income_tax, 0), NVL(p.local_tax, 0),"
                + " NVL(i.np, 0), NVL(i.hi, 0), NVL(i.ltc, 0), NVL(i.ei, 0)"
                + " FROM pay_result p JOIN pay_run r ON r.enter_cd = p.enter_cd AND r.run_id = p.run_id"
                + " LEFT JOIN (SELECT enter_cd, run_id, emp_id,"
                + " SUM(CASE WHEN insurance = 'NATIONAL_PENSION' THEN employee_amount END) np,"
                + " SUM(CASE WHEN insurance = 'HEALTH' THEN employee_amount END) hi,"
                + " SUM(CASE WHEN insurance = 'LONG_TERM_CARE' THEN employee_amount END) ltc,"
                + " SUM(CASE WHEN insurance = 'EMPLOYMENT' THEN employee_amount END) ei"
                + " FROM pay_result_insurance WHERE enter_cd = ? GROUP BY enter_cd, run_id, emp_id) i"
                + " ON i.enter_cd = p.enter_cd AND i.run_id = p.run_id AND i.emp_id = p.emp_id"
                + " WHERE p.enter_cd = ? AND r.pay_month BETWEEN ? AND ?" + (empId == null ? "" : " AND p.emp_id = ?")
                + " ORDER BY p.emp_id, r.pay_month, r.run_seq",
                (rs, n) -> new RunRow(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getInt(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getLong(11),
                        rs.getLong(12), rs.getLong(13), rs.getLong(14), rs.getLong(15)),
                args(empId, enterCd, enterCd, year + "01", year + "12"));
    }

    /** 사원 조건이 있으면 마지막 인자로 붙인다(Oracle 에 null 을 바인딩하지 않으려고 SQL 도 조건부). */
    private static Object[] args(Long empId, Object... base) {
        if (empId == null) {
            return base;
        }
        Object[] a = java.util.Arrays.copyOf(base, base.length + 1);
        a[base.length] = empId;
        return a;
    }

    public List<OpeningRow> openingRows(String enterCd, int year, Long empId) {
        return jdbc.query("SELECT emp_id, pay_month, opening_id, taxable, nontax, income_tax, local_tax, np_emp, hi_emp,"
                + " ltc_emp, ei_emp FROM pay_opening_month WHERE enter_cd = ? AND pay_month BETWEEN ? AND ?"
                + (empId == null ? "" : " AND emp_id = ?") + " ORDER BY emp_id, pay_month",
                (rs, n) -> new OpeningRow(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                        rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getLong(11)),
                args(empId, enterCd, year + "01", year + "12"));
    }

    /** 확정 전(INPUT·CALCULATED) 차수의 대상 사원. */
    public List<PendingRun> pendingRuns(String enterCd, int year, Long empId) {
        return jdbc.query("SELECT t.emp_id, r.pay_month, r.run_id, r.run_seq, r.stage FROM pay_run r"
                + " JOIN pay_run_target t ON t.enter_cd = r.enter_cd AND t.run_id = r.run_id"
                + " WHERE r.enter_cd = ? AND r.pay_month BETWEEN ? AND ? AND r.stage IN ('INPUT', 'CALCULATED')"
                + (empId == null ? "" : " AND t.emp_id = ?") + " ORDER BY t.emp_id, r.pay_month, r.run_seq",
                (rs, n) -> new PendingRun(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getInt(4), rs.getString(5)),
                args(empId, enterCd, year + "01", year + "12"));
    }

    // ---- 종(전)근무지 ----

    private static final String PREV_SQL = "SELECT w.prev_id, w.attr_year, w.emp_id, e.emp_no, e.emp_name,"
            + " w.company_name, w.biz_no, w.period_from, w.period_to, w.evidence_no, w.total_pay, w.taxable, w.nontax,"
            + " w.income_tax, w.local_tax, w.np_emp, w.hi_emp, w.ltc_emp, w.ei_emp, w.input_source"
            + " FROM ye_prev_work w JOIN employee e ON e.enter_cd = w.enter_cd AND e.emp_id = w.emp_id";

    public List<PrevWork> prevWorks(String enterCd, int year, Long empId) {
        return jdbc.query(PREV_SQL + " WHERE w.enter_cd = ? AND w.attr_year = ?"
                + (empId == null ? "" : " AND w.emp_id = ?") + " ORDER BY e.emp_no, w.period_from, w.prev_id",
                YearEndSettlementStore::prev, args(empId, enterCd, year));
    }

    public Optional<PrevWork> prevWork(String enterCd, long prevId) {
        return jdbc.query(PREV_SQL + " WHERE w.enter_cd = ? AND w.prev_id = ?", YearEndSettlementStore::prev, enterCd,
                prevId).stream().findFirst();
    }

    public boolean prevWorkExists(String enterCd, int year, long empId, String bizNo, String evidenceNo) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM ye_prev_work WHERE enter_cd = ? AND attr_year = ?"
                + " AND emp_id = ? AND biz_no = ? AND evidence_no = ?", Integer.class, enterCd, year, empId, bizNo,
                evidenceNo);
        return n != null && n > 0;
    }

    public long insertPrevWork(String enterCd, PrevWork w, String actor) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO ye_prev_work (enter_cd, attr_year, emp_id, company_name, biz_no,"
                    + " period_from, period_to, evidence_no, total_pay, taxable, nontax, income_tax, local_tax, np_emp,"
                    + " hi_emp, ltc_emp, ei_emp, input_source, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"prev_id"});
            int i = 1;
            ps.setString(i++, enterCd);
            ps.setInt(i++, w.year());
            ps.setLong(i++, w.empId());
            ps.setString(i++, w.companyName());
            ps.setString(i++, w.bizNo());
            ps.setDate(i++, Date.valueOf(w.periodFrom()));
            ps.setDate(i++, Date.valueOf(w.periodTo()));
            ps.setString(i++, w.evidenceNo());
            for (long v : new long[] {w.totalPay(), w.taxable(), w.nontax(), w.incomeTax(), w.localTax(), w.npEmp(),
                    w.hiEmp(), w.ltcEmp(), w.eiEmp()}) {
                ps.setLong(i++, v);
            }
            ps.setString(i++, w.inputSource());
            ps.setString(i, actor);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    public int deletePrevWork(String enterCd, long prevId) {
        return jdbc.update("DELETE FROM ye_prev_work WHERE enter_cd = ? AND prev_id = ?", enterCd, prevId);
    }

    /** 현 근무지(이 법인) 사업자등록번호: 법인 등록번호와 지급자·제출자 매핑. 종전근무지로 등록하지 않게 비교한다. */
    public List<String> ownBizNos(String enterCd) {
        return jdbc.queryForList("SELECT biz_reg_no FROM enter_company WHERE enter_cd = ?"
                + " UNION SELECT payer_biz_no FROM pay_payer_map WHERE enter_cd = ?"
                + " UNION SELECT submitter_biz_no FROM pay_payer_map WHERE enter_cd = ?", String.class, enterCd, enterCd,
                enterCd);
    }

    private static Target target(ResultSet rs, int n) throws SQLException {
        return new Target(rs.getLong(1), rs.getInt(2), rs.getLong(3), rs.getString(4), rs.getString(5), rs.getString(6),
                date(rs, 7), date(rs, 8), rs.getString(9), "Y".equals(rs.getString(10)), rs.getString(11));
    }

    private static PrevWork prev(ResultSet rs, int n) throws SQLException {
        return new PrevWork(rs.getLong(1), rs.getInt(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), date(rs, 8), date(rs, 9), rs.getString(10), rs.getLong(11),
                rs.getLong(12), rs.getLong(13), rs.getLong(14), rs.getLong(15), rs.getLong(16), rs.getLong(17),
                rs.getLong(18), rs.getLong(19), rs.getString(20));
    }

    private static LocalDate date(ResultSet rs, int col) throws SQLException {
        Date d = rs.getDate(col);
        return d == null ? null : d.toLocalDate();
    }
}
