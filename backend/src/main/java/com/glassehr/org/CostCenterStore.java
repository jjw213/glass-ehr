package com.glassehr.org;

import java.sql.Date;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 코스트센터(cost_center, V148)와 조직도가 고르는 사업장(biz_site). */
@Repository
public class CostCenterStore {

    public record CostCenter(String code, String name, boolean use, int sortOrder, String memo, int deptCount) {
    }

    public record Site(String siteCode, String siteName) {
    }

    private final JdbcTemplate jdbc;

    public CostCenterStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** deptCount: 서울 기준 오늘 유효한 이력에서 이 코스트센터를 쓰는 부서 수. */
    public List<CostCenter> list(String enterCd) {
        Date today = Date.valueOf(LocalDate.now(ZoneId.of("Asia/Seoul")));
        return jdbc.query("SELECT c.cc_code, c.cc_name, c.use_yn, c.sort_order, c.memo,"
                + " (SELECT COUNT(*) FROM org_dept_hist h WHERE h.enter_cd = c.enter_cd AND h.cost_center_code = c.cc_code"
                + " AND h.valid_from <= ? AND (h.valid_to IS NULL OR ? < h.valid_to))"
                + " FROM cost_center c WHERE c.enter_cd = ? ORDER BY c.sort_order, c.cc_code",
                (rs, n) -> new CostCenter(rs.getString(1), rs.getString(2), "Y".equals(rs.getString(3)), rs.getInt(4),
                        rs.getString(5), rs.getInt(6)), today, today, enterCd);
    }

    public Optional<CostCenter> find(String enterCd, String code) {
        return list(enterCd).stream().filter(c -> c.code().equals(code)).findFirst();
    }

    public List<Site> sites(String enterCd) {
        return jdbc.query("SELECT site_code, site_name FROM biz_site WHERE enter_cd = ? AND use_yn = 'Y' ORDER BY site_code",
                (rs, n) -> new Site(rs.getString(1), rs.getString(2)), enterCd);
    }

    public boolean usable(String enterCd, String code) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM cost_center WHERE enter_cd = ? AND cc_code = ? AND use_yn = 'Y'",
                Integer.class, enterCd, code);
        return n != null && n > 0;
    }

    public boolean siteUsable(String enterCd, String siteCode) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM biz_site WHERE enter_cd = ? AND site_code = ? AND use_yn = 'Y'",
                Integer.class, enterCd, siteCode);
        return n != null && n > 0;
    }

    /** 어느 부서 이력(과거 포함)이 참조하면 true — 지울 수 없다. */
    public boolean referenced(String enterCd, String code) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM org_dept_hist WHERE enter_cd = ? AND cost_center_code = ?",
                Integer.class, enterCd, code);
        return n != null && n > 0;
    }

    public void insert(String enterCd, CostCenter c, String actor) {
        jdbc.update("INSERT INTO cost_center (enter_cd, cc_code, cc_name, use_yn, sort_order, memo, created_by)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)", enterCd, c.code(), c.name(), c.use() ? "Y" : "N", c.sortOrder(), c.memo(),
                actor);
    }

    public int update(String enterCd, CostCenter c, String actor) {
        return jdbc.update("UPDATE cost_center SET cc_name = ?, use_yn = ?, sort_order = ?, memo = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND cc_code = ?", c.name(), c.use() ? "Y" : "N",
                c.sortOrder(), c.memo(), actor, enterCd, c.code());
    }

    public int delete(String enterCd, String code) {
        return jdbc.update("DELETE FROM cost_center WHERE enter_cd = ? AND cc_code = ?", enterCd, code);
    }
}
