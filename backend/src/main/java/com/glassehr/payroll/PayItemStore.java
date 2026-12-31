package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** pay_item·payroll_nontax_kind(V124) 읽기·쓰기. pay_item 조회는 모두 법인 조건을 붙인다. */
@Repository
public class PayItemStore {

    private static final String COLUMNS = "pay_item_id, item_code, item_name, item_kind, tax_type, nontax_kind,"
            + " insurance_yn, ordinary_wage_yn, average_wage_yn, use_yn, effective_from, effective_to,"
            + " calc_method, formula, premium_kind, prorate_yn, pay_during_leave_yn, carry_priority, carry_count";

    private final JdbcTemplate jdbc;

    public PayItemStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 급여항목 한 버전. effectiveTo 는 적용 마지막 날(포함), null 이면 계속. calcMethod·formula·premiumKind·prorate 는
     * 지급 항목 계산 방식(V135, #417 — {@link PayCalcEngine.CalcMethod}).
     */
    public record Row(long payItemId, String itemCode, String itemName, String itemKind, String taxType,
            String nontaxKind, boolean insurance, boolean ordinaryWage, boolean averageWage, boolean use,
            LocalDate effectiveFrom, LocalDate effectiveTo, String calcMethod, String formula, String premiumKind,
            boolean prorate, boolean payDuringLeave,
            int carryPriority, int carryCount) {
        public Row(long payItemId, String itemCode, String itemName, String itemKind, String taxType,
            String nontaxKind, boolean insurance, boolean ordinaryWage, boolean averageWage, boolean use,
            LocalDate effectiveFrom, LocalDate effectiveTo, String calcMethod, String formula, String premiumKind,
            boolean prorate, boolean payDuringLeave) {
            this(payItemId, itemCode, itemName, itemKind, taxType, nontaxKind, insurance, ordinaryWage, averageWage, use,
                    effectiveFrom, effectiveTo, calcMethod, formula, premiumKind, prorate, payDuringLeave, 1, 1);
        }

        public Row(long payItemId, String itemCode, String itemName, String itemKind, String taxType,
            String nontaxKind, boolean insurance, boolean ordinaryWage, boolean averageWage, boolean use,
            LocalDate effectiveFrom, LocalDate effectiveTo, String calcMethod, String formula, String premiumKind,
            boolean prorate) {
            this(payItemId, itemCode, itemName, itemKind, taxType, nontaxKind, insurance, ordinaryWage, averageWage, use,
                    effectiveFrom, effectiveTo, calcMethod, formula, premiumKind, prorate, false);
        }

        /** 계산 방식을 정하지 않은 항목(원장 금액 INPUT, V135 기본값). */
        public Row(long payItemId, String itemCode, String itemName, String itemKind, String taxType,
                String nontaxKind, boolean insurance, boolean ordinaryWage, boolean averageWage, boolean use,
                LocalDate effectiveFrom, LocalDate effectiveTo) {
            this(payItemId, itemCode, itemName, itemKind, taxType, nontaxKind, insurance, ordinaryWage, averageWage,
                    use, effectiveFrom, effectiveTo, "INPUT", null, null, false);
        }

        public boolean usesLedgerAmount() {
            return "INPUT".equals(calcMethod);
        }

        public boolean covers(LocalDate day) {
            return !day.isBefore(effectiveFrom) && (effectiveTo == null || !day.isAfter(effectiveTo));
        }
    }

    /** 비과세 종류 사전 한 행. 한도가 없는 종류는 limitItemCode·limitPeriod 가 null. */
    public record NontaxKind(String kindCode, String kindName, String legalBasis, String limitItemCode,
            String limitPeriod) {
    }

    public List<Row> list(String enterCd) {
        return jdbc.query("SELECT " + COLUMNS + " FROM pay_item WHERE enter_cd = ? ORDER BY item_code, effective_from",
                PayItemStore::map, enterCd);
    }

    public Optional<Row> find(String enterCd, long id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM pay_item WHERE enter_cd = ? AND pay_item_id = ?",
                PayItemStore::map, enterCd, id).stream().findFirst();
    }

    /**
     * 법인 행을 잠근다. 아직 없는 코드의 최초 등록은 잠글 pay_item 행이 없어 lockCode 만으로는 줄 서지 않으므로,
     * 등록은 이 잠금을 먼저 잡아 같은 법인의 동시 등록을 줄 세운다(잠금 순서: enter_company → pay_item).
     */
    public void lockEnter(String enterCd) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    /** 같은 코드의 모든 버전을 잠가 읽는다(버전 추가·변경·삭제와 원장 쓰기를 줄 세운다). */
    public List<Row> lockCode(String enterCd, String code) {
        return jdbc.query("SELECT " + COLUMNS + " FROM pay_item WHERE enter_cd = ? AND item_code = ?"
                + " ORDER BY effective_from FOR UPDATE", PayItemStore::map, enterCd, code);
    }

