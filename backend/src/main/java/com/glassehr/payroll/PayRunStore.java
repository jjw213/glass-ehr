package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** pay_setting·pay_run·pay_run_hist·pay_run_target(V131) 읽기·쓰기. 모든 조회에 법인 조건을 붙인다. 금액 없음. */
@Repository
public class PayRunStore {

    static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");
    private static final String COLUMNS = "run_id, pay_month, run_seq, run_kind, run_name, pay_date, calc_mode, stage,"
            + " target_rule, targets_loaded_at";

    private final JdbcTemplate jdbc;

    public PayRunStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 차수 한 행. targetRule 은 대상자 조건 JSON(공통 target 부품 저장 형식), 없으면 null(귀속월 재직자 전체). */
    public record Run(long runId, YearMonth payMonth, int runSeq, String runKind, String runName, LocalDate payDate,
            String calcMode, String stage, String targetRule, LocalDateTime targetsLoadedAt) {
    }

    /** 고정한 대상자 한 명. 금액·계좌 없음. */
    public record Target(long empId, LocalDate hireDate, LocalDate retireDate, boolean joined, boolean retired,
            boolean onLeave) {
    }

    public record Hist(String action, String fromStage, String toStage, String reason, String actorLoginId,
            LocalDateTime actedAt) {
    }

    public Optional<YearMonth> startMonth(String enterCd) {
        return jdbc.queryForList("SELECT start_month FROM pay_setting WHERE enter_cd = ?", String.class, enterCd)
                .stream().findFirst().map(s -> YearMonth.parse(s, YYYYMM));
    }

    public void saveStartMonth(String enterCd, YearMonth month, String actor) {
        String m = month.format(YYYYMM);
        int n = jdbc.update("UPDATE pay_setting SET start_month = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ?", m, actor, enterCd);
        if (n == 0) {
            jdbc.update("INSERT INTO pay_setting (enter_cd, start_month, updated_by) VALUES (?, ?, ?)", enterCd, m,
                    actor);
        }
    }

    /** 법인 행을 잠가 같은 법인의 차수 만들기·시작 월 변경을 줄 세운다(순번·정기 하나 검사). */
    public void lockEnter(String enterCd) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    public List<Run> list(String enterCd, YearMonth from, YearMonth to) {
        return jdbc.query("SELECT " + COLUMNS + " FROM pay_run WHERE enter_cd = ? AND pay_month BETWEEN ? AND ?"
                + " ORDER BY pay_month DESC, run_seq", PayRunStore::map, enterCd, from.format(YYYYMM),
                to.format(YYYYMM));
    }

