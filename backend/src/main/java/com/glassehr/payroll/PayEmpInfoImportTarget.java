package com.glassehr.payroll;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportCodes;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportRow;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.PayEmpAccountService.AccountRequest;
import com.glassehr.payroll.PayEmpInfoService.TaxFamilyRequest;
import com.glassehr.payroll.PayEmpInfoService.WageRequest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 사원 급여 정보 엑셀(CSV) 일괄 가져오기(#415, 데이터 가져오기 공통 #206).
 * 한 행 = 한 사원의 한 적용 시작일. 임금(형태+금액), 공제대상 가족 수, 지급 계좌(은행+계좌번호+예금주) 묶음 중
 * 채운 묶음만 그 날짜부터 새 이력으로 넣는다(묶음 안의 칸은 모두 채워야 한다). 화면 등록과 같은 검사(겹침 포함)를 한다.
 * <ul>
 *   <li>금액·계좌번호 열은 미리보기에 값을 보이지 않는다(shown=false). 오류 문구에도 값을 넣지 않는다.</li>
 *   <li>계좌번호는 화면 등록과 같이 고객사 키로 암호화해 저장한다({@link PayEmpAccountService}).</li>
 *   <li>되돌리기는 하지 않는다. 한 행이 여러 이력을 만들고, 가져온 뒤 바뀐 이력을 잘못 지울 수 있어서다. 화면에서 지운다.</li>
 * </ul>
 */
@Component
public class PayEmpInfoImportTarget implements ImportTarget<PayEmpInfoImportTarget.Item> {

    public static final String KEY = "PAY_EMP_INFO";

    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "S0120260001", true);
    static final ImportColumn FROM = col("적용시작일", true, "YYYY-MM-DD", "2026-01-01", true);
    static final ImportColumn WAGE_TYPE = col("임금형태", false, "ANNUAL(연봉)·MONTHLY(월급)·DAILY(일급)·HOURLY(시급)",
            "ANNUAL", true);
    static final ImportColumn AMOUNT = col("임금금액", false, "원 단위 정수. 임금형태와 함께", "1", false);
    static final ImportColumn FAMILY = col("공제대상가족수", false, "0 이상 정수", "1", true);
    static final ImportColumn CHILD = col("자녀수", false, "0 이상 정수. 비우면 0", "0", true);
    static final ImportColumn RATIO = col("원천징수비율", false, "% 단위 정수. 비우면 기본", "", true);
    static final ImportColumn BANK = col("은행", false, "공통코드 은행(PAY_BANK)의 코드 또는 이름", "BANK_A", true);
    static final ImportColumn ACCOUNT_NO = col("계좌번호", false, "숫자와 -. 은행·예금주와 함께", "000-0000-0000", false);
    static final ImportColumn HOLDER = col("예금주", false, "", "", false);

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, FROM, WAGE_TYPE, AMOUNT, FAMILY, CHILD, RATIO, BANK,
            ACCOUNT_NO, HOLDER);

    private static ImportColumn col(String label, boolean required, String description, String example,
            boolean shown) {
        String d = required ? (description.isEmpty() ? "필수" : "필수. " + description) : description;
        return new ImportColumn(label, required, d, example, shown);
    }

    /** 검사를 통과한 한 행. 비운 묶음은 null. */
    public record Item(long empId, String empNo, LocalDate from, WageRequest wage, TaxFamilyRequest tax,
            AccountRequest account) {
    }

    private final PayEmpInfoStore store;
    private final PayEmpInfoService info;
    private final PayEmpAccountService accounts;
    private final CommonCodeRepository codes;

    public PayEmpInfoImportTarget(PayEmpInfoStore store, PayEmpInfoService info, PayEmpAccountService accounts,
            CommonCodeRepository codes) {
        this.store = store;
        this.info = info;
        this.accounts = accounts;
        this.codes = codes;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "pay-emp-info-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        ImportCodes codeOf = new ImportCodes(codes, enterCd);
        Map<String, Optional<Long>> byNo = new HashMap<>();
        Set<String> seen = new HashSet<>();
        return row -> {
            String empNo = row.text(EMP_NO);
            LocalDate from = row.date(FROM);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            if (from == null && row.errors().isEmpty()) {
                row.error("적용시작일을 써 주세요");
            }
            WageRequest wage = wage(row, from);
            TaxFamilyRequest tax = tax(row, from);
            AccountRequest account = account(row, codeOf, from);
            if (row.errors().isEmpty() && wage == null && tax == null && account == null) {
                row.error("임금·공제대상 가족 수·지급 계좌 중 하나 이상을 채워 주세요");
            }
            Long empId = empNo == null ? null : byNo.computeIfAbsent(empNo, no -> store.empIdByNo(enterCd, no))
                    .orElse(null);
            if (empNo != null && empId == null) {
                row.error("없는 사번이에요: " + empNo);
            }
            if (empId == null || !row.errors().isEmpty()) {
                return null;
            }
            // 같은 사원은 파일에 한 번만: 같은 파일의 두 행끼리는 저장 전에 겹침을 볼 수 없어서다.
            if (!seen.add(empNo)) {
                row.error("파일 안에 같은 사번이 두 번 있어요: " + empNo);
                return null;
            }
            try {
                if (wage != null) {
                    info.checkWage(enterCd, empId, wage);
                }
                if (tax != null) {
                    info.checkTaxFamily(enterCd, empId, tax);
                }
                if (account != null) {
                    accounts.check(enterCd, empId, account);
                }
            } catch (PayrollInputException e) {
                row.error(e.getMessage());
                return null;
            }
            return new Item(empId, empNo, from, wage, tax, account);
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        try {
            long ref = 0L;
            if (item.wage() != null) {
                ref = info.createWage(enterCd, actor.actorId(), item.empId(), item.wage()).id();
            }
            if (item.tax() != null) {
                long id = info.createTaxFamily(enterCd, actor.actorId(), item.empId(), item.tax()).id();
                ref = ref == 0L ? id : ref;
            }
            if (item.account() != null) {
                long id = accounts.create(enterCd, actor.actorId(), item.empId(), item.account()).id();
                ref = ref == 0L ? id : ref;
            }
            return new Applied(ref, item.empNo() + " " + item.from(), item.empId());
        } catch (PayrollInputException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        }
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        throw new DataImportException(HttpStatus.CONFLICT,
                "사원 급여 정보 가져오기는 되돌리지 않아요. 사원 급여 정보 화면에서 이력을 지워 주세요");
    }

    private static WageRequest wage(ImportRow row, LocalDate from) {
        String type = row.text(WAGE_TYPE);
        Long amount = row.longValue(AMOUNT);
        if (type == null && amount == null) {
            return null;
        }
        if (type == null || amount == null) {
            row.error("임금형태와 임금금액은 함께 써 주세요");
            return null;
        }
        return new WageRequest(type.toUpperCase(java.util.Locale.ROOT), amount, from, null, "엑셀 가져오기", null);
    }

    private static TaxFamilyRequest tax(ImportRow row, LocalDate from) {
        Integer family = row.integer(FAMILY);
        Integer child = row.integer(CHILD);
        Integer ratio = row.integer(RATIO);
        if (family == null && child == null && ratio == null) {
            return null;
        }
        if (family == null) {
            row.error("공제대상가족수를 써 주세요");
            return null;
        }
        return new TaxFamilyRequest(family, child, ratio, from, null);
    }

    private static AccountRequest account(ImportRow row, ImportCodes codeOf, LocalDate from) {
        String bankText = row.text(BANK);
        String no = row.text(ACCOUNT_NO);
        String holder = row.text(HOLDER);
        if (bankText == null && no == null && holder == null) {
            return null;
        }
        if (bankText == null || no == null || holder == null) {
            row.error("은행·계좌번호·예금주는 함께 써 주세요");
            return null;
        }
        String bank = codeOf.resolve(row, BANK, CodeGroups.PAY_BANK, "은행");
        return bank == null ? null : new AccountRequest(bank, no, holder, from, null);
    }
}
