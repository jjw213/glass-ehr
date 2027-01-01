package com.glassehr.payroll;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 급여 차수 사원별 항목 금액 조정(pay_run_adjust, V169). 다시 계산해도 계산값 대신 이 금액을 쓴다. */
@Repository
public class PayRunAdjustStore {

    public record Row(long empId, String itemCode, long amount, String reason, String createdBy, LocalDateTime createdAt) {
    }

    private final JdbcTemplate jdbc;

    public PayRunAdjustStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Row> list(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, item_code, amount, reason, created_by, created_at FROM pay_run_adjust"
                + " WHERE enter_cd = ? AND run_id = ? ORDER BY emp_id, item_code", (rs, n) -> {
                    Timestamp at = rs.getTimestamp(6);
                    return new Row(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                            at == null ? null : at.toLocalDateTime());
                }, enterCd, runId);
    }

    /** 있으면 바꾸고 없으면 넣는다(사원·항목당 하나). */
    public void upsert(String enterCd, long runId, long empId, String itemCode, long amount, String reason, String actor) {
        int n = jdbc.update("UPDATE pay_run_adjust SET amount = ?, reason = ?, created_by = ?, created_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND run_id = ? AND emp_id = ? AND item_code = ?",
                amount, reason, actor, enterCd, runId, empId, itemCode);
        if (n == 0) {
            jdbc.update("INSERT INTO pay_run_adjust (enter_cd, run_id, emp_id, item_code, amount, reason, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?)", enterCd, runId, empId, itemCode, amount, reason, actor);
        }
    }

    public int delete(String enterCd, long runId, long empId, String itemCode) {
        return jdbc.update("DELETE FROM pay_run_adjust WHERE enter_cd = ? AND run_id = ? AND emp_id = ? AND item_code = ?",
                enterCd, runId, empId, itemCode);
    }
}
