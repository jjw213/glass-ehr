package com.glassehr.payroll;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 중간 구독 기초 데이터(V139 pay_opening_month·pay_opening_wage, #422) 저장소. 모든 조회는 법인으로 가린다. */
@Repository
public class PayOpeningStore {

    private final JdbcTemplate jdbc;

    public PayOpeningStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 한 달 누계. 보험료는 근로자분. */
    public record Month(long empId, YearMonth payMonth, long taxable, long nontax, long incomeTax, long localTax,
            long npEmp, long hiEmp, long ltcEmp, long eiEmp) {
    }

    /** 최근 임금 내역 한 기간(퇴직금 평균임금용). */
    public record Wage(long empId, LocalDate from, LocalDate to, int days, long amount) {
    }

    /** 한 사원의 귀속 연도 기초 데이터 합계(행 수 포함). */
    public record YearSum(long taxable, long nontax, long incomeTax, long localTax, long npEmp, long hiEmp,
            long ltcEmp, long eiEmp, int months) {
    }

    /** 우리 급여 차수(단계 무관)가 있는 귀속월인가. 차수는 법인 단위라 사원과 상관없이 그 달 전체를 막는다. */
    public boolean runExists(String enterCd, YearMonth month) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_run WHERE enter_cd = ? AND pay_month = ?",
                Integer.class, enterCd, ym(month));
        return n != null && n > 0;
    }

    /** from~to 귀속월 중 우리 급여 차수가 있는 첫 달. */
    public Optional<YearMonth> firstRunMonth(String enterCd, YearMonth from, YearMonth to) {
        return jdbc.queryForList("SELECT MIN(pay_month) FROM pay_run WHERE enter_cd = ? AND pay_month BETWEEN ? AND ?",
                String.class, enterCd, ym(from), ym(to)).stream().filter(s -> s != null).findFirst()
                .map(PayOpeningStore::parse);
    }

    /** 그 사원·귀속월에 기초 데이터(올해 누계)가 이미 있는가. */
    public boolean monthExists(String enterCd, long empId, YearMonth month) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_opening_month WHERE enter_cd = ? AND emp_id = ?"
                + " AND pay_month = ?", Integer.class, enterCd, empId, ym(month));
        return n != null && n > 0;
    }

    /** 사원의 최근 임금 기간 중 [from, to]와 하루라도 겹치는 것이 있는가. */
    public boolean wageOverlaps(String enterCd, long empId, LocalDate from, LocalDate to) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_opening_wage WHERE enter_cd = ? AND emp_id = ?"
                + " AND period_from <= ? AND period_to >= ?", Integer.class, enterCd, empId, Date.valueOf(to),
                Date.valueOf(from));
        return n != null && n > 0;
    }

    /** 사원의 최근 임금 기간 중 [from, to]와 하루라도 겹치는 것(기간 순, 평균임금 #463). */
    public List<Wage> wagesOverlapping(String enterCd, long empId, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT emp_id, period_from, period_to, days, wage_amount FROM pay_opening_wage"
                + " WHERE enter_cd = ? AND emp_id = ? AND period_from <= ? AND period_to >= ? ORDER BY period_from",
                (rs, n) -> new Wage(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getDate(3).toLocalDate(),
                        rs.getInt(4), rs.getLong(5)), enterCd, empId, Date.valueOf(to), Date.valueOf(from));
    }

    public long insertMonth(String enterCd, Month m, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO pay_opening_month (enter_cd, emp_id, pay_month,"
                    + " taxable, nontax, income_tax, local_tax, np_emp, hi_emp, ltc_emp, ei_emp, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"opening_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, m.empId());
            ps.setString(3, ym(m.payMonth()));
            ps.setLong(4, m.taxable());
            ps.setLong(5, m.nontax());
            ps.setLong(6, m.incomeTax());
            ps.setLong(7, m.localTax());
            ps.setLong(8, m.npEmp());
            ps.setLong(9, m.hiEmp());
            ps.setLong(10, m.ltcEmp());
            ps.setLong(11, m.eiEmp());
            ps.setString(12, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public long insertWage(String enterCd, Wage w, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO pay_opening_wage (enter_cd, emp_id, period_from,"
                    + " period_to, days, wage_amount, created_by) VALUES (?, ?, ?, ?, ?, ?, ?)", new String[] {"wage_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, w.empId());
            ps.setDate(3, Date.valueOf(w.from()));
            ps.setDate(4, Date.valueOf(w.to()));
            ps.setInt(5, w.days());
            ps.setLong(6, w.amount());
            ps.setString(7, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    /** 되돌리기용: 행의 사원·귀속월. 다른 법인 행은 비어 있다. */
    public Optional<Month> findMonth(String enterCd, long openingId) {
        return jdbc.query("SELECT emp_id, pay_month FROM pay_opening_month WHERE enter_cd = ? AND opening_id = ?",
                (rs, n) -> new Month(rs.getLong(1), parse(rs.getString(2)), 0, 0, 0, 0, 0, 0, 0, 0), enterCd,
                openingId).stream().findFirst();
    }

    public void deleteMonth(String enterCd, long openingId) {
        jdbc.update("DELETE FROM pay_opening_month WHERE enter_cd = ? AND opening_id = ?", enterCd, openingId);
    }

    public void deleteWage(String enterCd, long wageId) {
        jdbc.update("DELETE FROM pay_opening_wage WHERE enter_cd = ? AND wage_id = ?", enterCd, wageId);
    }

    /**
     * 그 값을 썼을 수 있는 확정 차수가 있는가: 같은 사원이 대상인 확정(CONFIRMED)·지급(PAID) 차수 중 귀속월이 after 보다 늦고
     * 귀속 연도(year 가 null 이면 연도 무관)가 같은 것. 연간 누계·평균임금은 그 뒤 차수 계산에 쓰이므로 되돌리면 확정 값과 어긋난다.
     */
    public boolean confirmedRunAfter(String enterCd, long empId, YearMonth after, Integer year) {
        String sql = "SELECT COUNT(*) FROM pay_run r JOIN pay_run_target t ON t.enter_cd = r.enter_cd AND t.run_id = r.run_id"
                + " WHERE r.enter_cd = ? AND t.emp_id = ? AND r.stage IN ('CONFIRMED', 'PAID') AND r.pay_month > ?";
        Integer n = year == null
                ? jdbc.queryForObject(sql, Integer.class, enterCd, empId, ym(after))
                : jdbc.queryForObject(sql + " AND r.pay_month <= ?", Integer.class, enterCd, empId, ym(after),
                        year + "12");
        return n != null && n > 0;
    }

    /** 사원의 귀속 연도 기초 데이터 합계(연간 누계의 '기초 데이터' 출처, 설계 6.5·7.1). */
    public YearSum yearSum(String enterCd, long empId, int year) {
        return jdbc.queryForObject("SELECT NVL(SUM(taxable), 0), NVL(SUM(nontax), 0), NVL(SUM(income_tax), 0),"
                + " NVL(SUM(local_tax), 0), NVL(SUM(np_emp), 0), NVL(SUM(hi_emp), 0), NVL(SUM(ltc_emp), 0),"
                + " NVL(SUM(ei_emp), 0), COUNT(*) FROM pay_opening_month"
                + " WHERE enter_cd = ? AND emp_id = ? AND pay_month BETWEEN ? AND ?",
                (rs, n) -> new YearSum(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                        rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getInt(9)),
                enterCd, empId, year + "01", year + "12");
    }

    /** 급여 준비 순서 안내용 개수: 급여항목, 사원 급여 정보(임금 이력이 있는 사원), 기초 데이터 행. */
    public record Readiness(int payItems, int empWithWage, int openingMonths, int openingWages) {
    }

    public Readiness readiness(String enterCd) {
        return jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM pay_item WHERE enter_cd = ?),"
                + " (SELECT COUNT(DISTINCT emp_id) FROM pay_emp_wage WHERE enter_cd = ?),"
                + " (SELECT COUNT(*) FROM pay_opening_month WHERE enter_cd = ?),"
                + " (SELECT COUNT(*) FROM pay_opening_wage WHERE enter_cd = ?) FROM dual",
                (rs, n) -> new Readiness(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getInt(4)),
                enterCd, enterCd, enterCd, enterCd);
    }

    static String ym(YearMonth m) {
        return String.format("%04d%02d", m.getYear(), m.getMonthValue());
    }

    static YearMonth parse(String s) {
        return YearMonth.of(Integer.parseInt(s.substring(0, 4)), Integer.parseInt(s.substring(4, 6)));
    }
}