    public long insert(String enterCd, Row r, String actor) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            var ps = con.prepareStatement("INSERT INTO pay_item (enter_cd, item_code, item_name, item_kind, tax_type,"
                    + " nontax_kind, insurance_yn, ordinary_wage_yn, average_wage_yn, use_yn, effective_from,"
                    + " effective_to, calc_method, formula, premium_kind, prorate_yn, pay_during_leave_yn, carry_priority, carry_count, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] {"pay_item_id"});
            ps.setString(1, enterCd);
            ps.setString(2, r.itemCode());
            bindAttributes(ps, 3, r);
            ps.setString(20, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public int update(String enterCd, Row r, String actor) {
        return jdbc.update(con -> {
            var ps = con.prepareStatement("UPDATE pay_item SET item_name = ?, item_kind = ?, tax_type = ?,"
                    + " nontax_kind = ?, insurance_yn = ?, ordinary_wage_yn = ?, average_wage_yn = ?, use_yn = ?,"
                    + " effective_from = ?, effective_to = ?, calc_method = ?, formula = ?, premium_kind = ?, prorate_yn = ?, pay_during_leave_yn = ?, carry_priority = ?, carry_count = ?,"
                    + " updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND pay_item_id = ?");
            bindAttributes(ps, 1, r);
            ps.setString(18, actor);
            ps.setString(19, enterCd);
            ps.setLong(20, r.payItemId());
            return ps;
        });
    }

    public boolean hasRules(String enterCd, long id, boolean activeOnly, boolean personalOnly) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM pay_item_rule WHERE enter_cd=? AND pay_item_id=?"
                + (activeOnly ? " AND revoked_at IS NULL" : "") + (personalOnly ? " AND emp_id IS NOT NULL" : ""),
                Integer.class, enterCd, id) > 0;
    }

    public int delete(String enterCd, long id) {
        return jdbc.update("DELETE FROM pay_item WHERE enter_cd = ? AND pay_item_id = ?", enterCd, id);
    }

    /** 급여 입력 원장에서 이 코드를 쓴 귀속월(YYYYMM, 취소 행 포함 — 이력도 항목을 가리킨다). */
    public List<String> ledgerMonths(String enterCd, String code) {
        return jdbc.queryForList("SELECT DISTINCT pay_month FROM payroll_input WHERE enter_cd = ? AND item_code = ?"
                + " ORDER BY pay_month", String.class, enterCd, code);
    }

    /** 사원 급여 정보의 고정 수당(pay_emp_fixed_item, #415)이 이 코드를 참조하는지(종료된 이력 포함). */
    public boolean fixedItemUsed(String enterCd, String code) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_fixed_item WHERE enter_cd = ? AND item_code = ?"
                + " AND ROWNUM = 1", Integer.class, enterCd, code);
        return n != null && n > 0;
    }

    public List<NontaxKind> nontaxKinds() {
        return jdbc.query("SELECT kind_code, kind_name, legal_basis, limit_item_code, limit_period"
                + " FROM payroll_nontax_kind ORDER BY sort_order, kind_code",
                (rs, n) -> new NontaxKind(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)));
    }

    public Optional<NontaxKind> nontaxKind(String code) {
        return nontaxKinds().stream().filter(k -> k.kindCode().equals(code)).findFirst();
    }

    private static void bindAttributes(java.sql.PreparedStatement ps, int start, Row r) throws SQLException {
        ps.setString(start, r.itemName());
        ps.setString(start + 1, r.itemKind());
        ps.setString(start + 2, r.taxType());
        ps.setString(start + 3, r.nontaxKind());
        ps.setString(start + 4, yn(r.insurance()));
        ps.setString(start + 5, yn(r.ordinaryWage()));
        ps.setString(start + 6, yn(r.averageWage()));
        ps.setString(start + 7, yn(r.use()));
        ps.setDate(start + 8, Date.valueOf(r.effectiveFrom()));
        ps.setDate(start + 9, r.effectiveTo() == null ? null : Date.valueOf(r.effectiveTo()));
        ps.setString(start + 10, r.calcMethod());
        ps.setString(start + 11, r.formula());
        ps.setString(start + 12, r.premiumKind());
        ps.setString(start + 13, yn(r.prorate()));
        ps.setString(start + 14, yn(r.payDuringLeave()));
        ps.setInt(start + 15, r.carryPriority());
        ps.setInt(start + 16, r.carryCount());
    }

    private static String yn(boolean b) {
        return b ? "Y" : "N";
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        Date to = rs.getDate("effective_to");
        return new Row(rs.getLong("pay_item_id"), rs.getString("item_code"), rs.getString("item_name"),
                rs.getString("item_kind"), rs.getString("tax_type"), rs.getString("nontax_kind"),
                "Y".equals(rs.getString("insurance_yn")), "Y".equals(rs.getString("ordinary_wage_yn")),
                "Y".equals(rs.getString("average_wage_yn")), "Y".equals(rs.getString("use_yn")),
                rs.getDate("effective_from").toLocalDate(), to == null ? null : to.toLocalDate(),
                rs.getString("calc_method"), rs.getString("formula"), rs.getString("premium_kind"),
                "Y".equals(rs.getString("prorate_yn")), "Y".equals(rs.getString("pay_during_leave_yn")),
                rs.getInt("carry_priority"), rs.getInt("carry_count"));
    }
}
