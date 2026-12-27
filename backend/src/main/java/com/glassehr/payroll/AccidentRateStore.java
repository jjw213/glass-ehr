package com.glassehr.payroll;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 사업장별 산재보험료율(pay_accident_rate, V146). 요율은 천분율(‰). */
@Repository
public class AccidentRateStore {

    public record Row(long rateId, String siteCode, String siteName, String industryCode, String industryName,
            BigDecimal industryRate, BigDecimal commuteRate, LocalDate effectiveFrom, LocalDate effectiveTo, String memo) {

        /** 산재보험료율 합계(사업종류 + 출퇴근재해, ‰). */
        public BigDecimal totalRate() {
            return industryRate.add(commuteRate);
        }
    }

    public record Site(String siteCode, String siteName) {
    }

    private static final String SELECT = "SELECT r.rate_id, r.site_code, s.site_name, r.industry_code, r.industry_name,"
            + " r.industry_rate, r.commute_rate, r.effective_from, r.effective_to, r.memo FROM pay_accident_rate r"
            + " JOIN biz_site s ON s.enter_cd = r.enter_cd AND s.site_code = r.site_code WHERE r.enter_cd = ?";

    private final JdbcTemplate jdbc;

    public AccidentRateStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        Date to = rs.getDate(9);
        return new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getDate(8).toLocalDate(), to == null ? null : to.toLocalDate(),
                rs.getString(10));
    }

    public List<Row> list(String enterCd) {
        return jdbc.query(SELECT + " ORDER BY r.site_code, r.effective_from DESC", AccidentRateStore::map, enterCd);
    }

    public Optional<Row> find(String enterCd, long rateId) {
        return jdbc.query(SELECT + " AND r.rate_id = ?", AccidentRateStore::map, enterCd, rateId).stream().findFirst();
    }

    public List<Row> forSite(String enterCd, String siteCode) {
        return jdbc.query(SELECT + " AND r.site_code = ? ORDER BY r.effective_from", AccidentRateStore::map, enterCd,
                siteCode);
    }

    /** 기준일에 유효한 사업장별 요율(사업장 코드 → 행). */
    public Map<String, Row> effective(String enterCd, LocalDate day) {
        Map<String, Row> out = new HashMap<>();
        for (Row r : jdbc.query(SELECT + " AND r.effective_from <= ? AND (r.effective_to IS NULL OR r.effective_to >= ?)",
                AccidentRateStore::map, enterCd, Date.valueOf(day), Date.valueOf(day))) {
            out.put(r.siteCode(), r);
        }
        return out;
    }

    public List<Site> sites(String enterCd) {
        return jdbc.query("SELECT site_code, site_name FROM biz_site WHERE enter_cd = ? AND use_yn = 'Y' ORDER BY site_code",
                (rs, n) -> new Site(rs.getString(1), rs.getString(2)), enterCd);
    }

    /** 최초 등록도 직렬화하도록 기간 조회 전에 사업장 행을 잠근다. */
    public boolean lockActiveSite(String enterCd, String siteCode) {
        return !jdbc.queryForList("SELECT site_code FROM biz_site WHERE enter_cd = ? AND site_code = ?"
                + " AND use_yn = 'Y' FOR UPDATE", String.class, enterCd, siteCode).isEmpty();
    }

    /** 사원 → 사업장 코드. */
    public Map<Long, String> employeeSites(String enterCd) {
        Map<Long, String> out = new HashMap<>();
        jdbc.query("SELECT emp_id, site_code FROM employee WHERE enter_cd = ?",
                (ResultSet rs) -> {
                    out.put(rs.getLong(1), rs.getString(2));
                }, enterCd);
        return out;
    }

    public long insert(String enterCd, Row r, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var ps = c.prepareStatement("INSERT INTO pay_accident_rate (enter_cd, site_code, industry_code, industry_name,"
                    + " industry_rate, commute_rate, effective_from, effective_to, memo, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"rate_id"});
            ps.setString(1, enterCd);
            ps.setString(2, r.siteCode());
            ps.setString(3, r.industryCode());
            ps.setString(4, r.industryName());
            ps.setBigDecimal(5, r.industryRate());
            ps.setBigDecimal(6, r.commuteRate());
            ps.setDate(7, Date.valueOf(r.effectiveFrom()));
            ps.setDate(8, r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()));
            ps.setString(9, r.memo());
            ps.setString(10, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public void update(String enterCd, Row r, String actor) {
        jdbc.update("UPDATE pay_accident_rate SET site_code = ?, industry_code = ?, industry_name = ?, industry_rate = ?,"
                + " commute_rate = ?, effective_from = ?, effective_to = ?, memo = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND rate_id = ?", r.siteCode(), r.industryCode(), r.industryName(), r.industryRate(),
                r.commuteRate(), Date.valueOf(r.effectiveFrom()), r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()),
                r.memo(), actor, enterCd, r.rateId());
    }

    public int delete(String enterCd, long rateId) {
        return jdbc.update("DELETE FROM pay_accident_rate WHERE enter_cd = ? AND rate_id = ?", enterCd, rateId);
    }
}
