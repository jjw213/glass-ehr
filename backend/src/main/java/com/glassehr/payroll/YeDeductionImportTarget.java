package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.YeDeductionService.DeductionReq;
import com.glassehr.payroll.YeDeductionStore.Deduction;
import com.glassehr.payroll.YeDeductionStore.Dependent;
import com.glassehr.payroll.YearEndSettlementStore.Employment;
import com.glassehr.payroll.YearEndSettlementStore.Target;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 연말정산 공제 자료 항목별 일괄 등록(#564, 관리자). 한 행 = 한 사원의 공제 자료 한 건(가져오기 구분 IMPORT).
 * 수기 등록과 같은 검사({@link YeDeductionService#validate})를 쓰고, 정산 대상이 담당자 마감 전일 때만 넣는다.
 * 대상자는 그 정산에 등록된 부양가족 이름으로 찾고 비우면 본인이다. 증빙 파일 연결은 화면에서 한다.
 * 같은 파일 안·기존 자료와 겹치는 중복 후보는 거부하지 않고 정산 화면의 중복 경고로 보인다(별개 거래 확인 필요).
 */
@Component
public class YeDeductionImportTarget implements ImportTarget<YeDeductionImportTarget.Item> {

    public static final String KEY = "YE_DEDUCTION";

    static final ImportColumn EMP_NO = col("사번", "이미 등록된 사원의 사번", "S0120260001");
    static final ImportColumn YEAR = col("귀속연도", "YYYY. 그 연도 정산 대상이어야 함", "2026");
    static final ImportColumn CATEGORY = col("항목", "INSURANCE·HOUSING·SAVINGS·CARD·PENSION·MEDICAL·EDUCATION·DONATION·TAX_CREDIT",
            "MEDICAL");
    static final ImportColumn KIND = col("세부구분", "항목별 세부 코드(화면 안내 참고)", "GENERAL");
    static final ImportColumn PERSON = opt("대상자이름", "등록된 부양가족 이름. 비우면 본인", "");
    static final ImportColumn PAYEE = col("지급처", "병원·학교·카드사 등", "가나의원");
    static final ImportColumn BIZ_NO = opt("지급처사업자번호", "숫자 10자리(- 허용)", "");
    static final ImportColumn FROM = col("시작일", "YYYY-MM-DD", "2026-03-01");
    static final ImportColumn TO = col("종료일", "YYYY-MM-DD", "2026-03-01");
    static final ImportColumn AMOUNT = new ImportColumn("금액", true, "필수. 원 단위 1 이상 정수", "0", false);
    static final ImportColumn DONATION_YEAR = opt("기부연도", "이월 기부금일 때 기부한 연도(YYYY)", "");
    static final ImportColumn MEMO = opt("메모", "500자 이내", "");

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, YEAR, CATEGORY, KIND, PERSON, PAYEE, BIZ_NO, FROM, TO,
            AMOUNT, DONATION_YEAR, MEMO);

    private static ImportColumn col(String label, String description, String example) {
        return new ImportColumn(label, true, "필수. " + description, example, true);
    }

    private static ImportColumn opt(String label, String description, String example) {
        return new ImportColumn(label, false, description, example, true);
    }

    /** 검사를 통과한 한 건. */
    public record Item(Target target, Deduction deduction) {
    }

    private final YearEndSettlementStore targets;
    private final YeDeductionStore store;
    private final YeDeductionService service;

    public YeDeductionImportTarget(YearEndSettlementStore targets, YeDeductionStore store, YeDeductionService service) {
        this.targets = targets;
        this.store = store;
        this.service = service;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "ye-deduction-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Employment>> byNo = new HashMap<>();
        return row -> {
            String empNo = YeDeductionService.blank(row.text(EMP_NO));
            Integer year = row.integer(YEAR);
            String person = YeDeductionService.blank(row.text(PERSON));
            DeductionReq base = new DeductionReq(YeDeductionService.blank(row.text(CATEGORY)),
                    YeDeductionService.blank(row.text(KIND)), null, row.text(PAYEE), row.text(BIZ_NO), row.date(FROM),
                    row.date(TO), row.longValue(AMOUNT), row.integer(DONATION_YEAR), null, row.text(MEMO));
            if (!row.errors().isEmpty() || empNo == null || year == null) {
                if (row.errors().isEmpty()) {
                    row.error("사번과 귀속연도를 써 주세요");
                }
                return null;
            }
            Employment emp = byNo.computeIfAbsent(empNo, no -> targets.employmentByNo(enterCd, no)).orElse(null);
            if (emp == null) {
                row.error("없는 사번이에요: " + empNo);
                return null;
            }
            Target t = targets.targetOf(enterCd, year, emp.empId()).filter(x -> !x.excluded()).orElse(null);
            if (t == null) {
                row.error(empNo + "은(는) " + year + "년 귀속 연말정산 대상이 아니에요");
                return null;
            }
            if (!YeDeductionService.editable(t, false)) {
                row.error(empNo + " 정산이 담당자 마감 이후라 바꿀 수 없어요");
                return null;
            }
            Long depId = null;
            if (person != null) {
                List<Dependent> hits = store.dependents(enterCd, t.targetId()).stream()
                        .filter(d -> d.name().equals(person)).toList();
                if (hits.size() != 1) {
                    row.error(hits.isEmpty() ? "대상자(부양가족) '" + person + "'이(가) 등록돼 있지 않아요"
                            : "같은 이름의 부양가족이 여럿이에요. 화면에서 등록해 주세요");
                    return null;
                }
                depId = hits.get(0).depId();
            }
            DeductionReq req = new DeductionReq(base.category(), base.itemKind(), depId, base.payeeName(),
                    base.payeeBizNo(), base.paidFrom(), base.paidTo(), base.amount(), base.donationYear(), null,
                    base.memo());
            List<String> errors = service.validate(enterCd, t, req, 0);
            if (!errors.isEmpty()) {
                errors.forEach(row::error);
                return null;
            }
            return new Item(t, service.toDeduction(0, t, req, "IMPORT"));
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        Target t = item.target();
        if (!store.lockTarget(enterCd, t.targetId())
                || !targets.target(enterCd, t.targetId()).map(x -> YeDeductionService.editable(x, false)).orElse(false)) {
            throw new DataImportException(HttpStatus.CONFLICT, t.empNo() + " 정산이 담당자 마감 이후라 바꿀 수 없어요");
        }
        long id = store.insertDeduction(enterCd, item.deduction(), actor.actorId());
        Deduction after = store.deduction(enterCd, id).orElseThrow();
        store.hist(enterCd, t.targetId(), "DEDUCTION", id, "CREATE", null, YeDeductionService.text(after),
                "일괄 등록", actor.actorId());
        return new Applied(id, t.empNo() + " " + after.category() + " " + after.payeeName(), t.empId());
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        Optional<Deduction> d = store.deduction(enterCd, refId);
        if (d.isEmpty()) {
            return;
        }
        long targetId = d.get().targetId();
        store.lockTarget(enterCd, targetId);
        if (!targets.target(enterCd, targetId).map(x -> YeDeductionService.editable(x, false)).orElse(false)) {
            throw new DataImportException(HttpStatus.CONFLICT, "정산이 담당자 마감 이후라 되돌릴 수 없어요");
        }
        store.deleteDeduction(enterCd, refId);
        store.hist(enterCd, targetId, "DEDUCTION", refId, "DELETE", YeDeductionService.text(d.get()), null,
                "일괄 등록 되돌리기", actor.actorId());
    }
}
