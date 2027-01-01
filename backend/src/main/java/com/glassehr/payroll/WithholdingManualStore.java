package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 일용·사업·기타소득 수기 지급 원장(#561) 저장. 모든 SQL 에 세션 법인 조건을 붙인다. 사원 원본은 이름·사번만 읽는다.
 * 주민번호·계좌는 읽지 않는다.
 */
@Repository
public class WithholdingManualStore {

    /** 원장 한 개정. entryNo = 원장 건 ID, revNo = 개정번호. */
    public record Entry(long entryId, long entryNo, int revNo, Long parentId, String status, String siteCode,
            long empId, String empNo, String empName, String incomeKind, String incomeDetail, String payMonth,
            LocalDate payDate, LocalDate withholdDate, long gross, long nontax, long taxable, long incomeTax,
            long localTax, String evidenceRef, String evidenceKey, String reason, long lockNo, String createdBy,
            String approvedBy, String canceledBy, String cancelReason) {
    }

    private static final String COLS = "m.entry_id, m.entry_no, m.rev_no, m.parent_id, m.status, m.site_code, m.emp_id,"
            + " e.emp_no, e.emp_name, m.income_kind, m.income_detail, m.pay_month, m.pay_date, m.withhold_date, m.gross,"
            + " m.nontax, m.taxable, m.income_tax, m.local_tax, m.evidence_ref, m.evidence_key, m.reason, m.lock_no,"
            + " m.created_by, m.approved_by, m.canceled_by, m.cancel_reason"
            + " FROM pay_wht_manual m JOIN employee e ON e.enter_cd = m.enter_cd AND e.emp_id = m.emp_id";

    private final JdbcTemplate jdbc;

    public WithholdingManualStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 지급일이 [from, to] 인 건의 최신 개정(건마다 rev_no 최댓값). */
    public List<Entry> latest(String enterCd, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT " + COLS + " WHERE m.enter_cd = ? AND m.pay_date BETWEEN ? AND ?"
                + " AND m.rev_no = (SELECT MAX(x.rev_no) FROM pay_wht_manual x WHERE x.enter_cd = m.enter_cd"
                + "  AND x.entry_no = m.entry_no) ORDER BY m.pay_date, m.entry_no",
                this::map, enterCd, Date.valueOf(from), Date.valueOf(to));
    }

    /** 유효한 승인본(APPROVED)만. 공통 지급 자료로 변환할 대상. siteCode 가 null 이면 전체 사업장. */
    public List<Entry> approved(String enterCd, LocalDate from, LocalDate to, String siteCode) {
        String sql = "SELECT " + COLS + " WHERE m.enter_cd = ? AND m.status = 'APPROVED' AND m.pay_date BETWEEN ? AND ?"
                + (siteCode == null ? "" : " AND m.site_code = ?") + " ORDER BY m.pay_date, m.entry_no";
        return siteCode == null ? jdbc.query(sql, this::map, enterCd, Date.valueOf(from), Date.valueOf(to))
                : jdbc.query(sql, this::map, enterCd, Date.valueOf(from), Date.valueOf(to), siteCode);
    }

    public Entry find(String enterCd, long entryId) {
        List<Entry> l = jdbc.query("SELECT " + COLS + " WHERE m.enter_cd = ? AND m.entry_id = ?", this::map, enterCd,
                entryId);
        return l.isEmpty() ? null : l.get(0);
    }

    public List<Entry> history(String enterCd, long entryNo) {
        return jdbc.query("SELECT " + COLS + " WHERE m.enter_cd = ? AND m.entry_no = ? ORDER BY m.rev_no", this::map,
                enterCd, entryNo);
    }

    /** 살아 있는(작성·승인) 개정 중 같은 증빙 키. */
    public List<Entry> activeByEvidence(String enterCd, String evidenceKey) {
        return jdbc.query("SELECT " + COLS + " WHERE m.enter_cd = ? AND m.evidence_key = ?"
                + " AND m.status IN ('DRAFT', 'APPROVED')", this::map, enterCd, evidenceKey);
    }

    /** 법인 행을 잠가 중복 검사·건 번호 발급·상태 변경을 한 줄로 세운다. */
    public void lockTenant(String enterCd) {
        jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    public boolean empExists(String enterCd, long empId) {
        return !jdbc.queryForList("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_id = ?", Long.class, enterCd,
                empId).isEmpty();
    }

    public boolean siteExists(String enterCd, String siteCode) {
        return !jdbc.queryForList("SELECT site_code FROM biz_site WHERE enter_cd = ? AND site_code = ?", String.class,
                enterCd, siteCode).isEmpty();
    }

    public long nextEntryNo(String enterCd) {
        Long max = jdbc.queryForObject("SELECT MAX(entry_no) FROM pay_wht_manual WHERE enter_cd = ?", Long.class,
                enterCd);
        return max == null ? 1 : max + 1;
    }

    /** 새 개정(DRAFT). 생성된 entry_id 를 돌려준다. */
    public long insert(String enterCd, Entry e, String actor) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO pay_wht_manual (enter_cd, entry_no, rev_no, parent_id, status,"
                    + " site_code, emp_id, income_kind, income_detail, pay_month, pay_date, withhold_date, gross, nontax,"
                    + " taxable, income_tax, local_tax, evidence_ref, evidence_key, reason, created_by)"
                    + " VALUES (?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] {"entry_id"});
            int i = 1;
            ps.setString(i++, enterCd);
            ps.setLong(i++, e.entryNo());
            ps.setInt(i++, e.revNo());
            ps.setObject(i++, e.parentId());
            i = fill(ps, i, e);
            ps.setString(i++, e.reason());
            ps.setString(i, actor);
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    /** 작성 중(DRAFT) 개정 내용 수정. lock_no 가 맞을 때만 바꾸고 1 증가. */
    public int updateDraft(String enterCd, Entry e, long lockNo, String actor) {
        return jdbc.update(con -> {
            var ps = con.prepareStatement("UPDATE pay_wht_manual SET site_code = ?, emp_id = ?, income_kind = ?,"
                    + " income_detail = ?, pay_month = ?, pay_date = ?, withhold_date = ?, gross = ?, nontax = ?,"
                    + " taxable = ?, income_tax = ?, local_tax = ?, evidence_ref = ?, evidence_key = ?, reason = ?,"
                    + " lock_no = lock_no + 1, updated_by = ?, updated_at = SYSTIMESTAMP"
                    + " WHERE enter_cd = ? AND entry_id = ? AND status = 'DRAFT' AND lock_no = ?");
            int i = fill(ps, 1, e);
            ps.setString(i++, e.reason());
            ps.setString(i++, actor);
            ps.setString(i++, enterCd);
            ps.setLong(i++, e.entryId());
            ps.setLong(i, lockNo);
            return ps;
        });
    }

    public int approve(String enterCd, long entryId, long lockNo, String actor) {
        return jdbc.update("UPDATE pay_wht_manual SET status = 'APPROVED', approved_by = ?, approved_at = SYSTIMESTAMP,"
                + " lock_no = lock_no + 1 WHERE enter_cd = ? AND entry_id = ? AND status = 'DRAFT' AND lock_no = ?",
                actor, enterCd, entryId, lockNo);
    }

    /** 새 개정 승인 시 이전 승인본을 닫는다. */
    public int supersede(String enterCd, long entryId, String actor) {
        return jdbc.update("UPDATE pay_wht_manual SET status = 'SUPERSEDED', lock_no = lock_no + 1, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND entry_id = ? AND status = 'APPROVED'",
                actor, enterCd, entryId);
    }

    public int cancel(String enterCd, long entryId, long lockNo, String reason, String actor) {
        return jdbc.update("UPDATE pay_wht_manual SET status = 'CANCELED', canceled_by = ?, canceled_at = SYSTIMESTAMP,"
                + " cancel_reason = ?, lock_no = lock_no + 1 WHERE enter_cd = ? AND entry_id = ?"
                + " AND status IN ('DRAFT', 'APPROVED') AND lock_no = ?", actor, reason, enterCd, entryId, lockNo);
    }

    private static int fill(java.sql.PreparedStatement ps, int i, Entry e) throws SQLException {
        ps.setString(i++, e.siteCode());
        ps.setLong(i++, e.empId());
        ps.setString(i++, e.incomeKind());
        ps.setString(i++, e.incomeDetail());
        ps.setString(i++, e.payMonth());
        ps.setDate(i++, Date.valueOf(e.payDate()));
        ps.setDate(i++, Date.valueOf(e.withholdDate()));
        ps.setLong(i++, e.gross());
        ps.setLong(i++, e.nontax());
        ps.setLong(i++, e.taxable());
        ps.setLong(i++, e.incomeTax());
        ps.setLong(i++, e.localTax());
        ps.setString(i++, e.evidenceRef());
        ps.setString(i++, e.evidenceKey());
        return i;
    }

    private Entry map(ResultSet rs, int n) throws SQLException {
        long parent = rs.getLong(4);
        Long parentId = rs.wasNull() ? null : parent;
        return new Entry(rs.getLong(1), rs.getLong(2), rs.getInt(3), parentId, rs.getString(5), rs.getString(6),
                rs.getLong(7), rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12),
                rs.getDate(13).toLocalDate(), rs.getDate(14).toLocalDate(), rs.getLong(15), rs.getLong(16),
                rs.getLong(17), rs.getLong(18), rs.getLong(19), rs.getString(20), rs.getString(21), rs.getString(22),
                rs.getLong(23), rs.getString(24), rs.getString(25), rs.getString(26), rs.getString(27));
    }
}
