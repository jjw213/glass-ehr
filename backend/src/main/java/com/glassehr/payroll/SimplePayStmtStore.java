package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 근로소득 간이지급명세서(#556, V175) 저장. 모든 SQL 에 세션 법인 조건을 붙인다. 급여 원본은 읽기만 한다
 * (지급 건은 {@link PayPaymentDataService} 가 판정한 것을 사본으로 받는다). 주민번호 원문·암호문은 읽지 않는다.
 */
@Repository
public class SimplePayStmtStore {

    public record Header(long stmtId, String submitterBizNo, String incomeKind, String periodFrom, String periodTo,
            int versionNo, Long parentId, String status, String reason, String diffNote, long lockNo,
            String createdBy, LocalDateTime createdAt, String verifiedBy, LocalDateTime verifiedAt, String closedBy,
            LocalDateTime closedAt) {
    }

    /** 명세서에 넣은 지급 건 사본. stmtMonth = 명세서 지급월, deemed = 12월 지급 의제. 세액 null = 미확인. */
    public record Src(long runId, int confirmNo, long empId, String empNo, String empName, String siteCode,
            Long mapId, String payMonth, LocalDate payDate, LocalDate paidDate, String stmtMonth, boolean deemed,
            long gross, long nontax, long taxable, Long incomeTax, Long localTax) {
    }

    /** 원천세 차이·중복 지급 건을 사람이 확인한 사유. */
    public record Ack(long ackId, String diffKind, long runId, long empId, String reason, String createdBy,
            LocalDateTime createdAt) {
    }

    /** 원천징수이행상황신고서(#555) 최신 버전의 지급 건 사본. 비교용으로 읽기만 한다. */
    public record WhtSrc(long reportId, String siteCode, String status, String periodFrom, String periodTo,
            int versionNo, long runId, long empId, LocalDate payDate, LocalDate paidDate, long gross, long nontax,
            long taxable) {
    }

    /**
     * 소득자 식별·근무 정보. idStatus = OK·MISSING·INVALID(주민번호 원문 없이 등록 여부와 형식 검증 결과만).
     * hireDate·retireDate 는 사원 원본.
     */
    public record EmpInfo(long empId, String idStatus, LocalDate hireDate, LocalDate retireDate) {
    }

    private final JdbcTemplate jdbc;

    public SimplePayStmtStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static final String HEAD_COLS = "s.stmt_id, s.submitter_biz_no, s.income_kind, s.period_from, s.period_to,"
            + " s.version_no, s.parent_id, s.status, s.reason, s.diff_note, s.lock_no, s.created_by, s.created_at,"
            + " s.verified_by, s.verified_at, s.closed_by, s.closed_at FROM pay_sps_stmt s";

    /** 기간 [fromYm, toYm] 과 겹치는 명세서(모든 버전). */
    public List<Header> headers(String enterCd, String fromYm, String toYm) {
        return jdbc.query("SELECT " + HEAD_COLS + " WHERE s.enter_cd = ? AND s.period_to >= ? AND s.period_from <= ?"
                + " ORDER BY s.period_from, s.submitter_biz_no, s.version_no", SimplePayStmtStore::header, enterCd,
                fromYm, toYm);
    }

    public Header header(String enterCd, long stmtId) {
        return jdbc.query("SELECT " + HEAD_COLS + " WHERE s.enter_cd = ? AND s.stmt_id = ?", SimplePayStmtStore::header,
                enterCd, stmtId).stream().findFirst().orElse(null);
    }

    /** 같은 제출자·소득 구분에서 기간이 겹치는 명세서(모든 버전). */
    public List<Header> overlapping(String enterCd, String submitterBizNo, String incomeKind, String fromYm,
            String toYm) {
        return jdbc.query("SELECT " + HEAD_COLS + " WHERE s.enter_cd = ? AND s.submitter_biz_no = ?"
                + " AND s.income_kind = ? AND s.period_to >= ? AND s.period_from <= ? ORDER BY s.version_no",
                SimplePayStmtStore::header, enterCd, submitterBizNo, incomeKind, fromYm, toYm);
    }

    public long insert(String enterCd, String submitterBizNo, String incomeKind, String fromYm, String toYm,
            int versionNo, Long parentId, String reason, String diffNote, String actor) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO pay_sps_stmt (enter_cd, submitter_biz_no, income_kind,"
                    + " period_from, period_to, version_no, parent_id, status, reason, created_by, diff_note)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, 'DRAFT', ?, ?, ?)", new String[] {"stmt_id"});
            ps.setString(1, enterCd);
            ps.setString(2, submitterBizNo);
            ps.setString(3, incomeKind);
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

    /** 편집: 마감 전이고 화면이 본 lock_no 와 같을 때만 DRAFT 로 되돌리고 lock_no 를 올린다. 0 이면 오래된 화면. */
    public int touchDraft(String enterCd, long stmtId, long lockNo, String diffNote, String actor) {
        return jdbc.update("UPDATE pay_sps_stmt SET status = 'DRAFT', verified_by = NULL, verified_at = NULL,"
                + " diff_note = NVL(?, diff_note), lock_no = lock_no + 1, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND stmt_id = ? AND lock_no = ? AND status <> 'CLOSED'",
                new SqlParameterValue(java.sql.Types.VARCHAR, diffNote), actor, enterCd, stmtId, lockNo);
    }

    public int markVerified(String enterCd, long stmtId, long lockNo, String actor) {
        return jdbc.update("UPDATE pay_sps_stmt SET status = 'VERIFIED', verified_by = ?, verified_at = SYSTIMESTAMP,"
                + " lock_no = lock_no + 1 WHERE enter_cd = ? AND stmt_id = ? AND lock_no = ? AND status = 'DRAFT'",
                actor, enterCd, stmtId, lockNo);
    }

    public int markClosed(String enterCd, long stmtId, long lockNo, String actor) {
        return jdbc.update("UPDATE pay_sps_stmt SET status = 'CLOSED', closed_by = ?, closed_at = SYSTIMESTAMP,"
                + " lock_no = lock_no + 1 WHERE enter_cd = ? AND stmt_id = ? AND lock_no = ? AND status = 'VERIFIED'",
                actor, enterCd, stmtId, lockNo);
    }

    public List<Src> sources(String enterCd, long stmtId) {
        return jdbc.query("SELECT x.run_id, x.confirm_no, x.emp_id, e.emp_no, e.emp_name, x.site_code, x.map_id,"
                + " x.pay_month, x.pay_date, x.paid_date, x.stmt_month, x.deemed_yn, x.gross, x.nontax, x.taxable,"
                + " x.income_tax, x.local_tax FROM pay_sps_stmt_src x"
                + " LEFT JOIN pay_ledger_emp e ON e.enter_cd = x.enter_cd AND e.run_id = x.run_id"
                + "  AND e.confirm_no = x.confirm_no AND e.emp_id = x.emp_id"
                + " WHERE x.enter_cd = ? AND x.stmt_id = ? ORDER BY e.emp_no, x.stmt_month, x.run_id",
                (rs, n) -> new Src(rs.getLong(1), rs.getInt(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), longOrNull(rs, 7), rs.getString(8), date(rs, 9), date(rs, 10),
                        rs.getString(11), "Y".equals(rs.getString(12)), rs.getLong(13), rs.getLong(14),
                        rs.getLong(15), longOrNull(rs, 16), longOrNull(rs, 17)), enterCd, stmtId);
    }

    public void replaceSources(String enterCd, long stmtId, List<Src> rows) {
        jdbc.update("DELETE FROM pay_sps_stmt_src WHERE enter_cd = ? AND stmt_id = ?", enterCd, stmtId);
        jdbc.batchUpdate("INSERT INTO pay_sps_stmt_src (enter_cd, stmt_id, run_id, confirm_no, emp_id, site_code,"
                + " map_id, pay_month, pay_date, paid_date, stmt_month, deemed_yn, gross, nontax, taxable, income_tax,"
                + " local_tax) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                rows.stream().map(s -> new Object[] {enterCd, stmtId, s.runId(), s.confirmNo(), s.empId(),
                        s.siteCode(), s.mapId(), s.payMonth(), date(s.payDate()), date(s.paidDate()), s.stmtMonth(),
                        s.deemed() ? "Y" : "N", s.gross(), s.nontax(), s.taxable(), s.incomeTax(), s.localTax()})
                        .toList());
    }

    public List<Ack> acks(String enterCd, long stmtId) {
        return jdbc.query("SELECT ack_id, diff_kind, run_id, emp_id, reason, created_by, created_at FROM pay_sps_stmt_ack"
                + " WHERE enter_cd = ? AND stmt_id = ? ORDER BY ack_id", (rs, n) -> new Ack(rs.getLong(1),
                        rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getString(5), rs.getString(6), time(rs, 7)),
                enterCd, stmtId);
    }

    public void insertAck(String enterCd, long stmtId, String diffKind, long runId, long empId, String reason,
            String actor) {
        jdbc.update("INSERT INTO pay_sps_stmt_ack (enter_cd, stmt_id, diff_kind, run_id, emp_id, reason, created_by)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)", enterCd, stmtId, diffKind, runId, empId, reason, actor);
    }

    public int deleteAck(String enterCd, long stmtId, long ackId) {
        return jdbc.update("DELETE FROM pay_sps_stmt_ack WHERE enter_cd = ? AND stmt_id = ? AND ack_id = ?", enterCd,
                stmtId, ackId);
    }

    /** 재생성 새 버전: 이전 본의 확인 사유를 이어받는다(같은 차이가 남아 있을 때만 다시 맞는다). */
    public void copyAcks(String enterCd, long fromStmtId, long toStmtId, String actor) {
        jdbc.update("INSERT INTO pay_sps_stmt_ack (enter_cd, stmt_id, diff_kind, run_id, emp_id, reason, created_by)"
                + " SELECT enter_cd, ?, diff_kind, run_id, emp_id, reason, ? FROM pay_sps_stmt_ack"
                + " WHERE enter_cd = ? AND stmt_id = ?", toStmtId, actor, enterCd, fromStmtId);
    }

    /**
     * 원천징수이행상황신고서(#555) 가운데 사업장·기간별 최신 버전이고 기간이 [fromYm, toYm] 과 겹치는 것의 지급 건.
     * 같은 확정 급여를 읽은 원천세 집계와 지급 건별로 비교하는 데만 쓴다. 수기 지급 원장(#561)의 일용·사업·기타소득 건
     * (income_kind &lt;&gt; 'EARNED')은 근로소득 간이지급명세서 대상이 아니므로 읽지 않는다.
     */
    public List<WhtSrc> whtSources(String enterCd, String fromYm, String toYm) {
        return jdbc.query("SELECT r.report_id, r.site_code, r.status, r.period_from, r.period_to, r.version_no,"
                + " x.run_id, x.emp_id, x.pay_date, x.paid_date, x.gross, x.nontax, x.taxable"
                + " FROM pay_wht_report r JOIN pay_wht_report_src x ON x.enter_cd = r.enter_cd AND x.report_id = r.report_id"
                + " WHERE r.enter_cd = ? AND r.period_to >= ? AND r.period_from <= ? AND x.income_kind = 'EARNED'"
                + " AND r.version_no = (SELECT MAX(v.version_no) FROM pay_wht_report v WHERE v.enter_cd = r.enter_cd"
                + "  AND v.site_code = r.site_code AND v.period_from = r.period_from AND v.period_to = r.period_to)"
                + " ORDER BY r.period_from, r.site_code, x.run_id, x.emp_id",
                (rs, n) -> new WhtSrc(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getInt(6), rs.getLong(7), rs.getLong(8), date(rs, 9), date(rs, 10),
                        rs.getLong(11), rs.getLong(12), rs.getLong(13)), enterCd, fromYm, toYm);
    }

    /** 소득자 식별·근무 정보. 주민번호는 원문·암호문을 읽지 않고 등록·검증 상태만 본다. */
    public List<EmpInfo> empInfos(String enterCd, Collection<Long> empIds) {
        List<EmpInfo> out = new ArrayList<>();
        List<Long> ids = List.copyOf(empIds);
        for (int i = 0; i < ids.size(); i += 500) {
            List<Long> part = ids.subList(i, Math.min(ids.size(), i + 500));
            String in = String.join(",", part.stream().map(x -> "?").toList());
            List<Object> args = new ArrayList<>();
            args.add(enterCd);
            args.addAll(part);
            out.addAll(jdbc.query(EMP_INFO_SQL + " AND e.emp_id IN (" + in + ")",
                    (rs, n) -> new EmpInfo(rs.getLong(1), rs.getString(2), date(rs, 3), date(rs, 4)),
                    args.toArray()));
        }
        return out;
    }

    /**
     * 주민번호는 emp_rrn 행 유무(InsuranceReportService 와 같은 판정)와 가린 값 앞 6자리(생년월일)의 월·일 범위만 본다.
     * 원문 복호화·검증번호 계산은 하지 않는다(docs/rrn-design.md, Rrn 은 형식만 검사).
     */
    static final String EMP_INFO_SQL = "SELECT e.emp_id, CASE WHEN t.emp_id IS NULL THEN 'MISSING'"
            + " WHEN t.rrn_enc IS NULL OR NOT REGEXP_LIKE(t.rrn_masked, '^[0-9]{6}-') THEN 'INVALID'"
            + " WHEN TO_NUMBER(SUBSTR(t.rrn_masked, 3, 2)) NOT BETWEEN 1 AND 12"
            + "  OR TO_NUMBER(SUBSTR(t.rrn_masked, 5, 2)) NOT BETWEEN 1 AND 31 THEN 'INVALID' ELSE 'OK' END,"
            + " e.hire_date, e.retire_date FROM employee e"
            + " LEFT JOIN emp_rrn t ON t.enter_cd = e.enter_cd AND t.emp_id = e.emp_id WHERE e.enter_cd = ?";

    /** 제출자(지급자 매핑의 제출자 사업자등록번호) 행을 잠가 같은 제출자의 작성·마감을 직렬화한다. 매핑이 없으면 false. */
    public boolean lockSubmitter(String enterCd, String submitterBizNo) {
        return !jdbc.queryForList("SELECT map_id FROM pay_payer_map WHERE enter_cd = ? AND submitter_biz_no = ?"
                + " FOR UPDATE", Long.class, enterCd, submitterBizNo).isEmpty();
    }

    private static Header header(ResultSet rs, int n) throws SQLException {
        return new Header(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getInt(6), longOrNull(rs, 7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getLong(11),
                rs.getString(12), time(rs, 13), rs.getString(14), time(rs, 15), rs.getString(16), time(rs, 17));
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
