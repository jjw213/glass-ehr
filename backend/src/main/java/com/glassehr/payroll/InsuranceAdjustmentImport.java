package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class InsuranceAdjustmentImport implements ImportTarget<InsuranceAdjustmentImport.Item> {
    static final ImportColumn REF = new ImportColumn("원본번호", true, "개인정보 없는 문서 식별자", "A-001", true);
    static final ImportColumn KIND = new ImportColumn("구분", true, "일반 또는 연말정산", "연말정산", true);
    static final ImportColumn ORIGIN = new ImportColumn("발생월", true, "YYYY-MM", "2026-04", true);
    static final ImportColumn FROM = new ImportColumn("대상시작일", true, "YYYY-MM-DD", "2025-01-01", true);
    static final ImportColumn TO = new ImportColumn("대상종료일", true, "YYYY-MM-DD", "2025-12-31", true);
    static final ImportColumn PAYER = new ImportColumn("부담", true, "근로자 또는 사업주", "근로자", true);
    static final ImportColumn AMOUNT = new ImportColumn("정산액", true, "추징 양수, 환급 음수", "300", false);
    static final ImportColumn PLAN = new ImportColumn("확정일정", true, "월:금액을 |로 구분. 고지에 포함된 금액 앞에 N",
            "2026-04:N150|2026-05:150", false);
    private final JdbcTemplate jdbc;
    private final PayEmpInfoStore employees;

    public InsuranceAdjustmentImport(JdbcTemplate jdbc, PayEmpInfoStore employees) {
        this.jdbc = jdbc;
        this.employees = employees;
    }

    public String key() { return "PAY_INS_ADJUSTMENT"; }
    public String templateFileName() { return "insurance-adjustment.csv"; }
    public List<ImportColumn> columns() {
        return List.of(REF, KIND, PayInsuranceNoticeImportTarget.EMP_NO, ORIGIN, FROM, TO,
                PayInsuranceNoticeImportTarget.INSURANCE, PAYER, AMOUNT, PLAN);
    }

    record Item(String ref, String kind, long empId, String origin, LocalDate start, LocalDate end,
            String insurance, String payer, long amount, String plan) {}

    public Checker<Item> checker(String enterCd) {
        var seen = new HashSet<String>();
        return row -> {
            String ref = row.text(REF);
            String kind = PayInsuranceBaseImportTarget.code(row.text(KIND), Map.of("일반","GENERAL","연말정산","ANNUAL"));
            String code = PayInsuranceBaseImportTarget.code(row.text(PayInsuranceNoticeImportTarget.INSURANCE),
                    PayInsuranceBaseImportTarget.INSURANCE_NAMES);
            String payer = PayInsuranceBaseImportTarget.code(row.text(PAYER), Map.of("근로자","EMPLOYEE","사업주","EMPLOYER"));
            String no = row.text(PayInsuranceNoticeImportTarget.EMP_NO);
            Long emp = no == null ? null : employees.empIdByNo(enterCd, no).orElse(null);
            Long amount = row.longValue(AMOUNT);
            if (emp == null) row.error("등록된 사번을 입력해 주세요");
            if (ref == null || !ref.matches("[A-Za-z0-9_-]{1,40}")) row.error("원본번호는 영문·숫자·하이픈·밑줄 40자 이내예요");
            if (kind == null || payer == null || code == null
                    || ("ANNUAL".equals(kind) && !"HEALTH".equals(code) && !"LONG_TERM_CARE".equals(code))
                    || ("INDUSTRIAL_ACCIDENT".equals(code) && !"EMPLOYER".equals(payer))) {
                row.error("구분·보험·부담을 확인해 주세요. 연말정산은 건강보험과 장기요양만 가능해요");
            }
            if (amount == null || amount == 0 || amount < -999999999999999L || amount > 999999999999999L)
                row.error("정산액은 0이 아닌 15자리 이내 원 단위 정수예요");
            if (!row.errors().isEmpty()) return null;
            try {
                var month = YearMonth.parse(String.valueOf(row.text(ORIGIN)));
                var start = LocalDate.parse(String.valueOf(row.text(FROM)));
                var end = LocalDate.parse(String.valueOf(row.text(TO)));
                if (start.isAfter(end) || start.getYear()<1 || end.getYear()>9999 || month.getYear()<1
                        || month.getYear()>9999) throw new IllegalArgumentException();
                String plan = row.text(PLAN);
                InsuranceAdjustment.parse(plan, amount, month);
                if (!seen.add(ref + "|" + emp + "|" + code + "|" + payer)) {
                    row.error("파일에 같은 원본·사번·보험·부담이 중복돼요");
                    return null;
                }
                var item = new Item(ref, kind, emp, month.toString().replace("-", ""), start, end, code, payer, amount, plan);
                if (!existing(enterCd, item).isEmpty()) {
                    row.error("이미 등록된 원본·사번·보험·부담이에요. 기존 반영 이력을 확인해 주세요");
                    return null;
                }
                return item;
            } catch (DateTimeException | IllegalArgumentException ex) {
                row.error("발생월·대상 기간과 확정일정의 월 순서, 금액 부호·합계를 확인해 주세요");
                return null;
            }
        };
    }

    private List<Long> existing(String enterCd, Item item) {
        return jdbc.queryForList("""
                SELECT adjustment_id FROM pay_ins_adjustment
                WHERE enter_cd=? AND emp_id=? AND reference_no=? AND insurance=? AND payer=?
                """, Long.class, enterCd, item.empId, item.ref, item.insurance, item.payer);
    }

    public Applied apply(String enterCd, Item item, RequestActor actor) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd=? FOR UPDATE", String.class, enterCd);
        if (!existing(enterCd, item).isEmpty()) throw PayrollInputException.conflict("이미 등록된 정산 원본이에요");
        jdbc.update("""
                INSERT INTO pay_ins_adjustment (enter_cd,emp_id,reference_no,source_kind,insurance,payer,
                    origin_month,period_from,period_to,amount,payment_plan,created_by) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, enterCd, item.empId, item.ref, item.kind, item.insurance, item.payer, item.origin,
                java.sql.Date.valueOf(item.start), java.sql.Date.valueOf(item.end), item.amount, item.plan, actor.actorId());
        return new Applied(existing(enterCd, item).get(0), item.ref + " " + item.insurance + " " + item.payer, item.empId);
    }

    public void undo(String enterCd, long id, String label, RequestActor actor) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd=? FOR UPDATE", String.class, enterCd);
        int deleted = jdbc.update("""
                DELETE FROM pay_ins_adjustment a WHERE enter_cd=? AND adjustment_id=?
                  AND NOT EXISTS (SELECT 1 FROM pay_ins_settlement s WHERE s.enter_cd=a.enter_cd
                       AND s.source_kind=a.source_kind AND s.source_id=a.adjustment_id)
                """, enterCd, id);
        if (deleted != 1) throw new DataImportException(HttpStatus.CONFLICT, "급여 계산에 사용된 원본은 되돌릴 수 없어요");
    }

    public record History(long id, String ref, String kind, long empId, String empNo, String name,
            String insurance, String payer, LocalDate start, LocalDate end, long amount, String plan,
            Long runId, String month, int installment, long applied, long included, long balance) {}

    List<History> history(String enterCd, YearMonth origin) {
        return jdbc.query("""
                SELECT a.adjustment_id,a.reference_no,a.source_kind,a.emp_id,e.emp_no,e.emp_name,a.insurance,
                       a.payer,a.period_from,a.period_to,a.amount,a.payment_plan,b.run_id,b.pay_month,
                       b.installment_no,b.applied,b.included_notice,NVL(b.balance,a.amount)
                FROM pay_ins_adjustment a JOIN employee e ON e.enter_cd=a.enter_cd AND e.emp_id=a.emp_id
                LEFT JOIN pay_ins_settlement_balance b ON b.enter_cd=a.enter_cd AND b.source_kind=a.source_kind
                    AND b.source_id=a.adjustment_id AND b.emp_id=a.emp_id AND b.insurance=a.insurance AND b.payer=a.payer
                WHERE a.enter_cd=? AND a.origin_month=? ORDER BY e.emp_no,a.adjustment_id,b.pay_month
                """, (r,i) -> new History(r.getLong(1),r.getString(2),r.getString(3),r.getLong(4),r.getString(5),
                r.getString(6),r.getString(7),r.getString(8),r.getDate(9).toLocalDate(),r.getDate(10).toLocalDate(),
                r.getLong(11),r.getString(12),r.getObject(13,Long.class),r.getString(14),r.getInt(15),r.getLong(16),
                r.getLong(17),r.getLong(18)), enterCd, origin.toString().replace("-", ""));
    }
}
