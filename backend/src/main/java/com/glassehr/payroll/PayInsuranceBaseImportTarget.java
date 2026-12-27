package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportRow;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.PayEmpInfoService.InsuranceRequest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 4대보험 관리 › 보수월액(신고 기준 금액)·자격 일괄 업로드(2026-12-27, 데이터 가져오기 공통 #206).
 * 한 행 = 한 사원·한 보험의 신고 한 건(취득·보수 변경·상실·적용 제외). 같은 보험의 열린 이력이 앞서 있으면 새 시작일 전날로
 * 닫는다 — 정기 결정처럼 기준 금액만 바뀌는 신고를 한 번에 올리게. 금액 열은 미리보기·오류 문구에 값을 보이지 않는다.
 * 되돌리기는 하지 않는다(앞 이력을 닫는 변경을 함께 하므로). 사원 급여 정보 화면에서 고친다.
 */
@Component
public class PayInsuranceBaseImportTarget implements ImportTarget<PayInsuranceBaseImportTarget.Item> {

    public static final String KEY = "PAY_EMP_INSURANCE";

    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "2026001", true);
    static final ImportColumn INSURANCE = col("보험", true, "국민연금·건강보험·장기요양·고용보험·산재보험(또는 코드)", "건강보험", true);
    static final ImportColumn STATUS = col("상태", true, "취득·상실·적용제외(또는 ACQUIRED·LOST·EXEMPT). 보수 변경은 취득", "취득", true);
    static final ImportColumn BASE = col("신고기준금액", false, "원 단위 정수(보수월액·기준소득월액·월평균보수). 상실이면 비움", "1", false);
    static final ImportColumn EVENT = col("신고일", true, "취득·변경·상실일 YYYY-MM-DD", "2026-07-01", true);
    static final ImportColumn FROM = col("적용시작일", false, "YYYY-MM-DD. 비우면 신고일", "", true);
    static final ImportColumn REASON = col("사유", false, "예: 정기 결정", "", true);

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, INSURANCE, STATUS, BASE, EVENT, FROM, REASON);

    static final Map<String, String> INSURANCE_NAMES = Map.of("국민연금", "NATIONAL_PENSION", "건강보험", "HEALTH",
            "장기요양", "LONG_TERM_CARE", "장기요양보험", "LONG_TERM_CARE", "고용보험", "EMPLOYMENT", "산재보험",
            "INDUSTRIAL_ACCIDENT");
    static final Map<String, String> STATUS_NAMES = Map.of("취득", "ACQUIRED", "상실", "LOST", "적용제외", "EXEMPT",
            "적용 제외", "EXEMPT");

    private static ImportColumn col(String label, boolean required, String description, String example, boolean shown) {
        return new ImportColumn(label, required, required ? "필수. " + description : description, example, shown);
    }

    public record Item(long empId, String empNo, InsuranceRequest req) {
    }

    private final PayEmpInfoStore store;
    private final PayEmpInfoService info;

    public PayInsuranceBaseImportTarget(PayEmpInfoStore store, PayEmpInfoService info) {
        this.store = store;
        this.info = info;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "insurance-base-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    static String code(String text, Map<String, String> names) {
        if (text == null) {
            return null;
        }
        String t = text.strip();
        if (names.containsKey(t)) {
            return names.get(t);
        }
        String upper = t.toUpperCase(Locale.ROOT);
        return names.containsValue(upper) ? upper : null;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Long>> byNo = new HashMap<>();
        Set<String> seen = new HashSet<>();
        return row -> {
            String empNo = row.text(EMP_NO);
            String insurance = code(row.text(INSURANCE), INSURANCE_NAMES);
            String status = code(row.text(STATUS), STATUS_NAMES);
            Long base = row.longValue(BASE);
            LocalDate event = row.date(EVENT);
            LocalDate from = row.date(FROM);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            if (insurance == null) {
                row.error("보험은 국민연금·건강보험·장기요양·고용보험·산재보험 중 하나예요");
            }
            if (status == null) {
                row.error("상태는 취득·상실·적용제외 중 하나예요");
            }
            if (event == null && row.errors().isEmpty()) {
                row.error("신고일을 써 주세요");
            }
            if ("ACQUIRED".equals(status) && base == null && row.errors().isEmpty()) {
                row.error("취득·보수 변경은 신고기준금액을 써 주세요");
            }
            Long empId = empNo == null ? null : byNo.computeIfAbsent(empNo, no -> store.empIdByNo(enterCd, no)).orElse(null);
            if (empNo != null && empId == null) {
                row.error("없는 사번이에요: " + empNo);
            }
            if (empId == null || !row.errors().isEmpty()) {
                return null;
            }
            // 같은 사원·보험은 파일에 한 번만: 같은 파일의 두 행끼리는 저장 전에 겹침을 볼 수 없어서다.
            if (!seen.add(empNo + "|" + insurance)) {
                row.error("파일 안에 같은 사번·보험이 두 번 있어요: " + empNo);
                return null;
            }
            String reason = row.text(REASON);
            InsuranceRequest req = new InsuranceRequest(insurance, status, base, event, from == null ? event : from, null,
                    reason == null ? "보수월액 일괄 업로드" : reason);
            try {
                info.planInsurance(enterCd, empId, req);
            } catch (PayrollInputException e) {
                row.error(e.getMessage());
                return null;
            }
            return new Item(empId, empNo, req);
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        try {
            long id = info.applyInsurancePlan(enterCd, actor.actorId(), item.empId(), item.req()).id();
            return new Applied(id, item.empNo() + " " + item.req().insurance() + " " + item.req().effectiveFrom(), item.empId());
        } catch (PayrollInputException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        }
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        throw new DataImportException(HttpStatus.CONFLICT,
                "보수월액 일괄 업로드는 되돌리지 않아요(앞 이력을 함께 닫았어요). 사원 급여 정보 화면에서 고쳐 주세요");
    }
}
