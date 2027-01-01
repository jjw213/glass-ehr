package com.glassehr.payroll;

import com.glassehr.code.CodeGroups;
import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 휴직 종류별 급여 지급률(pay_leave_rate, V172, #571). 모든 조회에 법인 조건을 붙인다. */
@Repository
public class PayLeaveRateStore {

    /** 규칙 한 건. leaveTypeName 은 공통코드 이름(코드가 지워졌으면 코드 그대로). */
    public record Rule(long ruleId, String leaveTypeCode, String leaveTypeName, String itemCode, BigDecimal ratePct,
            LocalDate effectiveFrom, LocalDate effectiveTo, String memo) {

        public boolean covers(LocalDate day) {
            return !effectiveFrom.isAfter(day) && (effectiveTo == null || !effectiveTo.isBefore(day));
        }

        boolean overlaps(LocalDate from, LocalDate to) {
            return (to == null || !effectiveFrom.isAfter(to)) && (effectiveTo == null || !effectiveTo.isBefore(from));
        }
    }

    /** 휴직 유형 공통코드(인사 모듈 코드를 읽기만). parental = #494 육아휴직 처리방식. */
    public record LeaveType(String code, String name, boolean parental) {
    }

    private static final String SELECT = "SELECT r.rule_id, r.leave_type_code, NVL(c.code_name, r.leave_type_code),"
            + " r.item_code, r.rate_pct, r.effective_from, r.effective_to, r.memo FROM pay_leave_rate r"
            + " LEFT JOIN common_code c ON c.enter_cd = r.enter_cd AND c.group_code = '" + CodeGroups.LEAVE_OF_ABSENCE_TYPE
            + "' AND c.code = r.leave_type_code WHERE r.enter_cd = ?";

    private final JdbcTemplate jdbc;

    public PayLeaveRateStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Rule> list(String enterCd) {
        return jdbc.query(SELECT + " ORDER BY r.leave_type_code, r.item_code, r.effective_from DESC", PayLeaveRateStore::map,
                enterCd);
    }

    public Optional<Rule> find(String enterCd, long ruleId) {
        return jdbc.query(SELECT + " AND r.rule_id = ?", PayLeaveRateStore::map, enterCd, ruleId).stream().findFirst();
    }

    /** 같은 (휴직 유형, 항목) 규칙(겹침 검사용). */
    public List<Rule> forPair(String enterCd, String leaveTypeCode, String itemCode) {
        return jdbc.query(SELECT + " AND r.leave_type_code = ? AND r.item_code = ?", PayLeaveRateStore::map, enterCd,
                leaveTypeCode, itemCode);
    }

    /** 기간 [from, to] 에 하루라도 유효한 규칙(급여 계산용). */
    public List<Rule> rulesOverlapping(String enterCd, LocalDate from, LocalDate to) {
        return jdbc.query(SELECT + " AND r.effective_from <= ? AND (r.effective_to IS NULL OR r.effective_to >= ?)"
                + " ORDER BY r.rule_id", PayLeaveRateStore::map, enterCd, Date.valueOf(to), Date.valueOf(from));
    }

    public List<LeaveType> leaveTypes(String enterCd) {
        return jdbc.query("SELECT code, code_name, process_type FROM common_code WHERE enter_cd = ? AND group_code = ?"
                + " ORDER BY sort_order, code", (rs, n) -> new LeaveType(rs.getString(1), rs.getString(2),
                        InsuranceLeaveService.PARENTAL.equals(rs.getString(3))), enterCd,
                CodeGroups.LEAVE_OF_ABSENCE_TYPE);
    }

    public long insert(String enterCd, Rule r, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var ps = c.prepareStatement("INSERT INTO pay_leave_rate (enter_cd, leave_type_code, item_code, rate_pct,"
                    + " effective_from, effective_to, memo, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] {"rule_id"});
            ps.setString(1, enterCd);
            ps.setString(2, r.leaveTypeCode());
            ps.setString(3, r.itemCode());
            ps.setBigDecimal(4, r.ratePct());
            ps.setDate(5, Date.valueOf(r.effectiveFrom()));
            ps.setDate(6, r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()));
            ps.setString(7, r.memo());
            ps.setString(8, actor);
            return ps;
        }, keys);
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("휴직 지급률 번호를 받지 못했어요");
        }
        return key.longValue();
    }

    public void update(String enterCd, Rule r, String actor) {
        jdbc.update("UPDATE pay_leave_rate SET leave_type_code = ?, item_code = ?, rate_pct = ?, effective_from = ?,"
                + " effective_to = ?, memo = ?, updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND rule_id = ?",
                r.leaveTypeCode(), r.itemCode(), r.ratePct(), Date.valueOf(r.effectiveFrom()),
                r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()), r.memo(), actor, enterCd, r.ruleId());
    }

    public int delete(String enterCd, long ruleId) {
        return jdbc.update("DELETE FROM pay_leave_rate WHERE enter_cd = ? AND rule_id = ?", enterCd, ruleId);
    }

    /** 같은 법인의 휴직 지급률 저장을 줄 세운다(기간 겹침 검사가 동시에 통과하지 않게). */
    public void lock(String enterCd) {
        jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    private static Rule map(ResultSet rs, int n) throws SQLException {
        Date to = rs.getDate(7);
        return new Rule(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBigDecimal(5),
                rs.getDate(6).toLocalDate(), to == null ? null : to.toLocalDate(), rs.getString(8));
    }
}
