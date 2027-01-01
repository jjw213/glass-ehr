package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 원천징수이행상황신고서(#555, V173) 저장. 모든 SQL 에 세션 법인 조건을 붙인다. 급여 원본은 읽지 않는다
 * (지급 건은 {@link PayPaymentDataService} 가 판정한 것을 사본으로 받는다).
 */
@Repository
public class WithholdingReportStore {

    /** 반기 납부 승인·지정(법인 설정). clear = 법인이 근거·기간을 확인했는지(false 면 불명확). */
    public record CycleGrant(long cycleId, String siteCode, String siteName, String grantKind, String basis,
            LocalDate effectiveFrom, LocalDate effectiveTo, boolean clear) {
    }

    public record Header(long reportId, String siteCode, String siteName, String cycle, String periodFrom,
            String periodTo, int versionNo, Long parentId, String status, String reason, String diffNote, long lockNo,
            String createdBy, LocalDateTime createdAt, String verifiedBy, LocalDateTime verifiedAt, String closedBy,
            LocalDateTime closedAt) {
    }

    /**
     * 집계에 쓴 지급 건 사본. 세액 null = 확정본에 줄이 없음(미확인). incomeKind = EARNED(급여) 또는 수기 원장의
     * DAILY·BUSINESS·OTHER(#561). 수기 원장 건은 runId = -entryId, confirmNo = 개정번호.
     */
    public record Src(long runId, int confirmNo, long empId, String empNo, String empName, String payMonth,
            LocalDate payDate, LocalDate paidDate, long gross, long nontax, long taxable, Long incomeTax,
            Long localTax, String incomeKind) {
    }

    public record Adj(long adjId, String adjKind, long incomeTax, long localTax, String reason, String basis,
            String excludedClause, String createdBy, LocalDateTime createdAt) {
    }

    private final JdbcTemplate jdbc;

    public WithholdingReportStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- 반기 승인·지정 ----

    private static final String GRANT_COLS = "g.cycle_id, g.site_code, s.site_name, g.grant_kind, g.basis,"
            + " g.effective_from, g.effective_to, g.clear_yn FROM pay_wht_cycle g"
            + " JOIN biz_site s ON s.enter_cd = g.enter_cd AND s.site_code = g.site_code";

    public List<CycleGrant> grants(String enterCd) {
        return jdbc.query("SELECT " + GRANT_COLS + " WHERE g.enter_cd = ? ORDER BY g.site_code, g.effective_from",
                WithholdingReportStore::grant, enterCd);
    }

    public CycleGrant grant(String enterCd, long cycleId) {
        return jdbc.query("SELECT " + GRANT_COLS + " WHERE g.enter_cd = ? AND g.cycle_id = ?",
                WithholdingReportStore::grant, enterCd, cycleId).stream().findFirst().orElse(null);
    }

    /** 같은 사업장에서 [from, to] 와 겹치는 다른 설정 id. to 가 null 이면 끝없음. */
    public List<Long> overlappingGrants(String enterCd, String siteCode, LocalDate from, LocalDate to, Long exceptId) {
        List<Object> args = new ArrayList<>(List.of(enterCd, siteCode, Date.valueOf(from)));
        String sql = "SELECT cycle_id FROM pay_wht_cycle WHERE enter_cd = ? AND site_code = ?"
                + " AND (effective_to IS NULL OR effective_to >= ?)";
        if (to != null) {
            sql += " AND effective_from <= ?";
            args.add(Date.valueOf(to));
        }
        if (exceptId != null) {
            sql += " AND cycle_id <> ?";
            args.add(exceptId);
        }
        return jdbc.queryForList(sql, Long.class, args.toArray());
    }

    public void insertGrant(String enterCd, CycleGrant g, String actor) {
        jdbc.update("INSERT INTO pay_wht_cycle (enter_cd, site_code, grant_kind, basis, effective_from, effective_to,"
                + " clear_yn, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", enterCd, g.siteCode(), g.grantKind(),
                g.basis(), Date.valueOf(g.effectiveFrom()), date(g.effectiveTo()), g.clear() ? "Y" : "N", actor);
    }

    public int updateGrant(String enterCd, CycleGrant g, String actor) {
        return jdbc.update("UPDATE pay_wht_cycle SET grant_kind = ?, basis = ?, effective_from = ?, effective_to = ?,"
                + " clear_yn = ?, updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND cycle_id = ?",
                g.grantKind(), g.basis(), Date.valueOf(g.effectiveFrom()), date(g.effectiveTo()),
                g.clear() ? "Y" : "N", actor, enterCd, g.cycleId());
    }

    public int deleteGrant(String enterCd, long cycleId) {
        return jdbc.update("DELETE FROM pay_wht_cycle WHERE enter_cd = ? AND cycle_id = ?", enterCd, cycleId);
    }

    // ---- 신고서 ----

    private static final String HEAD_COLS = "r.report_id, r.site_code, s.site_name, r.cycle, r.period_from,"
            + " r.period_to, r.version_no, r.parent_id, r.status, r.reason, r.diff_note, r.lock_no, r.created_by,"
            + " r.created_at, r.verified_by, r.verified_at, r.closed_by, r.closed_at FROM pay_wht_report r"
            + " JOIN biz_site s ON s.enter_cd = r.enter_cd AND s.site_code = r.site_code";

    /** 기간 [fromYm, toYm] 과 겹치는 신고서(모든 버전). */
    public List<Header> headers(String enterCd, String fromYm, String toYm) {
        return jdbc.query("SELECT " + HEAD_COLS + " WHERE r.enter_cd = ? AND r.period_to >= ? AND r.period_from <= ?"
                + " ORDER BY r.period_from, r.site_code, r.version_no", WithholdingReportStore::header, enterCd, fromYm,
                toYm);
    }

    public Header header(String enterCd, long reportId) {
        return jdbc.query("SELECT " + HEAD_COLS + " WHERE r.enter_cd = ? AND r.report_id = ?",
                WithholdingReportStore::header, enterCd, reportId).stream().findFirst().orElse(null);
    }

    /** 같은 사업장에서 기간이 겹치는 신고서(모든 버전). */
    public List<Header> overlappingReports(String enterCd, String siteCode, String fromYm, String toYm) {
        return jdbc.query("SELECT " + HEAD_COLS + " WHERE r.enter_cd = ? AND r.site_code = ? AND r.period_to >= ?"
                + " AND r.period_from <= ? ORDER BY r.version_no", WithholdingReportStore::header, enterCd, siteCode,
                fromYm, toYm);
    }

    public long insertReport(String enterCd, String siteCode, String cycle, String fromYm, String toYm, int versionNo,
            Long parentId, String reason, String diffNote, String actor) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO pay_wht_report (enter_cd, site_code, cycle, period_from,"
                    + " period_to, version_no, parent_id, status, reason, created_by, diff_note)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, ?, ?)", new String[] {"report_id"});
            ps.setString(1, enterCd);
            ps.setString(2, siteCode);
            ps.setString(3, cycle);
            ps.setString(4, fromYm);
            ps.setString(5, toYm);
            ps.setInt(6, versionNo);
            if (parentId == null) {
                ps.setNull(7, java.sql.Types.NUMERIC);
            } else {
                ps.setLong(7, parentId);
            }
            ps.setString(8, reason);
            ps.setString(9, actor);
            ps.setString(10, diffNote);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    /**
     * 편집(다시 집계·조정 추가·삭제): 마감 전이고 화면이 본 lock_no 와 같을 때만 DRAFT 로 되돌리고 lock_no 를 올린다.
     * 0 이면 다른 사람이 먼저 바꿨거나 이미 마감된 것(오래된 화면 덮어쓰기 거부).
     */
    public int touchDraft(String enterCd, long reportId, long lockNo, String diffNote, String actor) {
        return jdbc.update("UPDATE pay_wht_report SET status = 'DRAFT', verified_by = NULL, verified_at = NULL,"
                + " diff_note = NVL(?, diff_note), lock_no = lock_no + 1, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND report_id = ? AND lock_no = ? AND status <> 'CLOSED'",
                new SqlParameterValue(java.sql.Types.VARCHAR, diffNote), actor, enterCd, reportId, lockNo);
    }

    public int markVerified(String enterCd, long reportId, long lockNo, String actor) {
        return jdbc.update("UPDATE pay_wht_report SET status = 'VERIFIED', verified_by = ?, verified_at = SYSTIMESTAMP,"
                + " lock_no = lock_no + 1 WHERE enter_cd = ? AND report_id = ? AND lock_no = ? AND status = 'DRAFT'",
                actor, enterCd, reportId, lockNo);
    }

    public int markClosed(String enterCd, long reportId, long lockNo, String actor) {
        return jdbc.update("UPDATE pay_wht_report SET status = 'CLOSED', closed_by = ?, closed_at = SYSTIMESTAMP,"
                + " lock_no = lock_no + 1 WHERE enter_cd = ? AND report_id = ? AND lock_no = ? AND status = 'VERIFIED'",
                actor, enterCd, reportId, lockNo);
    }

    public List<Src> sources(String enterCd, long reportId) {
        // 급여 건은 확정본 당시 이름·사번, 수기 원장 건(run_id < 0)은 사원 원본 이름·사번을 보인다.
        return jdbc.query("SELECT x.run_id, x.confirm_no, x.emp_id, COALESCE(e.emp_no, p.emp_no),"
                + " COALESCE(e.emp_name, p.emp_name), x.pay_month, x.pay_date, x.paid_date, x.gross, x.nontax, x.taxable,"
                + " x.income_tax, x.local_tax, x.income_kind FROM pay_wht_report_src x"
                + " LEFT JOIN pay_ledger_emp e ON e.enter_cd = x.enter_cd AND e.run_id = x.run_id"
                + "  AND e.confirm_no = x.confirm_no AND e.emp_id = x.emp_id"
                + " LEFT JOIN employee p ON x.run_id < 0 AND p.enter_cd = x.enter_cd AND p.emp_id = x.emp_id"
                + " WHERE x.enter_cd = ? AND x.report_id = ? ORDER BY x.paid_date, x.run_id, 4",
                (rs, n) -> new Src(rs.getLong(1), rs.getInt(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), date(rs, 7), date(rs, 8), rs.getLong(9), rs.getLong(10), rs.getLong(11),
                        longOrNull(rs, 12), longOrNull(rs, 13), rs.getString(14)), enterCd, reportId);
    }

    public void replaceSources(String enterCd, long reportId, List<Src> rows) {
        jdbc.update("DELETE FROM pay_wht_report_src WHERE enter_cd = ? AND report_id = ?", enterCd, reportId);
        jdbc.batchUpdate("INSERT INTO pay_wht_report_src (enter_cd, report_id, run_id, confirm_no, emp_id, pay_month,"
                + " pay_date, paid_date, gross, nontax, taxable, income_tax, local_tax, income_kind)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", rows.stream().map(s -> new Object[] {enterCd,
                        reportId, s.runId(), s.confirmNo(), s.empId(), s.payMonth(), date(s.payDate()),
                        date(s.paidDate()), s.gross(), s.nontax(), s.taxable(), s.incomeTax(), s.localTax(),
                        s.incomeKind() == null ? PayPaymentDataService.INCOME_KIND : s.incomeKind()})
                .toList());
    }

    public List<Adj> adjustments(String enterCd, long reportId) {
        return jdbc.query("SELECT adj_id, adj_kind, income_tax, local_tax, reason, basis, excluded_clause, created_by,"
                + " created_at FROM pay_wht_report_adj WHERE enter_cd = ? AND report_id = ? ORDER BY adj_id",
                (rs, n) -> new Adj(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), time(rs, 9)), enterCd, reportId);
    }

    public void insertAdj(String enterCd, long reportId, Adj a, String actor) {
        jdbc.update("INSERT INTO pay_wht_report_adj (enter_cd, report_id, adj_kind, income_tax, local_tax, reason,"
                + " basis, excluded_clause, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, reportId,
                a.adjKind(), a.incomeTax(), a.localTax(), a.reason(), a.basis(), a.excludedClause(), actor);
    }

    public int deleteAdj(String enterCd, long reportId, long adjId) {
        return jdbc.update("DELETE FROM pay_wht_report_adj WHERE enter_cd = ? AND report_id = ? AND adj_id = ?",
                enterCd, reportId, adjId);
    }

    /** 수정 신고 새 버전: 이전 본의 조정(근거 포함)을 그대로 이어받는다. */
    public void copyAdjustments(String enterCd, long fromReportId, long toReportId, String actor) {
        jdbc.update("INSERT INTO pay_wht_report_adj (enter_cd, report_id, adj_kind, income_tax, local_tax, reason,"
                + " basis, excluded_clause, created_by) SELECT enter_cd, ?, adj_kind, income_tax, local_tax, reason,"
                + " basis, excluded_clause, ? FROM pay_wht_report_adj WHERE enter_cd = ? AND report_id = ?", toReportId, actor, enterCd, fromReportId);
    }

    /** 신고 단위(사업장) 행을 잠가 같은 사업장의 작성·마감을 직렬화한다. 그 법인에 없는 사업장이면 false. */
    public boolean lockSite(String enterCd, String siteCode) {
        return !jdbc.queryForList("SELECT site_code FROM biz_site WHERE enter_cd = ? AND site_code = ? FOR UPDATE",
                String.class, enterCd, siteCode).isEmpty();
    }

    private static CycleGrant grant(ResultSet rs, int n) throws SQLException {
        return new CycleGrant(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                date(rs, 6), date(rs, 7), "Y".equals(rs.getString(8)));
    }

    private static Header header(ResultSet rs, int n) throws SQLException {
        return new Header(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getString(6), rs.getInt(7), longOrNull(rs, 8), rs.getString(9), rs.getString(10), rs.getString(11),
                rs.getLong(12), rs.getString(13), time(rs, 14), rs.getString(15), time(rs, 16), rs.getString(17),
                time(rs, 18));
    }

    private static Date date(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalDate date(ResultSet rs, int i) throws SQLException {
        Date d = rs.getDate(i);
        return d == null ? null : d.toLocalDate();
    }

    private static LocalDateTime time(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toLocalDateTime();
    }

    private static Long longOrNull(ResultSet rs, int i) throws SQLException {
        long v = rs.getLong(i);
        return rs.wasNull() ? null : v;
    }
}
