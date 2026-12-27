package com.glassehr.payroll;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 상여 지급 규칙(pay_bonus_rule, V150). 지급월은 두 자리 월을 쉼표로 이은 문자열로 저장한다(예: 01,07). */
@Repository
public class BonusRuleStore {

    public record Row(long ruleId, String itemCode, String ruleName, BigDecimal ratePct, List<Integer> payMonths,
            LocalDate effectiveFrom, LocalDate effectiveTo, boolean use, String memo) {

        /** 귀속월에 이 규칙이 적용되는지(사용 중, 기간이 귀속월과 겹치고, 지급월에 귀속월이 있음). */
        public boolean appliesTo(YearMonth month) {
            return use && !effectiveFrom.isAfter(month.atEndOfMonth())
                    && (effectiveTo == null || !effectiveTo.isBefore(month.atDay(1)))
                    && payMonths.contains(month.getMonthValue());
        }
    }

    private static final String SELECT = "SELECT rule_id, item_code, rule_name, rate_pct, pay_months, effective_from,"
            + " effective_to, use_yn, memo FROM pay_bonus_rule WHERE enter_cd = ?";

    private final JdbcTemplate jdbc;

    public BonusRuleStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    static List<Integer> months(String text) {
        return Arrays.stream(text.split(",")).map(String::strip).map(Integer::valueOf).toList();
    }

    static String monthsText(List<Integer> months) {
        return String.join(",", months.stream().sorted().map(m -> String.format("%02d", m)).toList());
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        Date to = rs.getDate(7);
        return new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), months(rs.getString(5)),
                rs.getDate(6).toLocalDate(), to == null ? null : to.toLocalDate(), "Y".equals(rs.getString(8)),
                rs.getString(9));
    }

    public List<Row> list(String enterCd) {
        return jdbc.query(SELECT + " ORDER BY item_code, effective_from DESC, rule_id", BonusRuleStore::map, enterCd);
    }

    public Optional<Row> find(String enterCd, long ruleId) {
        return jdbc.query(SELECT + " AND rule_id = ?", BonusRuleStore::map, enterCd, ruleId).stream().findFirst();
    }

    /** 같은 항목의 규칙(겹침 검사용). 항목 단위 직렬화는 서비스가 pay_item 행 잠금으로 한다. */
    public List<Row> forItem(String enterCd, String itemCode) {
        return jdbc.query(SELECT + " AND item_code = ?", BonusRuleStore::map, enterCd, itemCode);
    }

    /** 귀속월에 적용되는 규칙(항목 코드 → 엔진 상여 규칙). 겹치는 규칙은 서비스가 막으므로 항목당 하나. */
    public Map<String, PayCalcEngine.Bonus> effective(String enterCd, YearMonth month) {
        Map<String, PayCalcEngine.Bonus> out = new HashMap<>();
        for (Row r : list(enterCd)) {
            if (r.appliesTo(month)) {
                out.putIfAbsent(r.itemCode(), new PayCalcEngine.Bonus(r.ruleName(), r.ratePct()));
            }
        }
        return out;
    }

    public long insert(String enterCd, Row r, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var ps = c.prepareStatement("INSERT INTO pay_bonus_rule (enter_cd, item_code, rule_name, rate_pct, pay_months,"
                    + " effective_from, effective_to, use_yn, memo, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] {"rule_id"});
            ps.setString(1, enterCd);
            ps.setString(2, r.itemCode());
            ps.setString(3, r.ruleName());
            ps.setBigDecimal(4, r.ratePct());
            ps.setString(5, monthsText(r.payMonths()));
            ps.setDate(6, Date.valueOf(r.effectiveFrom()));
            ps.setDate(7, r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()));
            ps.setString(8, r.use() ? "Y" : "N");
            ps.setString(9, r.memo());
            ps.setString(10, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public void update(String enterCd, Row r, String actor) {
        jdbc.update("UPDATE pay_bonus_rule SET item_code = ?, rule_name = ?, rate_pct = ?, pay_months = ?, effective_from = ?,"
                + " effective_to = ?, use_yn = ?, memo = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND rule_id = ?", r.itemCode(), r.ruleName(), r.ratePct(), monthsText(r.payMonths()),
                Date.valueOf(r.effectiveFrom()), r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()),
                r.use() ? "Y" : "N", r.memo(), actor, enterCd, r.ruleId());
    }

    public int delete(String enterCd, long ruleId) {
        return jdbc.update("DELETE FROM pay_bonus_rule WHERE enter_cd = ? AND rule_id = ?", enterCd, ruleId);
    }

    /** 같은 항목 규칙 저장을 직렬화하려고 그 항목의 급여항목 버전 행을 잠근다. 없으면 false. */
    public boolean lockItem(String enterCd, String itemCode) {
        return !jdbc.queryForList("SELECT pay_item_id FROM pay_item WHERE enter_cd = ? AND item_code = ? FOR UPDATE",
                Long.class, enterCd, itemCode).isEmpty();
    }
}
