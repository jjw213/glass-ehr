package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 원천세·간이지급명세서 공통 지급 자료(#554, docs/withholding-design.md 1장) 읽기와 지급자 매핑 저장.
 * 급여 계산·대장·누계·사원 원본은 읽기만 한다. 모든 SQL 에 세션 법인 조건을 붙인다. 계좌 테이블은 읽지 않는다.
 */
@Repository
public class PayPaymentDataStore {

    /** 기간 기준. PAY_MONTH = 귀속월, PAY_DATE = 확정본의 지급일. */
    public enum Basis { PAY_MONTH, PAY_DATE }

    /** 확정본 사원 한 명의 지급 건. 세액은 확정본에 줄이 없으면 null(미확인, 0으로 채우지 않는다). */
    public record Payment(long runId, int confirmNo, String runKind, String runName, String calcMode, String stage,
            String payMonth, LocalDate payDate, long empId, String empNo, String empName, String siteCode,
            String siteName, long gross, long nontax, long taxable, Long incomeTax, Long localTax) {
    }

    /** 수기 지급 원장(#561)의 유효한 승인본 한 건. incomeKind = DAILY·BUSINESS·OTHER. 금액·세액은 증빙대로 적은 원 단위 정수. */
    public record Manual(long entryId, long entryNo, int revNo, String incomeKind, String payMonth, LocalDate payDate,
            LocalDate withholdDate, long empId, String empNo, String empName, String siteCode, String siteName,
            long gross, long nontax, long taxable, long incomeTax, long localTax) {
    }

    /** 차수 단위 점검 대상(확정본 누락·미지급). */
    public record RunRef(long runId, String runName, String payMonth, LocalDate payDate, String stage) {
    }

    public record PayerMap(long mapId, String siteCode, String siteName, String payerName, String payerBizNo,
            String submitterName, String submitterBizNo, String taxPlace, String basis, LocalDate effectiveFrom,
            LocalDate effectiveTo) {
    }

    private final JdbcTemplate jdbc;

    public PayPaymentDataStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static String period(Basis basis, String alias) {
        return basis == Basis.PAY_MONTH ? " AND " + alias + ".pay_month BETWEEN ? AND ?"
                : " AND " + alias + ".pay_date >= TO_DATE(?, 'YYYYMM') AND " + alias
                        + ".pay_date < ADD_MONTHS(TO_DATE(?, 'YYYYMM'), 1)";
    }

    /**
     * CONFIRMED·PAID 차수마다 마지막 확정본(confirm_no 최댓값) 한 벌의 사원별 지급 건. PayLedgerService.confirmedHead 와
     * 같은 선택이다. 확정 취소(되돌리기)된 차수는 stage 가 CALCULATED 라 빠지고, 재확정은 새 번호 한 벌만 읽는다.
     * 외부 계산(EXTERNAL) 차수도 확정본만 읽고 외부 묶음 원본은 더하지 않는다.
     */
    public List<Payment> payments(String enterCd, Basis basis, String fromMonth, String toMonth, String siteCode) {
        String sql = "SELECT r.run_id, c.confirm_no, r.run_kind, c.run_name, r.calc_mode, r.stage, c.pay_month, c.pay_date,"
                + " e.emp_id, e.emp_no, e.emp_name, e.site_code, e.site_name,"
                // 신고용 총액에는 단일세율 과세표준에 포함된 사용자 부담분도 들어간다. 실제 지급 총액은 그대로 둔다.
                + " NVL(e.report_taxable + e.report_nontax, e.gross),"
                + " NVL(e.report_nontax, e.nontax), NVL(e.report_taxable, e.taxable),"
                + " (SELECT SUM(l.amount) FROM pay_ledger_line l WHERE l.enter_cd = e.enter_cd AND l.run_id = e.run_id"
                + "   AND l.confirm_no = e.confirm_no AND l.emp_id = e.emp_id AND l.line_kind = 'DEDUCT'"
                + "   AND l.item_code = 'SYS.INCOME_TAX'),"
                + " (SELECT SUM(l.amount) FROM pay_ledger_line l WHERE l.enter_cd = e.enter_cd AND l.run_id = e.run_id"
                + "   AND l.confirm_no = e.confirm_no AND l.emp_id = e.emp_id AND l.line_kind = 'DEDUCT'"
                + "   AND l.item_code = 'SYS.LOCAL_TAX')"
                + " FROM pay_run r"
                + " JOIN pay_ledger_confirm c ON c.enter_cd = r.enter_cd AND c.run_id = r.run_id"
                + "  AND c.confirm_no = (SELECT MAX(x.confirm_no) FROM pay_ledger_confirm x"
                + "   WHERE x.enter_cd = r.enter_cd AND x.run_id = r.run_id)"
                + " JOIN pay_ledger_emp e ON e.enter_cd = c.enter_cd AND e.run_id = c.run_id AND e.confirm_no = c.confirm_no"
                + " WHERE r.enter_cd = ? AND r.stage IN ('CONFIRMED', 'PAID')" + period(basis, "c")
                + (siteCode == null ? "" : " AND e.site_code = ?")
                + " ORDER BY c.pay_date, c.pay_month, r.run_id, e.emp_no";
        Object[] args = siteCode == null ? new Object[] {enterCd, fromMonth, toMonth}
                : new Object[] {enterCd, fromMonth, toMonth, siteCode};
        return jdbc.query(sql, (rs, n) -> new Payment(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), date(rs, 8), rs.getLong(9), rs.getString(10),
                rs.getString(11), rs.getString(12), rs.getString(13), rs.getLong(14), rs.getLong(15), rs.getLong(16),
                longOrNull(rs, 17), longOrNull(rs, 18)), args);
    }

    /** 수기 지급 원장의 유효한 승인본(APPROVED)만. 작성 중·취소·이전 개정(SUPERSEDED)은 읽지 않는다. */
    public List<Manual> manualPayments(String enterCd, Basis basis, String fromMonth, String toMonth, String siteCode) {
        String sql = "SELECT m.entry_id, m.entry_no, m.rev_no, m.income_kind, m.pay_month, m.pay_date, m.withhold_date,"
                + " m.emp_id, e.emp_no, e.emp_name, m.site_code, s.site_name, m.gross, m.nontax, m.taxable,"
                + " m.income_tax, m.local_tax FROM pay_wht_manual m"
                + " JOIN employee e ON e.enter_cd = m.enter_cd AND e.emp_id = m.emp_id"
                + " LEFT JOIN biz_site s ON s.enter_cd = m.enter_cd AND s.site_code = m.site_code"
                + " WHERE m.enter_cd = ? AND m.status = 'APPROVED'" + period(basis, "m")
                + (siteCode == null ? "" : " AND m.site_code = ?")
                + " ORDER BY m.pay_date, m.pay_month, m.entry_no";
        Object[] args = siteCode == null ? new Object[] {enterCd, fromMonth, toMonth}
                : new Object[] {enterCd, fromMonth, toMonth, siteCode};
        return jdbc.query(sql, (rs, n) -> new Manual(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4),
                rs.getString(5), date(rs, 6), date(rs, 7), rs.getLong(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rs.getString(12), rs.getLong(13), rs.getLong(14), rs.getLong(15), rs.getLong(16),
                rs.getLong(17)), args);
    }

    /** CONFIRMED·PAID 인데 확정본이 한 벌도 없는 차수(오류로 남긴다). */
    public List<RunRef> missingConfirm(String enterCd, Basis basis, String fromMonth, String toMonth) {
        return jdbc.query("SELECT r.run_id, r.run_name, r.pay_month, r.pay_date, r.stage FROM pay_run r"
                + " WHERE r.enter_cd = ? AND r.stage IN ('CONFIRMED', 'PAID')" + period(basis, "r")
                + " AND NOT EXISTS (SELECT 1 FROM pay_ledger_confirm c WHERE c.enter_cd = r.enter_cd AND c.run_id = r.run_id)"
                + " ORDER BY r.pay_month, r.run_id", PayPaymentDataStore::runRef, enterCd, fromMonth, toMonth);
    }

    /** 조회 끝 월까지의 귀속분 가운데 아직 지급 단계(PAID)가 아닌 확정 차수. 기간 밖 미지급 귀속분 점검용. */
    public List<RunRef> unpaidUpTo(String enterCd, String toMonth, String siteCode) {
        Object[] args = siteCode == null ? new Object[] {enterCd, toMonth} : new Object[] {enterCd, toMonth, siteCode};
        return jdbc.query("SELECT r.run_id, c.run_name, c.pay_month, c.pay_date, r.stage FROM pay_run r"
                + " JOIN pay_ledger_confirm c ON c.enter_cd = r.enter_cd AND c.run_id = r.run_id"
                + "  AND c.confirm_no = (SELECT MAX(x.confirm_no) FROM pay_ledger_confirm x"
                + "   WHERE x.enter_cd = r.enter_cd AND x.run_id = r.run_id)"
                + " WHERE r.enter_cd = ? AND r.stage = 'CONFIRMED' AND c.pay_month <= ?"
                + (siteCode == null ? "" : " AND EXISTS (SELECT 1 FROM pay_ledger_emp e"
                        + " WHERE e.enter_cd = c.enter_cd AND e.run_id = c.run_id"
                        + " AND e.confirm_no = c.confirm_no AND e.site_code = ?)")
                + " ORDER BY c.pay_month, r.run_id", PayPaymentDataStore::runRef, args);
    }

    // ---- 지급자 매핑 ----

    private static final String MAP_COLS = "m.map_id, m.site_code, s.site_name, m.payer_name, m.payer_biz_no,"
            + " m.submitter_name, m.submitter_biz_no, m.tax_place, m.basis, m.effective_from, m.effective_to"
            + " FROM pay_payer_map m JOIN biz_site s ON s.enter_cd = m.enter_cd AND s.site_code = m.site_code";

    public List<PayerMap> maps(String enterCd) {
        return jdbc.query("SELECT " + MAP_COLS + " WHERE m.enter_cd = ? ORDER BY m.site_code, m.effective_from",
                PayPaymentDataStore::payerMap, enterCd);
    }

    /** 매핑 화면의 사업장 선택지. */
    public record Site(String siteCode, String siteName) {
    }

    public List<Site> sites(String enterCd) {
        return jdbc.query("SELECT site_code, site_name FROM biz_site WHERE enter_cd = ? ORDER BY site_code",
                (rs, i) -> new Site(rs.getString(1), rs.getString(2)), enterCd);
    }

    /** 사업장 행을 잠근다(같은 사업장 기간 겹침 검사를 직렬화). 그 법인에 없는 사업장이면 false. */
    public boolean lockSite(String enterCd, String siteCode) {
        return !jdbc.queryForList("SELECT site_code FROM biz_site WHERE enter_cd = ? AND site_code = ? FOR UPDATE",
                String.class, enterCd, siteCode).isEmpty();
    }

    /** 같은 사업장에서 [from, to] 와 겹치는 다른 매핑 id. to 가 null 이면 끝없음. */
    public List<Long> overlapping(String enterCd, String siteCode, LocalDate from, LocalDate to, Long exceptId) {
        List<Object> args = new java.util.ArrayList<>(List.of(enterCd, siteCode, Date.valueOf(from)));
        String sql = "SELECT map_id FROM pay_payer_map WHERE enter_cd = ? AND site_code = ?"
                + " AND (effective_to IS NULL OR effective_to >= ?)";
        if (to != null) {
            sql += " AND effective_from <= ?";
            args.add(Date.valueOf(to));
        }
        if (exceptId != null) {
            sql += " AND map_id <> ?";
            args.add(exceptId);
        }
        return jdbc.queryForList(sql, Long.class, args.toArray());
    }

    public PayerMap find(String enterCd, long mapId) {
        return jdbc.query("SELECT " + MAP_COLS + " WHERE m.enter_cd = ? AND m.map_id = ?", PayPaymentDataStore::payerMap,
                enterCd, mapId).stream().findFirst().orElse(null);
    }

    public void insert(String enterCd, PayerMap m, String actor) {
        jdbc.update("INSERT INTO pay_payer_map (enter_cd, site_code, payer_name, payer_biz_no, submitter_name,"
                + " submitter_biz_no, tax_place, basis, effective_from, effective_to, created_by)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, m.siteCode(), m.payerName(), m.payerBizNo(),
                m.submitterName(), m.submitterBizNo(), m.taxPlace(), m.basis(), Date.valueOf(m.effectiveFrom()),
                m.effectiveTo() == null ? null : Date.valueOf(m.effectiveTo()), actor);
    }

    public int update(String enterCd, PayerMap m, String actor) {
        return jdbc.update("UPDATE pay_payer_map SET payer_name = ?, payer_biz_no = ?, submitter_name = ?,"
                + " submitter_biz_no = ?, tax_place = ?, basis = ?, effective_from = ?, effective_to = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND map_id = ?", m.payerName(), m.payerBizNo(),
                m.submitterName(), m.submitterBizNo(), m.taxPlace(), m.basis(), Date.valueOf(m.effectiveFrom()),
                m.effectiveTo() == null ? null : Date.valueOf(m.effectiveTo()), actor, enterCd, m.mapId());
    }

    public int delete(String enterCd, long mapId) {
        return jdbc.update("DELETE FROM pay_payer_map WHERE enter_cd = ? AND map_id = ?", enterCd, mapId);
    }

    private static RunRef runRef(ResultSet rs, int n) throws SQLException {
        return new RunRef(rs.getLong(1), rs.getString(2), rs.getString(3), date(rs, 4), rs.getString(5));
    }

    private static PayerMap payerMap(ResultSet rs, int n) throws SQLException {
        return new PayerMap(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), date(rs, 10), date(rs, 11));
    }

    private static LocalDate date(ResultSet rs, int i) throws SQLException {
        Date d = rs.getDate(i);
        return d == null ? null : d.toLocalDate();
    }

    private static Long longOrNull(ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        return rs.wasNull() ? null : v;
    }
}
