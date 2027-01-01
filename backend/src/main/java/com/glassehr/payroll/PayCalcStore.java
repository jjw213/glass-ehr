package com.glassehr.payroll;

import com.glassehr.code.CodeGroups;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** pay_result(세액 칸 V138, #419)·pay_result_item·pay_result_warning(V135, #417) 읽기·쓰기. 모든 조회에 법인 조건을 붙인다. */
@Repository
public class PayCalcStore {

    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");

    private final JdbcTemplate jdbc;

    public PayCalcStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<String> parentalLeaveCodes(String enterCd) {
        return jdbc.queryForList("SELECT code FROM common_code WHERE enter_cd = ? AND group_code = ? AND process_type = ?",
                String.class, enterCd, CodeGroups.LEAVE_OF_ABSENCE_TYPE, InsuranceLeaveService.PARENTAL);
    }

    List<LeaveSettlement.Leave> insuranceLeaves(String enterCd, YearMonth month) {
        return jdbc.query("""
                SELECT emp_id, leave_id, insurance, start_date, end_date, reduction_yn, installment_request_date
                FROM pay_insurance_leave WHERE enter_cd=? AND status='ACTIVE' AND start_date<=?
                  AND (end_date IS NULL OR end_date>=? OR insurance='HEALTH')
                ORDER BY emp_id, start_date
                """, (rs, i) -> new LeaveSettlement.Leave(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class), "Y".equals(rs.getString(6)),
                rs.getObject(7, LocalDate.class)), enterCd, java.sql.Date.valueOf(month.atEndOfMonth()),
                java.sql.Date.valueOf(month.atDay(1)));
    }

    List<LeaveSettlement.Prior> balances(String enterCd, YearMonth month) {
        return jdbc.query("""
                SELECT emp_id, source_id, insurance, payer, balance, installment_no, installment_count, scheduled
                FROM (SELECT b.*, ROW_NUMBER() OVER (PARTITION BY emp_id,source_id,insurance,payer
                          ORDER BY pay_month DESC, run_id DESC) rn
                      FROM pay_ins_settlement_balance b
                      WHERE enter_cd=? AND source_kind='LEAVE' AND pay_month<?)
                WHERE rn=1 AND balance>0
                """, (rs, i) -> new LeaveSettlement.Prior(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getString(4), rs.getLong(5), rs.getInt(6), rs.getInt(7), rs.getLong(8)), enterCd, month.format(YYYYMM));
    }

    List<InsuranceAdjustment> adjustments(String enterCd, YearMonth month) {
        return jdbc.query("""
                SELECT a.adjustment_id,a.emp_id,a.source_kind,a.insurance,a.payer,a.amount,a.payment_plan,
                       a.origin_month,NVL(b.applied,0),NVL(b.paid_count,0)
                FROM pay_ins_adjustment a LEFT JOIN (
                    SELECT enter_cd,source_kind,source_id,SUM(applied) applied,COUNT(*) paid_count
                    FROM pay_ins_settlement_balance WHERE enter_cd=? AND pay_month<? AND source_kind IN ('GENERAL','ANNUAL')
                    GROUP BY enter_cd,source_kind,source_id
                ) b ON b.enter_cd=a.enter_cd AND b.source_kind=a.source_kind AND b.source_id=a.adjustment_id
                WHERE a.enter_cd=? AND a.origin_month<=? AND a.amount<>NVL(b.applied,0)
                """, (r,i) -> new InsuranceAdjustment(r.getLong(1),r.getLong(2),r.getString(3),r.getString(4),
                r.getString(5),r.getLong(6),InsuranceAdjustment.parse(r.getString(7),r.getLong(6),
                YearMonth.parse(r.getString(8),YYYYMM)),r.getLong(9),r.getInt(10)),
                enterCd,month.format(YYYYMM),enterCd,month.format(YYYYMM));
    }

    void insertAdjustments(String enterCd, long runId, List<InsuranceAdjustment.Posting> postings) {
        for (var posting : postings) {
            var source = posting.source();
            var payment = posting.payment();
            boolean first = source.paidCount() == 0;
            // 파일 되돌리기와 계산 결과 저장을 직렬화한다.
            jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd=? FOR UPDATE", String.class, enterCd);
            int inserted = jdbc.update("""
                    INSERT INTO pay_ins_settlement (enter_cd,run_id,emp_id,source_kind,source_id,insurance,payer,
                        period_from,period_to,opening_balance,principal,applied,included_notice,
                        installment_no,installment_count,scheduled)
                    SELECT enter_cd,?,emp_id,source_kind,adjustment_id,insurance,payer,period_from,period_to,
                           ?,?,?,?,?,?,? FROM pay_ins_adjustment WHERE enter_cd=? AND adjustment_id=?
                    """, runId, first ? 0 : source.amount()-source.applied(), first ? source.amount() : 0,
                    payment.amount(), payment.included() ? payment.amount() : 0,
                    source.paidCount()+1,source.plan().size(),payment.amount(),enterCd,source.id());
            if (inserted != 1) throw PayrollInputException.conflict("보험 정산 원본이 변경됐어요. 다시 계산해 주세요");
        }
    }

    List<DeductionCarry.Debt> debts(String enterCd, YearMonth month) {
        return jdbc.query("""
                SELECT b.emp_id,b.source_id,b.insurance,b.period_from,d.item_code,d.item_name,
                       b.balance,b.installment_no,b.installment_count,b.scheduled
                FROM (SELECT s.*,ROW_NUMBER() OVER (PARTITION BY emp_id,source_id,insurance
                      ORDER BY pay_month DESC,run_id DESC) rn FROM pay_ins_settlement_balance s
                      WHERE enter_cd=? AND source_kind='DEDUCT' AND pay_month<?) b
                JOIN pay_result_deduct d ON d.enter_cd=b.enter_cd AND d.run_id=b.source_id
                      AND d.emp_id=b.emp_id AND TO_CHAR(d.sort_seq)=b.insurance
                WHERE b.rn=1 AND b.balance>0
                """, (rs, n) -> new DeductionCarry.Debt(rs.getLong(1), rs.getLong(2), rs.getString(3),
                rs.getDate(4).toLocalDate(), rs.getString(5), rs.getString(6), rs.getLong(7), rs.getInt(8),
                rs.getInt(9), rs.getLong(10)), enterCd, month.format(YYYYMM));
    }

    java.util.Map<Long, Long> carryBalances(String enterCd, long runId) {
        return jdbc.query("""
                SELECT emp_id,SUM(opening_balance+principal-applied) FROM pay_ins_settlement
                WHERE enter_cd=? AND run_id=? AND source_kind='DEDUCT' GROUP BY emp_id
                """, rs -> {
                    var balances = new java.util.HashMap<Long, Long>();
                    while (rs.next()) balances.put(rs.getLong(1), rs.getLong(2));
                    return balances;
                }, enterCd, runId);
    }

    void defer(String enterCd, long runId, long empId, LocalDate day, DeductionCarry.Reduction reduction) {
        long amount = reduction.amount();
        int count = (int) Math.min(amount, reduction.count());
        jdbc.update("""
                INSERT INTO pay_ins_settlement (enter_cd,run_id,emp_id,source_kind,source_id,insurance,payer,
                    period_from,opening_balance,principal,applied,installment_no,installment_count,scheduled)
                SELECT enter_cd,run_id,emp_id,'DEDUCT',run_id,TO_CHAR(sort_seq),'EMPLOYEE',?,0,?,0,0,?,?
                FROM pay_result_deduct WHERE enter_cd=? AND run_id=? AND emp_id=? AND item_code=?
                """, java.sql.Date.valueOf(day), amount, count, amount / count, enterCd, runId, empId, reduction.code());
        if (jdbc.update("""
                UPDATE pay_result_deduct SET amount=amount-?,basis_text=SUBSTR(? || basis_text,1,1000)
                WHERE enter_cd=? AND run_id=? AND emp_id=? AND item_code=? AND amount>=?
                """, amount, String.format("공제 이월 %,d원 · ", amount), enterCd, runId, empId, reduction.code(), amount) != 1) {
            throw PayrollInputException.conflict("공제 내역이 바뀌었어요. 다시 계산해 주세요");
        }
    }

    void recover(String enterCd, long runId, DeductionCarry.Movement m) {
        var d = m.debt();
        jdbc.update("""
                INSERT INTO pay_ins_settlement (enter_cd,run_id,emp_id,source_kind,source_id,insurance,payer,
                    period_from,opening_balance,principal,applied,installment_no,installment_count,scheduled)
                VALUES (?,?,?,'DEDUCT',?,?,'EMPLOYEE',?,?,?,?,?,?,?)
                """, enterCd, runId, d.empId(), d.sourceRun(), d.seq(), java.sql.Date.valueOf(d.start()), d.balance(),
                m.principal(), m.applied(), m.number(), d.count(), d.scheduled());
    }

    /** InsuranceAdjustment.apply가 공제에 더한 근로자 정산액만 합산한다(고지 포함분 제외). */
    long employeeAdjustmentPosted(String enterCd, long runId, long empId, String insurance) {
        return jdbc.queryForObject("""
                SELECT NVL(SUM(applied - included_notice), 0) FROM pay_ins_settlement
                WHERE enter_cd=? AND run_id=? AND emp_id=? AND insurance=? AND payer='EMPLOYEE'
                  AND source_kind IN ('GENERAL','ANNUAL')
                """, Long.class, enterCd, runId, empId, insurance);
    }

    /** 이 차수 계산에서 사원·보험의 근로자 휴직 정산 이동(적용액, 고지 포함분, 원장 포함분). 계산이 소비한 순서(휴직 시작일)대로. */
    List<long[]> leaveEmployeeMovements(String enterCd, long runId, long empId, String insurance) {
        return jdbc.query("""
                SELECT applied, included_notice, included_input FROM pay_ins_settlement
                WHERE enter_cd=? AND run_id=? AND emp_id=? AND insurance=? AND source_kind='LEAVE' AND payer='EMPLOYEE'
                ORDER BY period_from, source_id
                """, (rs, i) -> new long[] {rs.getLong(1), rs.getLong(2), rs.getLong(3)}, enterCd, runId, empId, insurance);
    }

    void insertMovements(String enterCd, long runId, List<LeaveSettlement.Movement> movements) {
        for (var m : movements) {
            var l = m.leave();
            jdbc.update("""
                    INSERT INTO pay_ins_settlement (enter_cd,run_id,emp_id,source_kind,source_id,insurance,payer,
                        period_from,period_to,opening_balance,principal,applied,included_notice,included_input,
                        installment_no,installment_count,scheduled)
                    VALUES (?,?,?,'LEAVE',?,?,?,?,?,?,?,?,?,?,?,?,?)
                    """, enterCd, runId, l.empId(), l.id(), m.insurance(), m.payer(), java.sql.Date.valueOf(l.start()),
                    l.end() == null ? null : java.sql.Date.valueOf(l.end()), m.balance() + m.applied() - m.principal(),
                    m.principal(), m.applied(), m.notice(),
                    m.input(), m.number(), m.count(), m.scheduled());
        }
    }

    public record ResultRow(long empId, long gross, long taxable, long nontax, int warningCount, long calcVersion,
            String calculatedBy, LocalDateTime calculatedAt, Long incomeTax, Long localTax, String taxBasis) {
    }

    public record ItemRow(long empId, String itemCode, String itemName, int sortSeq, long amount, Long quantity,
            long taxable, long nontax, String nontaxKind, String basisText) {
    }

    public record WarningRow(long empId, int seq, String itemCode, String warnCode, String message) {
    }

    /**
     * 다음 계산 버전(차수 안에서 1, 2, …)을 정하고 pay_run.calc_version 에 남긴다. 조정으로 결과를 지워도(무효화) 버전이
     * 1로 돌아가지 않아, 오래된 화면의 버전 검사(공제 이월 등)가 새 결과에 통과하지 않는다. 호출자는 차수 잠금을 쥐고 있다.
     */
    public long nextVersion(String enterCd, long runId) {
        Long v = jdbc.queryForObject("SELECT GREATEST(NVL((SELECT MAX(calc_version) FROM pay_result WHERE enter_cd = ?"
                + " AND run_id = ?), 0), NVL((SELECT calc_version FROM pay_run WHERE enter_cd = ? AND run_id = ?), 0)) + 1"
                + " FROM dual", Long.class, enterCd, runId, enterCd, runId);
        long next = v == null ? 1L : v;
        jdbc.update("UPDATE pay_run SET calc_version = ? WHERE enter_cd = ? AND run_id = ?", next, enterCd, runId);
        return next;
    }

    /** 이전 결과를 지운다(항목·경고는 ON DELETE CASCADE). */
    public void deleteRun(String enterCd, long runId) {
        jdbc.update("DELETE FROM pay_result WHERE enter_cd = ? AND run_id = ?", enterCd, runId);
    }

    /**
     * 같은 한도 기간(MONTH: 같은 귀속월, YEAR: 같은 해)에 다른 차수가 이미 쓴 비과세 금액(설계 4.1 5단계).
     * 이 차수의 결과는 다시 계산하며 지우므로 빼고 센다.
     */
    public long usedNontax(String enterCd, long empId, String kind, long exceptRunId, YearMonth from, YearMonth to) {
        // 당월 입력과 소급분이 한 결과 행에 섞인 경우 당월분만 그 행의 종류로 집계한다.
        Long current = jdbc.queryForObject("""
                SELECT NVL(SUM(i.nontax - NVL((
                    SELECT SUM(l.nontax_diff)
                    FROM pay_retro_batch b
                    JOIN pay_retro_line l ON l.enter_cd = b.enter_cd AND l.batch_id = b.batch_id
                    JOIN pay_retro_setting s ON s.enter_cd = b.enter_cd
                    WHERE b.enter_cd = i.enter_cd AND b.run_id = i.run_id AND l.emp_id = i.emp_id
                      AND s.nontax_item_code = i.item_code AND b.status = 'APPLIED' AND l.status = 'ACTIVE'
                ), 0)), 0)
                FROM pay_result_item i JOIN pay_run r ON r.enter_cd = i.enter_cd AND r.run_id = i.run_id
                WHERE i.enter_cd = ? AND i.emp_id = ? AND i.nontax_kind = ? AND i.run_id <> ?
                  AND r.pay_month BETWEEN ? AND ?
                """, Long.class, enterCd, empId, kind, exceptRunId, from.format(YYYYMM), to.format(YYYYMM));
        if (from.equals(to)) return current;
        // 연간 한도는 원래 항목의 종류별로 소급 차액을 포함한다(종류별 근거는 payroll_nontax_kind.legal_basis).
        // 지급 차수 자체의 소급액도 포함하되, 원래 차수를 다시 계산할 때는 그 달 전체를 재판정하므로 제외한다.
        Long retro = jdbc.queryForObject("""
                SELECT NVL(SUM(i.diff_nontax), 0)
                FROM pay_retro_item i
                JOIN pay_retro_line l ON l.enter_cd = i.enter_cd AND l.batch_id = i.batch_id
                    AND l.emp_id = i.emp_id AND l.orig_month = i.orig_month
                JOIN pay_retro_batch b ON b.enter_cd = l.enter_cd AND b.batch_id = l.batch_id
                WHERE i.enter_cd = ? AND i.emp_id = ? AND i.nontax_kind = ? AND l.orig_run_id <> ?
                  AND i.orig_month BETWEEN ? AND ? AND b.status = 'APPLIED' AND l.status = 'ACTIVE'
                """, Long.class, enterCd, empId, kind, exceptRunId, from.format(YYYYMM), to.format(YYYYMM));
        return current + retro;
    }

    void saveReportAmounts(String enterCd, long runId, long empId, long taxable, long nontax) {
        jdbc.update("UPDATE pay_result SET report_taxable = ?, report_nontax = ?"
                + " WHERE enter_cd = ? AND run_id = ? AND emp_id = ?", taxable, nontax, enterCd, runId, empId);
    }

    /** tax 가 null 이면 세액 칸을 비운다(계산하지 못함, 경고 행에 사유). */
    public void insert(String enterCd, long runId, PayCalcEngine.Result r, List<String> nontaxKinds,
            IncomeTaxCalculator.Tax tax, long version, String actor) {
        insertResult(enterCd, runId, r, nontaxKinds, tax == null ? null : tax.incomeTax(),
                tax == null ? null : tax.localTax(), tax == null ? null : tax.basis(), null, version, actor);
    }

    void insertResult(String enterCd, long runId, PayCalcEngine.Result r, List<String> nontaxKinds,
            Long income, Long local, String basis, Long batch, long version, String actor) {
        jdbc.update("INSERT INTO pay_result (enter_cd, run_id, emp_id, gross, taxable, nontax, income_tax, local_tax,"
                + " tax_basis, warning_count, calc_version, calculated_by, ext_batch_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                enterCd, runId, r.empId(), r.gross(), r.taxable(), r.nontax(), income, local, cut(basis, 500),
                (int) r.warnings().stream().filter(w -> !w.note()).count(),
                version, actor, new org.springframework.jdbc.core.SqlParameterValue(java.sql.Types.NUMERIC, batch));
        int seq = 0;
        for (PayCalcEngine.Line l : r.lines()) {
            String ids = l.inputIds().isEmpty() ? null
                    : l.inputIds().stream().map(String::valueOf).collect(Collectors.joining(","));
            jdbc.update("INSERT INTO pay_result_item (enter_cd, run_id, emp_id, item_code, item_name, sort_seq,"
                    + " amount, quantity, taxable, nontax, nontax_kind, basis_text, input_ids)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, runId, r.empId(), l.code(),
                    l.name(), seq, l.amount(), l.quantity(), l.taxable(), l.nontax(), nontaxKinds.get(seq),
                    cut(l.basis(), 1000), cut(ids, 4000));
            seq++;
        }
        int w = 0;
        for (PayCalcEngine.Warning x : r.warnings()) {
            jdbc.update("INSERT INTO pay_result_warning (enter_cd, run_id, emp_id, seq, item_code, warn_code, message)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?)", enterCd, runId, r.empId(), w++, x.itemCode(), x.code(),
                    cut(x.message(), 500));
        }
    }

    public List<ResultRow> results(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, gross, taxable, nontax, warning_count, calc_version, calculated_by,"
                + " calculated_at, income_tax, local_tax, tax_basis FROM pay_result WHERE enter_cd = ? AND run_id = ?"
                + " ORDER BY emp_id",
                (rs, n) -> new ResultRow(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getInt(5),
                        rs.getLong(6), rs.getString(7), rs.getTimestamp(8).toLocalDateTime(),
                        rs.getObject(9) == null ? null : rs.getLong(9), rs.getObject(10) == null ? null : rs.getLong(10),
                        rs.getString(11)), enterCd, runId);
    }

    /** 연간 누계 한 묶음: 차수 계산 방식(INTERNAL·EXTERNAL)별 합계. 세액 합계는 세액이 있는 행만 더한다. */
    public record YearTotalRow(String calcMode, long taxable, long nontax, long incomeTax, long localTax,
            long npEmp, long hiEmp, long ltcEmp, long eiEmp, int runCount) {
    }

    /**
     * 사원의 귀속 연도 확정 결과 합계(설계 6.5). 확정(CONFIRMED)·지급(PAID) 차수만 더한다 — 계산 중인 차수는 바뀔 수 있다.
     * 외부 결과도 확정 시 pay_result 로 옮기므로(설계 6.4) 차수의 calc_mode 로 출처를 나눈다.
     */
    public List<YearTotalRow> yearTotals(String enterCd, long empId, int year) {
        return jdbc.query("SELECT r.calc_mode, NVL(SUM(p.taxable), 0), NVL(SUM(p.nontax), 0),"
                + " NVL(SUM(p.income_tax), 0), NVL(SUM(p.local_tax), 0),"
                + " NVL(SUM(i.np), 0), NVL(SUM(i.hi), 0), NVL(SUM(i.ltc), 0), NVL(SUM(i.ei), 0), COUNT(*)"
                + " FROM pay_result p JOIN pay_run r ON r.enter_cd = p.enter_cd AND r.run_id = p.run_id"
                // 보험별 행 때문에 차수 수와 급여·세액이 중복되지 않도록 먼저 합산한다.
                + " LEFT JOIN (SELECT enter_cd, run_id, emp_id,"
                + " SUM(CASE WHEN insurance = 'NATIONAL_PENSION' THEN employee_amount END) np,"
                + " SUM(CASE WHEN insurance = 'HEALTH' THEN employee_amount END) hi,"
                + " SUM(CASE WHEN insurance = 'LONG_TERM_CARE' THEN employee_amount END) ltc,"
                + " SUM(CASE WHEN insurance = 'EMPLOYMENT' THEN employee_amount END) ei"
                + " FROM pay_result_insurance GROUP BY enter_cd, run_id, emp_id) i"
                + " ON i.enter_cd = p.enter_cd AND i.run_id = p.run_id AND i.emp_id = p.emp_id"
                + " WHERE p.enter_cd = ? AND p.emp_id = ? AND r.pay_month BETWEEN ? AND ?"
                + " AND r.stage IN ('CONFIRMED', 'PAID') GROUP BY r.calc_mode ORDER BY r.calc_mode",
                (rs, n) -> new YearTotalRow(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                        rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getLong(9), rs.getInt(10)),
                enterCd, empId, year + "01", year + "12");
    }

    /**
     * 평균임금 출처 한 행(#463): 확정·지급 차수의 사원 결과. wage 는 귀속월 말일에 적용되는 급여항목 버전이 평균임금
     * 산입(pay_item.average_wage_yn = 'Y')인 지급 항목 금액만 더한 값이다(근로기준법 제2조제1항제6호 '임금의 총액' —
     * 산입하지 않는 지급은 항목 설정으로 뺀다). unmatchedItems 는 그 달에 맞는 지급 항목 버전을 찾지 못한 결과 항목 수
     * (산입 여부를 알 수 없어 호출자가 '확인 필요'로 돌린다).
     */
    public record WageResultRow(long runId, String payMonth, String runKind, String calcMode, LocalDate payDate,
            long wage, int unmatchedItems) {
    }

    /** 귀속월 fromMonth~toMonth(YYYYMM) 의 상여 아닌(REGULAR·OTHER) 확정·지급 차수 결과. */
    public List<WageResultRow> wageResults(String enterCd, long empId, String fromMonth, String toMonth) {
        return jdbc.query(WAGE_RESULT_SQL + " AND r.run_kind <> 'BONUS' AND r.pay_month BETWEEN ? AND ?"
                + WAGE_RESULT_GROUP + " ORDER BY r.pay_month, r.run_id", WAGE_RESULT_MAPPER, enterCd, empId,
                fromMonth, toMonth);
    }

    /** 지급일이 from~to 인 상여(BONUS) 확정·지급 차수 결과. */
    public List<WageResultRow> bonusResults(String enterCd, long empId, LocalDate from, LocalDate to) {
        return jdbc.query(WAGE_RESULT_SQL + " AND r.run_kind = 'BONUS' AND r.pay_date BETWEEN ? AND ?"
                + WAGE_RESULT_GROUP + " ORDER BY r.pay_date, r.run_id", WAGE_RESULT_MAPPER, enterCd, empId,
                java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    }

    record LeavePayment(long runId, LocalDate payDate, long amount) {}

    List<LeavePayment> leavePayments(String enterCd, long empId, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT r.run_id, r.pay_date, SUM(i.amount)" + RESULT_ITEMS
                + " AND v.premium_kind = 'ANNUAL_LEAVE_UNUSED_DAY' AND r.pay_date BETWEEN ? AND ?"
                + " GROUP BY r.run_id, r.pay_date HAVING SUM(i.amount) <> 0 ORDER BY r.pay_date, r.run_id",
                (rs, n) -> new LeavePayment(rs.getLong(1), rs.getDate(2).toLocalDate(), rs.getLong(3)),
                enterCd, empId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
    }

    /** 항목 버전은 급여 계산과 같은 기준일(귀속월 말일, PayCalcService)로 고른다. */
    private static final String RESULT_ITEMS = " FROM pay_result p JOIN pay_run r ON r.enter_cd = p.enter_cd AND r.run_id = p.run_id"
            + " LEFT JOIN pay_result_item i ON i.enter_cd = p.enter_cd AND i.run_id = p.run_id AND i.emp_id = p.emp_id"
            + " LEFT JOIN pay_item v ON v.enter_cd = i.enter_cd AND v.item_code = i.item_code AND v.item_kind = 'PAY'"
            + " AND v.effective_from <= LAST_DAY(TO_DATE(r.pay_month, 'YYYYMM'))"
            + " AND (v.effective_to IS NULL OR v.effective_to >= LAST_DAY(TO_DATE(r.pay_month, 'YYYYMM')))"
            + " WHERE p.enter_cd = ? AND p.emp_id = ? AND r.stage IN ('CONFIRMED', 'PAID')";

    // 고용노동부 답변 1350: 연차수당은 별도 가산하므로 월 임금과 중복 산입하지 않는다.
    private static final String WAGE_RESULT_SQL = "SELECT r.run_id, r.pay_month, r.run_kind, r.calc_mode, r.pay_date,"
            + " NVL(SUM(CASE WHEN v.average_wage_yn = 'Y' AND (v.premium_kind IS NULL"
            + " OR v.premium_kind <> 'ANNUAL_LEAVE_UNUSED_DAY') THEN i.amount END), 0),"
            + " COUNT(CASE WHEN i.item_code IS NOT NULL AND v.pay_item_id IS NULL THEN 1 END)"
            + RESULT_ITEMS;

    private static final String WAGE_RESULT_GROUP = " GROUP BY r.run_id, r.pay_month, r.run_kind, r.calc_mode,"
            + " r.pay_date";

    private static final org.springframework.jdbc.core.RowMapper<WageResultRow> WAGE_RESULT_MAPPER = (rs, n) ->
            new WageResultRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                    rs.getDate(5).toLocalDate(), rs.getLong(6), rs.getInt(7));

    public List<ItemRow> items(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, item_code, item_name, sort_seq, amount, quantity, taxable, nontax,"
                + " nontax_kind, basis_text FROM pay_result_item WHERE enter_cd = ? AND run_id = ?"
                + " ORDER BY emp_id, sort_seq", (rs, n) -> {
                    long q = rs.getLong(6);
                    Long quantity = rs.wasNull() ? null : q;
                    return new ItemRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getLong(5),
                            quantity, rs.getLong(7), rs.getLong(8), rs.getString(9), rs.getString(10));
                }, enterCd, runId);
    }

    /** 4대보험 결과 한 행(V145, #418). employeeAmount = premium + settleAmount(원장 정산). */
    public record InsuranceRow(long empId, String insurance, long baseApplied, long premium, long settleAmount,
            long employeeAmount, long employerAmount, boolean exempt, String basisText) {
    }

    /** pay_result 행을 넣은 뒤 부른다(FK). */
    public void insertInsurances(String enterCd, long runId, List<InsuranceRow> rows) {
        for (InsuranceRow i : rows) {
            jdbc.update("INSERT INTO pay_result_insurance (enter_cd, run_id, emp_id, insurance, base_applied, premium,"
                    + " settle_amount, employee_amount, employer_amount, exempt_yn, basis_text)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, runId, i.empId(), i.insurance(),
                    i.baseApplied(), i.premium(), i.settleAmount(), i.employeeAmount(), i.employerAmount(),
                    i.exempt() ? "Y" : "N", cut(i.basisText(), 1000));
        }
    }

    /** 공제 항목 결과 한 줄(V151). inputIds = 원장 행 번호(고정 공제만이면 빈 목록). */
    public record DeductRow(long empId, String itemCode, String itemName, long amount, String basisText, List<Long> inputIds) {
    }

    public void insertDeductions(String enterCd, long runId, List<DeductRow> rows) {
        int seq = 0;
        for (DeductRow d : rows) {
            String ids = d.inputIds().isEmpty() ? null
                    : cut(String.join(",", d.inputIds().stream().map(String::valueOf).toList()), 4000);
            jdbc.update("INSERT INTO pay_result_deduct (enter_cd, run_id, emp_id, item_code, item_name, sort_seq, amount,"
                    + " basis_text, input_ids) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, runId, d.empId(), d.itemCode(),
                    cut(d.itemName(), 100), ++seq, d.amount(), cut(d.basisText(), 1000), ids);
        }
    }

    public List<DeductRow> deductions(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, item_code, item_name, amount, basis_text FROM pay_result_deduct"
                + " WHERE enter_cd = ? AND run_id = ? ORDER BY emp_id, sort_seq",
                (rs, n) -> new DeductRow(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                        List.of()), enterCd, runId);
    }

    public List<InsuranceRow> insurances(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, insurance, base_applied, premium, settle_amount, employee_amount,"
                + " employer_amount, exempt_yn, basis_text FROM pay_result_insurance WHERE enter_cd = ? AND run_id = ?"
                + " ORDER BY emp_id, CASE insurance WHEN 'NATIONAL_PENSION' THEN 1 WHEN 'HEALTH' THEN 2"
                + " WHEN 'LONG_TERM_CARE' THEN 3 WHEN 'EMPLOYMENT' THEN 4 ELSE 5 END",
                (rs, n) -> new InsuranceRow(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4),
                        rs.getLong(5), rs.getLong(6), rs.getLong(7), "Y".equals(rs.getString(8)), rs.getString(9)),
                enterCd, runId);
    }

    public List<WarningRow> warnings(String enterCd, long runId) {
        return jdbc.query("SELECT emp_id, seq, item_code, warn_code, message FROM pay_result_warning"
                + " WHERE enter_cd = ? AND run_id = ? ORDER BY emp_id, seq",
                (rs, n) -> new WarningRow(rs.getLong(1), rs.getInt(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)), enterCd, runId);
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
