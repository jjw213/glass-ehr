package com.glassehr.payroll;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 사원 급여 정보(V130, #415) 읽기·쓰기. 모든 조회에 법인 조건을 붙인다. 계좌번호 암호문은 이 클래스 밖으로
 * {@link #accountCipher}로만 나간다(목록·상세 행에는 가린 값만).
 */
@Repository
public class PayEmpInfoStore {

    /** 적용 기간이 있는 한 버전. effectiveTo 는 마지막 날(포함), null 이면 계속. */
    public interface Period {
        long id();

        long empId();

        LocalDate effectiveFrom();

        LocalDate effectiveTo();

        default boolean covers(LocalDate day) {
            return !day.isBefore(effectiveFrom()) && (effectiveTo() == null || !day.isAfter(effectiveTo()));
        }
    }

    /**
     * followTable 이면(#513) 급여 계산이 그 달 기준일에 유효한 급여표 버전의 jobGradeCode·step 금액을 쓰고, amount 는 저장 당시
     * 급여표 금액(참고)이다. 아니면 amount(개인 임금 이력)가 우선이다.
     */
    public record Wage(long id, long empId, String wageType, long amount, LocalDate effectiveFrom,
            LocalDate effectiveTo, String reason, String sourceRef, boolean followTable, String jobGradeCode,
            Integer step) implements Period {
        public Wage(long id, long empId, String wageType, long amount, LocalDate effectiveFrom,
                LocalDate effectiveTo, String reason, String sourceRef) {
            this(id, empId, wageType, amount, effectiveFrom, effectiveTo, reason, sourceRef, false, null, null);
        }

        /** 같은 이력에 금액만 바꾼 것(급여표 금액 적용). */
        public Wage withAmount(long value) {
            return new Wage(id, empId, wageType, value, effectiveFrom, effectiveTo, reason, sourceRef, followTable,
                    jobGradeCode, step);
        }

        public Wage withTo(LocalDate to) {
            return new Wage(id, empId, wageType, amount, effectiveFrom, to, reason, sourceRef, followTable,
                    jobGradeCode, step);
        }
    }

    public record FixedItem(long id, long empId, String itemCode, long amount, LocalDate effectiveFrom,
            LocalDate effectiveTo) implements Period {
    }

    public record TaxFamily(long id, long empId, int familyCount, int childCount, Integer withholdingRatio,
            LocalDate effectiveFrom, LocalDate effectiveTo) implements Period {
    }

    public record Insurance(long id, long empId, String insurance, String status, Long baseAmount,
            LocalDate eventDate, LocalDate effectiveFrom, LocalDate effectiveTo, String reason) implements Period {
    }

    /**
     * 외국인근로자 단일세율 신청 등록(V174, #570). payKind 는 급여 구분(정기만 받는다), firstWorkDate 는 국내 최초 근로일,
     * reentryWorkDate 는 2014-01-01 전에 출국했다가 그 뒤 다시 근무한 경우의 최초 재입국 근무일(없으면 null).
     */
    public record ForeignFlat(long id, long empId, String payKind, LocalDate firstWorkDate, LocalDate reentryWorkDate,
            LocalDate appliedOn, LocalDate effectiveFrom, LocalDate effectiveTo, LocalDate withdrawnOn) implements Period {
        public ForeignFlat(long id, long empId, String payKind, LocalDate firstWorkDate, LocalDate reentryWorkDate,
                LocalDate appliedOn, LocalDate effectiveFrom, LocalDate effectiveTo) {
            this(id, empId, payKind, firstWorkDate, reentryWorkDate, appliedOn, effectiveFrom, effectiveTo, null);
        }

        public ForeignFlat withTo(LocalDate to) {
            return new ForeignFlat(id, empId, payKind, firstWorkDate, reentryWorkDate, appliedOn, effectiveFrom, to, withdrawnOn);
        }
    }

    /** 지급 계좌(가린 번호만). */
    public record Account(long id, long empId, String bankCode, String accountNoMasked, String holderName,
            LocalDate effectiveFrom, LocalDate effectiveTo) implements Period {
    }

    /** 계좌 암호문과 키 버전(복호화·재암호화용, 화면에 내보내지 않는다). */
    public record Cipher(long id, String enterCd, long empId, byte[] sealed, int keyVersion) {
    }

    /** 목록용 사원(기준일 재직). */
    public record Emp(long empId, String empNo, String empName, LocalDate hireDate, LocalDate retireDate) {
    }

    /** 근로계약 임금(참고 표시만, 자동 반영하지 않는다). */
    public record ContractWage(long contractId, LocalDate startDate, LocalDate endDate, Long wageAmount,
            String wageUnit) {
    }

    private static final String WAGE = "SELECT wage_id, emp_id, wage_type, amount, effective_from, effective_to,"
            + " reason, source_ref, follow_table_yn, job_grade_code, step FROM pay_emp_wage WHERE enter_cd = ?";
    private static final String FIXED = "SELECT fixed_id, emp_id, item_code, amount, effective_from, effective_to"
            + " FROM pay_emp_fixed_item WHERE enter_cd = ?";
    private static final String TAX = "SELECT tax_family_id, emp_id, family_count, child_count, withholding_ratio,"
            + " effective_from, effective_to FROM pay_emp_tax_family WHERE enter_cd = ?";
    private static final String INS = "SELECT insurance_id, emp_id, insurance, status, base_amount, event_date,"
            + " effective_from, effective_to, reason FROM pay_emp_insurance WHERE enter_cd = ?";
    private static final String ACCT = "SELECT account_id, emp_id, bank_code, account_no_masked, holder_name,"
            + " effective_from, effective_to FROM pay_emp_account WHERE enter_cd = ?";
    private static final String FLAT = "SELECT foreign_flat_id, emp_id, pay_kind, first_work_date, applied_on,"
            + " effective_from, effective_to, reentry_work_date, withdrawn_on FROM pay_emp_foreign_flat WHERE enter_cd = ?";
    private static final RowMapper<ForeignFlat> FLAT_MAP = (rs, n) -> new ForeignFlat(rs.getLong(1), rs.getLong(2),
            rs.getString(3), day(rs, 4), day(rs, 8), day(rs, 5), day(rs, 6), day(rs, 7), day(rs, 9));

    private static final RowMapper<Wage> WAGE_MAP = (rs, n) -> new Wage(rs.getLong(1), rs.getLong(2),
            rs.getString(3), rs.getLong(4), day(rs, 5), day(rs, 6), rs.getString(7), rs.getString(8),
            "Y".equals(rs.getString(9)), rs.getString(10), rs.getObject(11) == null ? null : rs.getInt(11));
    private static final RowMapper<FixedItem> FIXED_MAP = (rs, n) -> new FixedItem(rs.getLong(1), rs.getLong(2),
            rs.getString(3), rs.getLong(4), day(rs, 5), day(rs, 6));
    private static final RowMapper<TaxFamily> TAX_MAP = (rs, n) -> new TaxFamily(rs.getLong(1), rs.getLong(2),
            rs.getInt(3), rs.getInt(4), rs.getObject(5) == null ? null : rs.getInt(5), day(rs, 6), day(rs, 7));
    private static final RowMapper<Insurance> INS_MAP = (rs, n) -> new Insurance(rs.getLong(1), rs.getLong(2),
            rs.getString(3), rs.getString(4), rs.getObject(5) == null ? null : rs.getLong(5), day(rs, 6), day(rs, 7),
            day(rs, 8), rs.getString(9));
    private static final RowMapper<Account> ACCT_MAP = (rs, n) -> new Account(rs.getLong(1), rs.getLong(2),
            rs.getString(3), rs.getString(4), rs.getString(5), day(rs, 6), day(rs, 7));

    private final JdbcTemplate jdbc;

    public PayEmpInfoStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ---- 사원 ----

    /** 기준일에 재직 중인 법인 사원(입사일 ≤ 기준일, 퇴직일 없음 또는 ≥ 기준일). */
    public List<Emp> employeesOn(String enterCd, LocalDate asOf) {
        return jdbc.query("SELECT emp_id, emp_no, emp_name, hire_date, retire_date FROM employee WHERE enter_cd = ?"
                + " AND hire_date <= ? AND (retire_date IS NULL OR retire_date >= ?) ORDER BY emp_no",
                (rs, n) -> new Emp(rs.getLong(1), rs.getString(2), rs.getString(3), day(rs, 4), day(rs, 5)),
                enterCd, Date.valueOf(asOf), Date.valueOf(asOf));
    }

    public Optional<Emp> employee(String enterCd, long empId) {
        return jdbc.query("SELECT emp_id, emp_no, emp_name, hire_date, retire_date FROM employee"
                + " WHERE enter_cd = ? AND emp_id = ?",
                (rs, n) -> new Emp(rs.getLong(1), rs.getString(2), rs.getString(3), day(rs, 4), day(rs, 5)),
                enterCd, empId).stream().findFirst();
    }

    /** 사번으로 사원 id(가져오기용). */
    public Optional<Long> empIdByNo(String enterCd, String empNo) {
        return jdbc.queryForList("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_no = ?", Long.class,
                enterCd, empNo).stream().findFirst();
    }

    /** 법인 공통코드 PAY_BANK(은행)에 있는 코드인가. */
    public boolean bankExists(String enterCd, String bankCode) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM common_code WHERE enter_cd = ? AND group_code = 'PAY_BANK'"
                + " AND code = ?", Integer.class, enterCd, bankCode);
        return n != null && n > 0;
    }

    /** 같은 사원의 정보 변경을 줄 세운다(기간 겹침 검사가 동시에 통과하지 않게). */
    public void lockEmployee(String enterCd, long empId) {
        jdbc.queryForList("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_id = ? FOR UPDATE", Long.class,
                enterCd, empId);
    }

    /** 근로계약 임금(읽기만). */
    public List<ContractWage> contractWages(String enterCd, long empId) {
        return jdbc.query("SELECT contract_id, start_date, end_date, wage_amount, wage_unit_code"
                + " FROM employment_contract WHERE enter_cd = ? AND emp_id = ? ORDER BY start_date DESC",
                (rs, n) -> new ContractWage(rs.getLong(1), day(rs, 2), day(rs, 3),
                        rs.getObject(4) == null ? null : rs.getLong(4), rs.getString(5)),
                enterCd, empId);
    }

    // ---- 조회 ----

    public List<Wage> wages(String enterCd, Long empId) {
        return query(WAGE, WAGE_MAP, enterCd, empId);
    }

    public List<FixedItem> fixedItems(String enterCd, Long empId) {
        return query(FIXED, FIXED_MAP, enterCd, empId);
    }

    public List<TaxFamily> taxFamilies(String enterCd, Long empId) {
        return query(TAX, TAX_MAP, enterCd, empId);
    }

    public List<Insurance> insurances(String enterCd, Long empId) {
        return query(INS, INS_MAP, enterCd, empId);
    }

    /** 4대보험 적용 제외 판단용(#418): 생년월일과 주 소정근로시간(분, 없으면 null). 사원 마스터를 읽기만 한다. */
    public record InsuranceProfile(long empId, LocalDate birthDate, Integer weeklyContractMinutes) {
    }

    public List<InsuranceProfile> insuranceProfiles(String enterCd) {
        return jdbc.query("SELECT emp_id, birth_date, weekly_contract_minutes FROM employee WHERE enter_cd = ?",
                (rs, n) -> new InsuranceProfile(rs.getLong(1), rs.getDate(2).toLocalDate(),
                        rs.getObject(3, Integer.class)), enterCd);
    }

    public List<Account> accounts(String enterCd, Long empId) {
        return query(ACCT, ACCT_MAP, enterCd, empId);
    }

    public List<ForeignFlat> foreignFlats(String enterCd, Long empId) {
        return query(FLAT, FLAT_MAP, enterCd, empId);
    }

    public Optional<ForeignFlat> foreignFlat(String enterCd, long id) {
        return jdbc.query(FLAT + " AND foreign_flat_id = ?", FLAT_MAP, enterCd, id).stream().findFirst();
    }

    public long insertForeignFlat(String enterCd, ForeignFlat f, String actor) {
        return insert("INSERT INTO pay_emp_foreign_flat (enter_cd, emp_id, pay_kind, first_work_date, applied_on,"
                + " effective_from, effective_to, created_by, reentry_work_date, withdrawn_on) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                "foreign_flat_id", ps -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, f.empId());
                    ps.setString(3, f.payKind());
                    ps.setDate(4, Date.valueOf(f.firstWorkDate()));
                    ps.setDate(5, Date.valueOf(f.appliedOn()));
                    period(ps, 6, f);
                    ps.setString(8, actor);
                    ps.setDate(9, sqlDay(f.reentryWorkDate()));
                    ps.setDate(10, sqlDay(f.withdrawnOn()));
                });
    }

    public int updateForeignFlat(String enterCd, ForeignFlat f, String actor) {
        return jdbc.update("UPDATE pay_emp_foreign_flat SET pay_kind = ?, first_work_date = ?, reentry_work_date = ?,"
                + " applied_on = ?, withdrawn_on = ?, effective_from = ?, effective_to = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND foreign_flat_id = ?", f.payKind(), Date.valueOf(f.firstWorkDate()),
                sqlDay(f.reentryWorkDate()), Date.valueOf(f.appliedOn()), sqlDay(f.withdrawnOn()), Date.valueOf(f.effectiveFrom()),
                sqlDay(f.effectiveTo()), actor, enterCd, f.id());
    }

    private <T> List<T> query(String base, RowMapper<T> map, String enterCd, Long empId) {
        if (empId == null) {
            return jdbc.query(base + " ORDER BY emp_id, effective_from", map, enterCd);
        }
        return jdbc.query(base + " AND emp_id = ? ORDER BY effective_from", map, enterCd, empId);
    }

    public Optional<Wage> wage(String enterCd, long id) {
        return jdbc.query(WAGE + " AND wage_id = ?", WAGE_MAP, enterCd, id).stream().findFirst();
    }

    public Optional<FixedItem> fixedItem(String enterCd, long id) {
        return jdbc.query(FIXED + " AND fixed_id = ?", FIXED_MAP, enterCd, id).stream().findFirst();
    }

    public Optional<TaxFamily> taxFamily(String enterCd, long id) {
        return jdbc.query(TAX + " AND tax_family_id = ?", TAX_MAP, enterCd, id).stream().findFirst();
    }

    public Optional<Insurance> insurance(String enterCd, long id) {
        return jdbc.query(INS + " AND insurance_id = ?", INS_MAP, enterCd, id).stream().findFirst();
    }

    public Optional<Account> account(String enterCd, long id) {
        return jdbc.query(ACCT + " AND account_id = ?", ACCT_MAP, enterCd, id).stream().findFirst();
    }

    public Optional<Cipher> accountCipher(String enterCd, long id) {
        return jdbc.query("SELECT account_id, enter_cd, emp_id, account_no_enc, key_version FROM pay_emp_account"
                + " WHERE enter_cd = ? AND account_id = ?", PayEmpInfoStore::cipher, enterCd, id).stream().findFirst();
    }

    // ---- 쓰기 ----

    public long insertWage(String enterCd, Wage w, String actor) {
        return insert("INSERT INTO pay_emp_wage (enter_cd, emp_id, wage_type, amount, effective_from, effective_to,"
                + " reason, source_ref, created_by, follow_table_yn, job_grade_code, step)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", "wage_id", ps -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, w.empId());
                    ps.setString(3, w.wageType());
                    ps.setLong(4, w.amount());
                    period(ps, 5, w);
                    ps.setString(7, w.reason());
                    ps.setString(8, w.sourceRef());
                    ps.setString(9, actor);
                    ps.setString(10, w.followTable() ? "Y" : "N");
                    ps.setString(11, w.jobGradeCode());
                    if (w.step() == null) {
                        ps.setNull(12, Types.NUMERIC);
                    } else {
                        ps.setInt(12, w.step());
                    }
                });
    }

    public int updateWage(String enterCd, Wage w, String actor) {
        return jdbc.update("UPDATE pay_emp_wage SET wage_type = ?, amount = ?, effective_from = ?, effective_to = ?,"
                + " reason = ?, source_ref = ?, follow_table_yn = ?, job_grade_code = ?, step = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND wage_id = ?",
                w.wageType(), w.amount(), Date.valueOf(w.effectiveFrom()), sqlDay(w.effectiveTo()), w.reason(),
                w.sourceRef(), w.followTable() ? "Y" : "N", w.jobGradeCode(), w.step(), actor, enterCd, w.id());
    }

    public long insertFixedItem(String enterCd, FixedItem f, String actor) {
        return insert("INSERT INTO pay_emp_fixed_item (enter_cd, emp_id, item_code, amount, effective_from,"
                + " effective_to, created_by) VALUES (?, ?, ?, ?, ?, ?, ?)", "fixed_id", ps -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, f.empId());
                    ps.setString(3, f.itemCode());
                    ps.setLong(4, f.amount());
                    period(ps, 5, f);
                    ps.setString(7, actor);
                });
    }

    public int updateFixedItem(String enterCd, FixedItem f, String actor) {
        return jdbc.update("UPDATE pay_emp_fixed_item SET item_code = ?, amount = ?, effective_from = ?,"
                + " effective_to = ?, updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND fixed_id = ?",
                f.itemCode(), f.amount(), Date.valueOf(f.effectiveFrom()), sqlDay(f.effectiveTo()), actor, enterCd,
                f.id());
    }

    public long insertTaxFamily(String enterCd, TaxFamily t, String actor) {
        return insert("INSERT INTO pay_emp_tax_family (enter_cd, emp_id, family_count, child_count,"
                + " withholding_ratio, effective_from, effective_to, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                "tax_family_id", ps -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, t.empId());
                    ps.setInt(3, t.familyCount());
                    ps.setInt(4, t.childCount());
                    setInt(ps, 5, t.withholdingRatio());
                    period(ps, 6, t);
                    ps.setString(8, actor);
                });
    }

    public int updateTaxFamily(String enterCd, TaxFamily t, String actor) {
        return jdbc.update("UPDATE pay_emp_tax_family SET family_count = ?, child_count = ?, withholding_ratio = ?,"
                + " effective_from = ?, effective_to = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND tax_family_id = ?", t.familyCount(), t.childCount(), t.withholdingRatio(),
                Date.valueOf(t.effectiveFrom()), sqlDay(t.effectiveTo()), actor, enterCd, t.id());
    }

    public long insertInsurance(String enterCd, Insurance i, String actor) {
        return insert("INSERT INTO pay_emp_insurance (enter_cd, emp_id, insurance, status, base_amount, event_date,"
                + " effective_from, effective_to, reason, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                "insurance_id", ps -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, i.empId());
                    ps.setString(3, i.insurance());
                    ps.setString(4, i.status());
                    if (i.baseAmount() == null) {
                        ps.setNull(5, Types.NUMERIC);
                    } else {
                        ps.setLong(5, i.baseAmount());
                    }
                    ps.setDate(6, Date.valueOf(i.eventDate()));
                    period(ps, 7, i);
                    ps.setString(9, i.reason());
                    ps.setString(10, actor);
                });
    }

    public int updateInsurance(String enterCd, Insurance i, String actor) {
        return jdbc.update("UPDATE pay_emp_insurance SET insurance = ?, status = ?, base_amount = ?, event_date = ?,"
                + " effective_from = ?, effective_to = ?, reason = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND insurance_id = ?", i.insurance(), i.status(), i.baseAmount(),
                Date.valueOf(i.eventDate()), Date.valueOf(i.effectiveFrom()), sqlDay(i.effectiveTo()), i.reason(),
                actor, enterCd, i.id());
    }

    public long insertAccount(String enterCd, Account a, byte[] sealed, int keyVersion, String actor) {
        return insert("INSERT INTO pay_emp_account (enter_cd, emp_id, bank_code, account_no_enc, key_version,"
                + " account_no_masked, holder_name, effective_from, effective_to, created_by)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", "account_id", ps -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, a.empId());
                    ps.setString(3, a.bankCode());
                    ps.setBytes(4, sealed);
                    ps.setInt(5, keyVersion);
                    ps.setString(6, a.accountNoMasked());
                    ps.setString(7, a.holderName());
                    period(ps, 8, a);
                    ps.setString(10, actor);
                });
    }

    /** 계좌 속성 수정. sealed 가 null 이면 계좌번호(암호문·가린 값)는 그대로 둔다. */
    public int updateAccount(String enterCd, Account a, byte[] sealed, Integer keyVersion, String actor) {
        if (sealed == null) {
            return jdbc.update("UPDATE pay_emp_account SET bank_code = ?, holder_name = ?, effective_from = ?,"
                    + " effective_to = ?, updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND account_id = ?",
                    a.bankCode(), a.holderName(), Date.valueOf(a.effectiveFrom()), sqlDay(a.effectiveTo()), actor,
                    enterCd, a.id());
        }
        return jdbc.update("UPDATE pay_emp_account SET bank_code = ?, holder_name = ?, effective_from = ?,"
                + " effective_to = ?, account_no_enc = ?, key_version = ?, account_no_masked = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND account_id = ?", a.bankCode(), a.holderName(),
                Date.valueOf(a.effectiveFrom()), sqlDay(a.effectiveTo()), sealed, keyVersion, a.accountNoMasked(),
                actor, enterCd, a.id());
    }

    /** 키 교체 재암호화: 암호문·키 버전만 바꾼다(수정자 기록 없음 — 사람이 바꾼 것이 아니다). */
    public int rekeyAccount(String enterCd, long id, byte[] sealed, int keyVersion) {
        return jdbc.update("UPDATE pay_emp_account SET account_no_enc = ?, key_version = ? WHERE enter_cd = ?"
                + " AND account_id = ?", sealed, keyVersion, enterCd, id);
    }

    private static final String IN_TENANT = " enter_cd IN (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)";

    /** 고객사(소속 모든 법인)의 계좌 행 수. 키 교체 진행률용. */
    public long countAccountsForTenant(String tenantId) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_account"
                + " WHERE enter_cd IN (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)", Long.class, tenantId);
        return n == null ? 0 : n;
    }

    public long countAccountsNotOnForTenant(String tenantId, int keyVersion) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_account"
                + " WHERE enter_cd IN (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)"
                + " AND key_version <> ?", Long.class, tenantId, keyVersion);
        return n == null ? 0 : n;
    }

    /**
     * account_id 가 after 보다 큰, 지금 키 버전이 아닌 고객사 계좌 암호문을 limit 개까지 잠가 읽는다.
     * Oracle 은 행 제한 절(FETCH FIRST)과 FOR UPDATE 를 한 SELECT 에 함께 쓸 수 없어서, 대상 id 를 서브쿼리로 먼저 고른 뒤
     * 바깥 SELECT 에서 그 행만 잠근다. 고른 뒤 잠그기 전에 다른 쪽이 바꿨을 수 있어 키 버전 조건을 바깥에서도 다시 본다.
     */
    public List<Cipher> lockAccountsNotOnForTenant(String tenantId, int keyVersion, long after, int limit) {
        return jdbc.query("SELECT account_id, enter_cd, emp_id, account_no_enc, key_version FROM pay_emp_account"
                + " WHERE enter_cd IN (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)"
                + " AND account_id IN (SELECT account_id FROM pay_emp_account"
                + " WHERE" + IN_TENANT + " AND key_version <> ? AND account_id > ? ORDER BY account_id"
                + " FETCH FIRST " + Math.max(1, limit) + " ROWS ONLY)"
                + " AND key_version <> ? ORDER BY account_id FOR UPDATE", PayEmpInfoStore::cipher, tenantId,
                tenantId, keyVersion, after, keyVersion);
    }

    /** 삭제. table 은 이 클래스의 상수 표 이름만 받는다(호출자 입력을 SQL 에 넣지 않는다). */
    public int delete(String enterCd, Kind kind, long id) {
        return jdbc.update("DELETE FROM " + kind.table + " WHERE enter_cd = ? AND " + kind.idColumn + " = ?",
                enterCd, id);
    }

    /** 이력 종류와 표. */
    public enum Kind {
        WAGE("pay_emp_wage", "wage_id"),
        FIXED_ITEM("pay_emp_fixed_item", "fixed_id"),
        TAX_FAMILY("pay_emp_tax_family", "tax_family_id"),
        INSURANCE("pay_emp_insurance", "insurance_id"),
        ACCOUNT("pay_emp_account", "account_id"),
        FOREIGN_FLAT("pay_emp_foreign_flat", "foreign_flat_id");

        final String table;
        final String idColumn;

        Kind(String table, String idColumn) {
            this.table = table;
            this.idColumn = idColumn;
        }
    }

    // ---- 도우미 ----

    @FunctionalInterface
    private interface Binder {
        void bind(PreparedStatement ps) throws SQLException;
    }

    private long insert(String sql, String idColumn, Binder binder) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, new String[] {idColumn});
            binder.bind(ps);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    private static void period(PreparedStatement ps, int start, Period p) throws SQLException {
        ps.setDate(start, Date.valueOf(p.effectiveFrom()));
        ps.setDate(start + 1, sqlDay(p.effectiveTo()));
    }

    private static void setInt(PreparedStatement ps, int i, Integer v) throws SQLException {
        if (v == null) {
            ps.setNull(i, Types.NUMERIC);
        } else {
            ps.setInt(i, v);
        }
    }

    private static Date sqlDay(LocalDate d) {
        return d == null ? null : Date.valueOf(d);
    }

    private static LocalDate day(ResultSet rs, int i) throws SQLException {
        Date d = rs.getDate(i);
        return d == null ? null : d.toLocalDate();
    }

    private static Cipher cipher(ResultSet rs, int n) throws SQLException {
        return new Cipher(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getBytes(4), rs.getInt(5));
    }
}
