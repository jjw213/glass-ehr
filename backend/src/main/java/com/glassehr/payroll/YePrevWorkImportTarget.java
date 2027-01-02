package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.YearEndSettlementStore.Employment;
import com.glassehr.payroll.YearEndSettlementStore.PrevWork;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 종(전)근무지 소득 일괄 등록(#563, docs/year-end-settlement-design.md 2장). 한 행 = 한 사원의 다른 근무처 증빙 하나.
 * <ul>
 *   <li>법인 소속(세션 법인의 사번), 귀속연도 안의 근무기간, 사업자등록번호 10자리, 증빙번호를 확인한다.</li>
 *   <li>이 법인(법인 등록번호·지급자·제출자 매핑)의 사업자번호는 거부한다 — 현 근무지 중간 구독 자료는 기초 데이터(pay_opening_month)로 넣는다.</li>
 *   <li>같은 사원·사업자번호·증빙번호는 파일 안과 이미 등록한 것 모두 중복으로 거부한다. 정정은 기존 건을 지운 뒤 다시 올린다.</li>
 *   <li>지급총액 = 과세급여 + 비과세급여 인지 확인한다(항목 누락·합계 검사). 월별 근거가 없는 합계는 월로 나누지 않는다.</li>
 *   <li>현 근무지 근무기간과 겹쳐도 거부하지 않고 경고만 한다(설계 2장 3번).</li>
 *   <li>금액 열은 미리보기에 보이지 않고(shown=false) 오류 문구에도 쓰지 않는다.</li>
 * </ul>
 */
@Component
public class YePrevWorkImportTarget implements ImportTarget<PrevWork> {

    public static final String KEY = "YE_PREV_WORK";

    static final ImportColumn EMP_NO = col("사번", "이미 등록된 사원의 사번", "S0120260001");
    static final ImportColumn YEAR = col("귀속연도", "YYYY", "2026");
    static final ImportColumn COMPANY = col("근무처명", "종(전)근무지 이름", "가나상사");
    static final ImportColumn BIZ_NO = col("사업자등록번호", "숫자 10자리(- 허용)", "000-00-00000");
    static final ImportColumn FROM = col("근무시작일", "YYYY-MM-DD, 귀속연도 안", "2026-01-01");
    static final ImportColumn TO = col("근무종료일", "YYYY-MM-DD, 귀속연도 안", "2026-03-31");
    static final ImportColumn EVIDENCE = col("증빙번호", "근로소득 원천징수영수증 등 증빙을 구별하는 번호", "PREV-001");
    static final ImportColumn TOTAL = amount("지급총액", true);
    static final ImportColumn TAXABLE = amount("과세급여", true);
    static final ImportColumn NONTAX = amount("비과세급여", true);
    static final ImportColumn INCOME_TAX = amount("결정세액_소득세", true);
    static final ImportColumn LOCAL_TAX = amount("결정세액_지방소득세", true);
    static final ImportColumn NP = amount("국민연금근로자분", false);
    static final ImportColumn HI = amount("건강보험근로자분", false);
    static final ImportColumn LTC = amount("장기요양보험근로자분", false);
    static final ImportColumn EI = amount("고용보험근로자분", false);

    static final List<ImportColumn> AMOUNTS = List.of(TOTAL, TAXABLE, NONTAX, INCOME_TAX, LOCAL_TAX, NP, HI, LTC, EI);
    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, YEAR, COMPANY, BIZ_NO, FROM, TO, EVIDENCE, TOTAL, TAXABLE,
            NONTAX, INCOME_TAX, LOCAL_TAX, NP, HI, LTC, EI);

    private static ImportColumn col(String label, String description, String example) {
        return new ImportColumn(label, true, "필수. " + description, example, true);
    }

    private static ImportColumn amount(String label, boolean required) {
        return new ImportColumn(label, required, (required ? "필수. " : "") + "원 단위 0 이상 정수"
                + (required ? "" : ". 비우면 0"), "0", false);
    }

    /** 한 건의 입력(수기·가져오기 공통). 금액은 원 단위 정수. */
    public record Input(String empNo, Integer year, String companyName, String bizNo, LocalDate periodFrom,
            LocalDate periodTo, String evidenceNo, Long totalPay, Long taxable, Long nontax, Long incomeTax,
            Long localTax, Long npEmp, Long hiEmp, Long ltcEmp, Long eiEmp) {
    }

    /** 검사 결과: 오류가 없을 때만 work 가 있다. */
    public record Checked(PrevWork work, List<String> errors, List<String> warnings) {
    }

    private final YearEndSettlementStore store;

    public YePrevWorkImportTarget(YearEndSettlementStore store) {
        this.store = store;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "ye-prev-work-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<PrevWork> checker(String enterCd) {
        Map<String, Optional<Employment>> byNo = new HashMap<>();
        Set<String> own = new HashSet<>(store.ownBizNos(enterCd));
        Set<String> seen = new HashSet<>();
        return row -> {
            Long[] v = new Long[AMOUNTS.size()];
            for (int i = 0; i < v.length; i++) {
                v[i] = row.longValue(AMOUNTS.get(i));
            }
            Integer year = row.integer(YEAR);
            Input in = new Input(row.text(EMP_NO), year, row.text(COMPANY), row.text(BIZ_NO), row.date(FROM),
                    row.date(TO), row.text(EVIDENCE), v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8]);
            if (!row.errors().isEmpty()) {
                return null;
            }
            Checked c = check(enterCd, in, own, byNo, seen, "IMPORT");
            c.errors().forEach(row::error);
            c.warnings().forEach(row::warn);
            return c.work();
        };
    }

    /** 수기 등록도 같은 규칙으로 검사한다. */
    Checked checkOne(String enterCd, Input in, String source) {
        return check(enterCd, in, new HashSet<>(store.ownBizNos(enterCd)), new HashMap<>(), new HashSet<>(), source);
    }

    private Checked check(String enterCd, Input in, Set<String> own, Map<String, Optional<Employment>> byNo,
            Set<String> seen, String source) {
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String empNo = blank(in.empNo());
        String company = blank(in.companyName());
        String evidence = blank(in.evidenceNo());
        String biz = in.bizNo() == null ? null : in.bizNo().replace("-", "").strip();
        if (empNo == null) {
            errors.add("사번을 써 주세요");
        }
        if (in.year() == null) {
            errors.add("귀속연도를 써 주세요");
        }
        if (company == null) {
            errors.add("근무처명을 써 주세요");
        } else if (company.codePointCount(0, company.length()) > 100) {
            errors.add("근무처명은 100자 이내로 써 주세요");
        }
        if (biz == null || !biz.matches("^[0-9]{10}$")) {
            errors.add("사업자등록번호는 숫자 10자리로 써 주세요");
        } else if (own.contains(biz)) {
            errors.add("이 법인의 사업자등록번호예요. 현 근무지 중간 구독 자료는 기초 데이터로 등록해 주세요");
        }
        if (evidence == null) {
            errors.add("증빙번호를 써 주세요");
        } else if (evidence.length() > 50) {
            errors.add("증빙번호는 50자 이내로 써 주세요");
        }
        LocalDate from = in.periodFrom();
        LocalDate to = in.periodTo();
        if (from == null || to == null) {
            errors.add("근무시작일과 근무종료일을 써 주세요");
        } else if (to.isBefore(from)) {
            errors.add("근무종료일이 근무시작일보다 빨라요");
        } else if (in.year() != null && (from.getYear() != in.year() || to.getYear() != in.year())) {
            errors.add("근무기간은 귀속연도(" + in.year() + "년) 안이어야 해요");
        }
        Long[] req = {in.totalPay(), in.taxable(), in.nontax(), in.incomeTax(), in.localTax()};
        String[] reqNames = {"지급총액", "과세급여", "비과세급여", "결정세액(소득세)", "결정세액(지방소득세)"};
        for (int i = 0; i < req.length; i++) {
            if (req[i] == null) {
                errors.add(reqNames[i] + "을(를) 써 주세요");
            }
        }
        long[] amt = {n(in.totalPay()), n(in.taxable()), n(in.nontax()), n(in.incomeTax()), n(in.localTax()),
            n(in.npEmp()), n(in.hiEmp()), n(in.ltcEmp()), n(in.eiEmp())};
        for (long a : amt) {
            if (a < 0) {
                errors.add("금액은 0 이상이어야 해요");
                break;
            }
        }
        if (in.totalPay() != null && in.taxable() != null && in.nontax() != null
                && amt[0] != Math.addExact(amt[1], amt[2])) {
            errors.add("지급총액이 과세급여와 비과세급여의 합과 달라요");
        }
        Employment emp = empNo == null ? null
                : byNo.computeIfAbsent(empNo, no -> store.employmentByNo(enterCd, no)).orElse(null);
        if (empNo != null && emp == null) {
            errors.add("없는 사번이에요: " + empNo);
        }
        if (!errors.isEmpty()) {
            return new Checked(null, errors, warnings);
        }
        int year = in.year();
        if (emp.hireDate().isAfter(LocalDate.of(year, 12, 31))
                || (emp.retireDate() != null && emp.retireDate().isBefore(LocalDate.of(year, 1, 1)))) {
            errors.add(empNo + "은(는) " + year + "년에 이 법인에 재직하지 않았어요");
        }
        if (!seen.add(emp.empId() + "/" + year + "/" + biz + "/" + evidence)) {
            errors.add("파일 안에 같은 사번·사업자등록번호·증빙번호가 두 번 있어요");
        } else if (store.prevWorkExists(enterCd, year, emp.empId(), biz, evidence)) {
            errors.add("같은 증빙(사업자등록번호·증빙번호)이 이미 등록돼 있어요. 정정하려면 기존 건을 지운 뒤 다시 등록해 주세요");
        }
        if (!errors.isEmpty()) {
            return new Checked(null, errors, warnings);
        }
        LocalDate ourTo = emp.retireDate() == null ? to : emp.retireDate();
        if (!from.isAfter(ourTo) && !to.isBefore(emp.hireDate())) {
            warnings.add("현 근무지 근무기간과 겹쳐요. 이중 근무 여부를 확인해 주세요");
        }
        return new Checked(new PrevWork(0, year, emp.empId(), emp.empNo(), emp.empName(), company, biz, from, to,
                evidence, amt[0], amt[1], amt[2], amt[3], amt[4], amt[5], amt[6], amt[7], amt[8], source), errors,
                warnings);
    }

    @Override
    public Applied apply(String enterCd, PrevWork item, RequestActor actor) {
        store.lockEnter(enterCd);
        if (store.prevWorkExists(enterCd, item.year(), item.empId(), item.bizNo(), item.evidenceNo())) {
            throw new DataImportException(HttpStatus.CONFLICT, item.empNo() + " 같은 증빙이 먼저 등록됐어요");
        }
        if (!YearEndSettlementService.editableStage(store, enterCd, item.year(), item.empId())) {
            throw new DataImportException(HttpStatus.CONFLICT, item.empNo() + " 정산이 담당자 마감 이후라 바꿀 수 없어요");
        }
        long id = store.insertPrevWork(enterCd, item, actor.actorId());
        return new Applied(id, item.empNo() + " " + item.companyName(), item.empId());
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        Optional<PrevWork> w = store.prevWork(enterCd, refId);
        if (w.isEmpty()) {
            return;
        }
        if (!YearEndSettlementService.editableStage(store, enterCd, w.get().year(), w.get().empId())) {
            throw new DataImportException(HttpStatus.CONFLICT, "정산이 담당자 마감 이후라 되돌릴 수 없어요");
        }
        store.deletePrevWork(enterCd, refId);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static long n(Long v) {
        return v == null ? 0L : v;
    }
}
