package com.glassehr.payroll;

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

/** 회사 임시 기준값(pay_rate_override, V152). 기간은 시작일·종료일 포함. */
@Repository
public class RateOverrideStore {

    public record Row(long overrideId, String itemCode, BigDecimal value, LocalDate effectiveFrom, LocalDate effectiveTo,
            String memo, String createdBy) {

        public boolean covers(LocalDate day) {
            return !effectiveFrom.isAfter(day) && (effectiveTo == null || !effectiveTo.isBefore(day));
        }
    }

    private static final String SELECT = "SELECT override_id, item_code, rate_value, effective_from, effective_to, memo,"
            + " created_by FROM pay_rate_override WHERE enter_cd = ?";

    private final JdbcTemplate jdbc;

    public RateOverrideStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        Date to = rs.getDate(5);
        return new Row(rs.getLong(1), rs.getString(2), rs.getBigDecimal(3), rs.getDate(4).toLocalDate(),
                to == null ? null : to.toLocalDate(), rs.getString(6), rs.getString(7));
    }

    public List<Row> list(String enterCd) {
        return jdbc.query(SELECT + " ORDER BY item_code, effective_from DESC", RateOverrideStore::map, enterCd);
    }

    public Optional<Row> find(String enterCd, long id) {
        return jdbc.query(SELECT + " AND override_id = ?", RateOverrideStore::map, enterCd, id).stream().findFirst();
    }

    public List<Row> forItem(String enterCd, String itemCode) {
        return jdbc.query(SELECT + " AND item_code = ?", RateOverrideStore::map, enterCd, itemCode);
    }

    /** 기준일에 유효한 값. */
    public Optional<BigDecimal> effective(String enterCd, String itemCode, LocalDate day) {
        return jdbc.query(SELECT + " AND item_code = ? AND effective_from <= ? AND (effective_to IS NULL OR effective_to >= ?)",
                RateOverrideStore::map, enterCd, itemCode, Date.valueOf(day), Date.valueOf(day)).stream()
                .findFirst().map(Row::value);
    }

    public long insert(String enterCd, Row r, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var ps = c.prepareStatement("INSERT INTO pay_rate_override (enter_cd, item_code, rate_value, effective_from,"
                    + " effective_to, memo, created_by) VALUES (?, ?, ?, ?, ?, ?, ?)", new String[] {"override_id"});
            ps.setString(1, enterCd);
            ps.setString(2, r.itemCode());
            ps.setBigDecimal(3, r.value());
            ps.setDate(4, Date.valueOf(r.effectiveFrom()));
            ps.setDate(5, r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()));
            ps.setString(6, r.memo());
            ps.setString(7, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public int delete(String enterCd, long id) {
        return jdbc.update("DELETE FROM pay_rate_override WHERE enter_cd = ? AND override_id = ?", enterCd, id);
    }

    /** 같은 항목 저장을 직렬화하려고 법인 행을 잠근다. */
    public void lockEnter(String enterCd) {
        jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }
}
