package com.glassehr.payroll;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 임금명세서 공개(V154 pay_slip_publish)와 직원 열람 기록(pay_slip_view)(#421). 명세서 내용은 급여대장 확정본
 * ({@link PayLedgerStore})을 읽는다. 모든 조회에 법인 조건을 붙인다. 금액 칸 없음.
 */
@Repository
public class PaySlipStore {

    private final JdbcTemplate jdbc;

    public PaySlipStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 차수의 공개 한 줄. 취소했으면 canceledAt 이 있다. */
    public record Publish(long runId, int confirmNo, LocalDateTime publishAt, String publishedBy,
            LocalDateTime publishedAt, String canceledBy, LocalDateTime canceledAt) {
        boolean active() {
            return canceledAt == null;
        }
    }

    /** 사원 한 명의 열람 기록. */
    public record View(long empId, LocalDateTime firstViewedAt, LocalDateTime lastViewedAt, int viewCount) {
    }

    /** 직원에게 보이는 명세서 목록 한 줄(금액 없음). */
    public record Visible(long runId, YearMonth payMonth, String runKind, String runName, LocalDate payDate,
            int confirmNo) {
    }

    public Optional<Publish> find(String enterCd, long runId) {
        return jdbc.query("SELECT run_id, confirm_no, publish_at, published_by, published_at, canceled_by, canceled_at"
                + " FROM pay_slip_publish WHERE enter_cd = ? AND run_id = ?", PaySlipStore::publish, enterCd, runId)
                .stream().findFirst();
    }

    /** 공개(처음이거나 취소 뒤 다시 공개). 취소 기록은 지우고 새 공개로 덮는다. */
    public void publish(String enterCd, long runId, int confirmNo, LocalDateTime publishAt, String actor,
            LocalDateTime now) {
        int n = jdbc.update("UPDATE pay_slip_publish SET confirm_no = ?, publish_at = ?, published_by = ?,"
                + " published_at = ?, canceled_by = NULL, canceled_at = NULL WHERE enter_cd = ? AND run_id = ?",
                confirmNo, Timestamp.valueOf(publishAt), actor, Timestamp.valueOf(now), enterCd, runId);
        if (n == 0) {
            jdbc.update("INSERT INTO pay_slip_publish (enter_cd, run_id, confirm_no, publish_at, published_by,"
                    + " published_at) VALUES (?, ?, ?, ?, ?, ?)", enterCd, runId, confirmNo,
                    Timestamp.valueOf(publishAt), actor, Timestamp.valueOf(now));
        }
    }

    public int cancel(String enterCd, long runId, String actor, LocalDateTime now) {
        return jdbc.update("UPDATE pay_slip_publish SET canceled_by = ?, canceled_at = ? WHERE enter_cd = ?"
                + " AND run_id = ? AND canceled_at IS NULL", actor, Timestamp.valueOf(now), enterCd, runId);
    }

    /**
     * 직원에게 지금 보이는 명세서: 공개(취소 안 함)·공개 시각이 지남·차수가 확정 또는 지급·공개한 확정본이 그 차수의
     * 마지막 확정본·그 확정본에 본인이 있음. 귀속월 최신순.
     */
    public List<Visible> visible(String enterCd, long empId, LocalDateTime now, int limit) {
        return jdbc.query("SELECT p.run_id, c.pay_month, c.run_kind, c.run_name, c.pay_date, p.confirm_no"
                + " FROM pay_slip_publish p"
                + " JOIN pay_run r ON r.enter_cd = p.enter_cd AND r.run_id = p.run_id"
                + " JOIN pay_ledger_confirm c ON c.enter_cd = p.enter_cd AND c.run_id = p.run_id"
                + " AND c.confirm_no = p.confirm_no"
                + " JOIN pay_ledger_emp e ON e.enter_cd = p.enter_cd AND e.run_id = p.run_id"
                + " AND e.confirm_no = p.confirm_no AND e.emp_id = ?"
                + " WHERE p.enter_cd = ? AND p.canceled_at IS NULL AND p.publish_at <= ?"
                + " AND r.stage IN ('CONFIRMED', 'PAID')"
                + " AND p.confirm_no = (SELECT MAX(x.confirm_no) FROM pay_ledger_confirm x"
                + " WHERE x.enter_cd = p.enter_cd AND x.run_id = p.run_id)"
                + " ORDER BY c.pay_month DESC, c.pay_date DESC, p.run_id DESC FETCH FIRST " + limit + " ROWS ONLY",
                (rs, i) -> new Visible(rs.getLong(1), YearMonth.parse(rs.getString(2), PayRunStore.YYYYMM),
                        rs.getString(3), rs.getString(4), rs.getDate(5).toLocalDate(), rs.getInt(6)),
                empId, enterCd, Timestamp.valueOf(now));
    }

    /** 열람 기록(처음이면 넣고, 있으면 마지막 시각·횟수를 올린다). */
    public void recordView(String enterCd, long runId, long empId, LocalDateTime now) {
        int n = jdbc.update("UPDATE pay_slip_view SET last_viewed_at = ?, view_count = view_count + 1"
                + " WHERE enter_cd = ? AND run_id = ? AND emp_id = ?", Timestamp.valueOf(now), enterCd, runId, empId);
        if (n == 0) {
            jdbc.update("INSERT INTO pay_slip_view (enter_cd, run_id, emp_id, first_viewed_at, last_viewed_at)"
                    + " VALUES (?, ?, ?, ?, ?)", enterCd, runId, empId, Timestamp.valueOf(now), Timestamp.valueOf(now));
        }
    }

    public List<View> views(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, first_viewed_at, last_viewed_at, view_count FROM pay_slip_view"
                + " WHERE enter_cd = ? AND run_id = ?", (rs, i) -> new View(rs.getLong(1),
                        rs.getTimestamp(2).toLocalDateTime(), rs.getTimestamp(3).toLocalDateTime(), rs.getInt(4)),
                enterCd, runId);
    }

    /** 법인 이름(명세서 PDF 의 회사 이름). */
    public String enterName(String enterCd) {
        return jdbc.queryForList("SELECT enter_name FROM enter_company WHERE enter_cd = ?", String.class, enterCd)
                .stream().findFirst().orElse(enterCd);
    }

    private static Publish publish(ResultSet rs, int i) throws SQLException {
        Timestamp canceled = rs.getTimestamp(7);
        return new Publish(rs.getLong(1), rs.getInt(2), rs.getTimestamp(3).toLocalDateTime(), rs.getString(4),
                rs.getTimestamp(5).toLocalDateTime(), rs.getString(6),
                canceled == null ? null : canceled.toLocalDateTime());
    }
}