    public Optional<Run> find(String enterCd, long runId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM pay_run WHERE enter_cd = ? AND run_id = ?", PayRunStore::map,
                enterCd, runId).stream().findFirst();
    }

    public Optional<Run> lock(String enterCd, long runId) {
        return jdbc.query("SELECT " + COLUMNS + " FROM pay_run WHERE enter_cd = ? AND run_id = ? FOR UPDATE",
                PayRunStore::map, enterCd, runId).stream().findFirst();
    }

    public Optional<Run> regular(String enterCd, YearMonth month) {
        return jdbc.query("SELECT " + COLUMNS + " FROM pay_run WHERE enter_cd = ? AND pay_month = ?"
                + " AND run_kind = 'REGULAR'", PayRunStore::map, enterCd, month.format(YYYYMM)).stream().findFirst();
    }

    public int nextSeq(String enterCd, YearMonth month) {
        Integer max = jdbc.queryForObject("SELECT MAX(run_seq) FROM pay_run WHERE enter_cd = ? AND pay_month = ?",
                Integer.class, enterCd, month.format(YYYYMM));
        return max == null ? 1 : max + 1;
    }

    public long insert(String enterCd, Run r, String actor) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name,"
                    + " pay_date, calc_mode, stage, target_rule, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] {"run_id"});
            ps.setString(1, enterCd);
            ps.setString(2, r.payMonth().format(YYYYMM));
            ps.setInt(3, r.runSeq());
            ps.setString(4, r.runKind());
            ps.setString(5, r.runName());
            ps.setDate(6, Date.valueOf(r.payDate()));
            ps.setString(7, r.calcMode());
            ps.setString(8, r.stage());
            ps.setString(9, r.targetRule());
            ps.setString(10, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    /** 이름·지급일·대상자 조건 수정. 조건이 바뀌면 부르는 쪽이 명단을 다시 불러온다. */
    public void update(String enterCd, long runId, String runName, LocalDate payDate, String targetRule,
            String actor) {
        jdbc.update("UPDATE pay_run SET run_name = ?, pay_date = ?, target_rule = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND run_id = ?", runName, Date.valueOf(payDate),
                targetRule, actor, enterCd, runId);
    }

    public void setMode(String enterCd, long id, String mode, Long batch, Integer differences, String actor) {
        jdbc.update("UPDATE pay_run SET calc_mode=?, ext_batch_id=?, ext_diff_count=?, updated_by=?, updated_at=SYSTIMESTAMP"
                + " WHERE enter_cd=? AND run_id=?", mode, new org.springframework.jdbc.core.SqlParameterValue(
                        java.sql.Types.NUMERIC, batch), new org.springframework.jdbc.core.SqlParameterValue(
                        java.sql.Types.NUMERIC, differences), actor, enterCd, id);
    }

    public Long externalBatch(String enterCd, long id) {
        return jdbc.queryForObject("SELECT ext_batch_id FROM pay_run WHERE enter_cd=? AND run_id=?",
                Long.class, enterCd, id);
    }

    public void delete(String enterCd, long runId) {
        // 재반영으로 전부 교체된 건도 APPLIED로 남는다. 활성 내역이 없는 건만 지우면 상세는 V167 외래 키로 함께 지워진다.
        jdbc.update("""
                DELETE FROM pay_retro_batch b
                WHERE b.enter_cd = ? AND b.run_id = ?
                  AND NOT EXISTS (SELECT 1 FROM pay_retro_line l
                                  WHERE l.enter_cd = b.enter_cd AND l.batch_id = b.batch_id AND l.status = 'ACTIVE')
                """, enterCd, runId);
        jdbc.update("DELETE FROM pay_run WHERE enter_cd = ? AND run_id = ?", enterCd, runId);
    }

    public void setStage(String enterCd, long runId, String stage, String actor) {
        jdbc.update("UPDATE pay_run SET stage = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND run_id = ?", stage, actor, enterCd, runId);
    }

    /** 귀속월 정기 차수 단계를 급여 월 단계에 맞춘다(정기 차수가 없으면 아무것도 하지 않는다). */
    public void syncRegularStage(String enterCd, YearMonth month, String stage, String actor) {
        if ("INPUT".equals(stage)) {
            // 이월·회수가 들어간 계산을 취소하면 변경된 공제와 해당 원장 행을 함께 폐기한다.
            jdbc.update("""
                    DELETE FROM pay_result p WHERE p.enter_cd=? AND p.run_id IN (
                        SELECT r.run_id FROM pay_run r JOIN pay_ins_settlement s
                        ON s.enter_cd=r.enter_cd AND s.run_id=r.run_id
                        WHERE r.enter_cd=? AND r.pay_month=? AND r.run_kind='REGULAR' AND s.source_kind='DEDUCT')
                    """, enterCd, enterCd, month.format(YYYYMM));
        }
        jdbc.update("UPDATE pay_run SET stage = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND pay_month = ? AND run_kind = 'REGULAR'", stage, actor, enterCd,
                month.format(YYYYMM));
    }

    // 정산 차수의 확정·취소를 같은 법인 안에서 직렬화한다. 이미 확정한 후속 정산은 그 차수부터 되돌린다.
    void checkSettlementOrder(String enterCd, YearMonth month, boolean confirming) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd=? FOR UPDATE", String.class, enterCd);
        if (confirming) {
            Integer missing = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM pay_run r
                    JOIN pay_result t ON t.enter_cd=r.enter_cd AND t.run_id=r.run_id
                    JOIN pay_ins_installment_plan p ON p.enter_cd=t.enter_cd AND p.emp_id=t.emp_id
                         AND p.due_month=TO_DATE(r.pay_month||'01','YYYYMMDD') AND p.source_kind IN ('GENERAL','ANNUAL')
                    WHERE r.enter_cd=? AND r.pay_month=? AND r.run_kind='REGULAR' AND r.calc_mode='INTERNAL'
                      AND NOT EXISTS (SELECT 1 FROM pay_ins_settlement s WHERE s.enter_cd=r.enter_cd AND s.run_id=r.run_id
                          AND s.source_kind=p.source_kind AND s.source_id=p.source_id AND s.installment_no=p.installment_no)
                    """, Integer.class, enterCd, month.format(YYYYMM));
            if (missing != null && missing > 0)
                throw PayrollInputException.conflict("반영되지 않은 보험 정산 일정이 있어요. 이전 회차부터 다시 계산해 주세요");
        }
        Integer invalid = jdbc.queryForObject("""
                SELECT COUNT(*) FROM pay_ins_settlement s
                JOIN pay_run r ON r.enter_cd=s.enter_cd AND r.run_id=s.run_id
                WHERE s.enter_cd=? AND r.pay_month=? AND r.run_kind='REGULAR' AND (
                    EXISTS (SELECT 1 FROM pay_ins_settlement_balance b
                         WHERE b.enter_cd=s.enter_cd AND b.emp_id=s.emp_id AND b.source_kind=s.source_kind
                         AND b.source_id=s.source_id AND b.insurance=s.insurance AND b.payer=s.payer
                         AND b.pay_month>r.pay_month)
                    OR (?=1 AND s.opening_balance <> (SELECT NVL(SUM(b.principal-b.applied),0)
                         FROM pay_ins_settlement_balance b WHERE b.enter_cd=s.enter_cd AND b.emp_id=s.emp_id
                         AND b.source_kind=s.source_kind AND b.source_id=s.source_id AND b.insurance=s.insurance
                         AND b.payer=s.payer AND b.pay_month<r.pay_month)))
                """, Integer.class, enterCd, month.format(YYYYMM), confirming ? 1 : 0);
        // 다른 차수에서 이월을 확정하기 전에 미리 계산해 둔 결과도 다시 계산해야 한다.
        if (confirming && Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT CASE WHEN EXISTS (
                    SELECT 1 FROM pay_run r JOIN pay_result p ON p.enter_cd=r.enter_cd AND p.run_id=r.run_id
                    JOIN pay_ins_settlement_balance b ON b.enter_cd=p.enter_cd AND b.emp_id=p.emp_id
                    WHERE r.enter_cd=? AND r.pay_month=? AND r.run_kind='REGULAR' AND r.calc_mode='INTERNAL'
                      AND b.source_kind='DEDUCT' AND b.pay_month<r.pay_month
                      AND NOT EXISTS (SELECT 1 FROM pay_ins_settlement s WHERE s.enter_cd=p.enter_cd
                          AND s.run_id=p.run_id AND s.emp_id=p.emp_id AND s.source_kind=b.source_kind
                          AND s.source_id=b.source_id AND s.insurance=b.insurance)
                    GROUP BY b.emp_id,b.source_id,b.insurance HAVING SUM(b.principal-b.applied)>0
                ) THEN 1 ELSE 0 END FROM dual
                """, Boolean.class, enterCd, month.format(YYYYMM)))) {
            throw PayrollInputException.conflict("새로 확정된 공제 이월 잔액이 있어요. 다시 계산해 주세요");
        }
        if (invalid != null && invalid > 0) {
            throw PayrollInputException.conflict("정산 잔액이 달라졌어요. 이후 확정 차수를 먼저 되돌리고 귀속월 순서로 다시 계산해 주세요");
        }
    }

    public boolean existsBefore(String enterCd, YearMonth month) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_run WHERE enter_cd = ? AND pay_month < ?",
                Integer.class, enterCd, month.format(YYYYMM));
        return n != null && n > 0;
    }

    /**
     * 그 귀속월에 중간 구독 기초 데이터(올해 누계 또는 최근 임금 기간, V139 #422)가 있는가. 있으면 같은 달을 두 번 세게 되어 차수를 만들지 않는다.
     */
    public boolean openingExists(String enterCd, YearMonth month) {
        Integer n = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM pay_opening_month WHERE enter_cd = ? AND pay_month = ?)"
                + " + (SELECT COUNT(*) FROM pay_opening_wage WHERE enter_cd = ? AND period_from <= ? AND period_to >= ?)"
                + " FROM dual", Integer.class, enterCd, month.format(YYYYMM), enterCd,
                java.sql.Date.valueOf(month.atEndOfMonth()), java.sql.Date.valueOf(month.atDay(1)));
        return n != null && n > 0;
    }

    public void addHist(String enterCd, long runId, String action, String from, String to, String reason,
            String actor, Long actorEmpId) {
        jdbc.update("INSERT INTO pay_run_hist (enter_cd, run_id, action, from_stage, to_stage, reason,"
                + " actor_login_id, actor_emp_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", enterCd, runId, action, from, to,
                reason, actor, actorEmpId);
    }

    public List<Hist> history(String enterCd, long runId) {
        return jdbc.query("SELECT action, from_stage, to_stage, reason, actor_login_id, acted_at FROM pay_run_hist"
                + " WHERE enter_cd = ? AND run_id = ? ORDER BY acted_at DESC, hist_id DESC",
                (rs, i) -> new Hist(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getTimestamp(6).toLocalDateTime()), enterCd, runId);
    }

    public List<Target> targets(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, hire_date, retire_date, joined_yn, retired_yn, on_leave_yn"
                + " FROM pay_run_target WHERE enter_cd = ? AND run_id = ? ORDER BY emp_id",
                (rs, i) -> new Target(rs.getLong(1), rs.getDate(2).toLocalDate(), toLocalDate(rs.getDate(3)),
                        "Y".equals(rs.getString(4)), "Y".equals(rs.getString(5)), "Y".equals(rs.getString(6))),
                enterCd, runId);
    }

    /** 계산 결과는 무효화하되, 계속 포함되는 사원의 조정 기록은 대상자 FK로 삭제되지 않게 한다. */
    public void replaceTargets(String enterCd, long runId, List<Target> targets) {
        jdbc.update("DELETE FROM pay_result WHERE enter_cd = ? AND run_id = ?", enterCd, runId);
        var removed = new HashSet<>(jdbc.queryForList(
                "SELECT emp_id FROM pay_run_target WHERE enter_cd = ? AND run_id = ?", Long.class, enterCd, runId));
        targets.forEach(t -> removed.remove(t.empId()));
        jdbc.batchUpdate("DELETE FROM pay_run_target WHERE enter_cd = ? AND run_id = ? AND emp_id = ?",
                removed, 500, (ps, empId) -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, runId);
                    ps.setLong(3, empId);
                });
        jdbc.batchUpdate("""
                MERGE INTO pay_run_target t
                USING (SELECT ? enter_cd, ? run_id, ? emp_id, ? hire_date, ? retire_date,
                              ? joined_yn, ? retired_yn, ? on_leave_yn FROM dual) s
                ON (t.enter_cd = s.enter_cd AND t.run_id = s.run_id AND t.emp_id = s.emp_id)
                WHEN MATCHED THEN UPDATE SET t.hire_date = s.hire_date, t.retire_date = s.retire_date,
                    t.joined_yn = s.joined_yn, t.retired_yn = s.retired_yn, t.on_leave_yn = s.on_leave_yn
                WHEN NOT MATCHED THEN INSERT (enter_cd, run_id, emp_id, hire_date, retire_date, joined_yn,
                    retired_yn, on_leave_yn) VALUES (s.enter_cd, s.run_id, s.emp_id, s.hire_date, s.retire_date,
                    s.joined_yn, s.retired_yn, s.on_leave_yn)
                """, targets, 500, (ps, t) -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, runId);
                    ps.setLong(3, t.empId());
                    ps.setDate(4, Date.valueOf(t.hireDate()));
                    ps.setDate(5, t.retireDate() == null ? null : Date.valueOf(t.retireDate()));
                    ps.setString(6, t.joined() ? "Y" : "N");
                    ps.setString(7, t.retired() ? "Y" : "N");
                    ps.setString(8, t.onLeave() ? "Y" : "N");
                });
        jdbc.update("UPDATE pay_run SET targets_loaded_at = SYSTIMESTAMP, ext_batch_id = NULL, ext_diff_count = NULL"
                + " WHERE enter_cd = ? AND run_id = ?", enterCd,
                runId);
    }

    private static Run map(ResultSet rs, int i) throws SQLException {
        Timestamp loaded = rs.getTimestamp("targets_loaded_at");
        return new Run(rs.getLong("run_id"), YearMonth.parse(rs.getString("pay_month"), YYYYMM), rs.getInt("run_seq"),
                rs.getString("run_kind"), rs.getString("run_name"), rs.getDate("pay_date").toLocalDate(),
                rs.getString("calc_mode"), rs.getString("stage"), rs.getString("target_rule"),
                loaded == null ? null : loaded.toLocalDateTime());
    }

    private static LocalDate toLocalDate(Date d) {
        return d == null ? null : d.toLocalDate();
    }

    record LeaveCharge(long empId, String insurance, LocalDate start, LocalDate end) {
        boolean covers(LocalDate day) {
            return start != null && !day.isBefore(start) && (end == null || !day.isAfter(end));
        }
    }

    /** 정산분만 있는 행은 제외한다. 장기요양은 건강보험 휴직 처리 기간을 공유한다(V154). */
    List<LeaveCharge> leaveCharges(String enterCd, long runId, YearMonth month) {
        return jdbc.query("""
                SELECT i.emp_id, i.insurance, l.start_date, l.end_date
                FROM pay_result_insurance i
                JOIN pay_run_target t ON t.enter_cd = i.enter_cd AND t.run_id = i.run_id AND t.emp_id = i.emp_id
                LEFT JOIN pay_insurance_leave l ON l.enter_cd = i.enter_cd AND l.emp_id = i.emp_id
                    AND l.insurance = CASE WHEN i.insurance = 'LONG_TERM_CARE' THEN 'HEALTH' ELSE i.insurance END
                    AND l.status = 'ACTIVE' AND l.start_date <= ? AND (l.end_date IS NULL OR l.end_date >= ?)
                WHERE i.enter_cd = ? AND i.run_id = ? AND t.on_leave_yn = 'Y'
                    AND i.premium > 0 AND i.employee_amount > 0 AND i.insurance <> 'INDUSTRIAL_ACCIDENT'
                """, (rs, i) -> new LeaveCharge(rs.getLong(1), rs.getString(2), toLocalDate(rs.getDate(3)),
                toLocalDate(rs.getDate(4))), Date.valueOf(month.atEndOfMonth()), Date.valueOf(month.atDay(1)),
                enterCd, runId);
    }

    List<PayRunService.Check> settlementChecks(String enterCd, long runId) {
        return jdbc.query("""
                SELECT w.warn_code, e.emp_no || ' ' || e.emp_name || ' · ' || w.message
                  FROM pay_result_warning w JOIN employee e ON e.enter_cd=w.enter_cd AND e.emp_id=w.emp_id
                 WHERE w.enter_cd=? AND w.run_id=?
                   AND w.warn_code IN ('ADJUST_BALANCE','LEAVE_BALANCE','LEAVE_SETTLE','LEAVE_NOTICE_DIFF','LEAVE_BASE_MISSING',
                                       'LEAVE_RATE_MISSING','LEAVE_SPLIT_CHECK','LEAVE_PAY_UNKNOWN')
                 ORDER BY e.emp_no,w.seq
                """, (rs, i) -> new PayRunService.Check(rs.getString(1) + "_" + i, "WARN", rs.getString(2)), enterCd, runId);
    }

    /** 이 차수에 계산 결과(pay_result)가 하나라도 있는지. */
    public boolean hasResults(String enterCd, long runId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_result WHERE enter_cd = ? AND run_id = ? AND ROWNUM = 1",
                Integer.class, enterCd, runId);
        return n != null && n > 0;
    }
}
