package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 4대보험 관리 › 공단 고지 금액 업로드(2026-12-27). 한 행 = 귀속월·사원·보험의 고지 금액(근로자 부담·사업주 부담). 같은 귀속월·사원·
 * 보험이 이미 있으면 새 값으로 바꾼다. 금액 열은 미리보기에 값을 보이지 않는다. 되돌리기 대신 화면에서 귀속월째 지운다.
 */
@Component
public class PayInsuranceNoticeImportTarget implements ImportTarget<PayInsuranceNoticeImportTarget.Item> {

    public static final String KEY = "PAY_INSURANCE_NOTICE";

    static final ImportColumn MONTH = col("귀속월", true, "YYYY-MM", "2026-12", true);
    static final ImportColumn EMP_NO = col("사번", true, "이미 등록된 사원의 사번", "2026001", true);
    static final ImportColumn INSURANCE = col("보험", true, "국민연금·건강보험·장기요양·고용보험·산재보험(또는 코드)", "건강보험", true);
    static final ImportColumn EMPLOYEE = col("근로자부담", true, "원 단위 정수(공단 고지 근로자 부담분)", "1", false);
    static final ImportColumn EMPLOYER = col("사업주부담", true, "원 단위 정수(공단 고지 사업주 부담분)", "1", false);

    static final ImportColumn INCLUDED = new ImportColumn("고지포함정산액", false, "근로자부담에 이미 포함된 휴직 정산액", "0", false);
    static final List<ImportColumn> COLUMNS = List.of(MONTH, EMP_NO, INSURANCE, EMPLOYEE, EMPLOYER, INCLUDED);

    private static ImportColumn col(String label, boolean required, String description, String example, boolean shown) {
        return new ImportColumn(label, required, "필수. " + description, example, shown);
    }

    public record Item(YearMonth month, long empId, String empNo, String insurance, long employee, long employer, long included) {
    }

    private final PayEmpInfoStore empInfo;
    private final InsuranceNoticeStore store;

    public PayInsuranceNoticeImportTarget(PayEmpInfoStore empInfo, InsuranceNoticeStore store) {
        this.empInfo = empInfo;
        this.store = store;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "insurance-notice-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Long>> byNo = new HashMap<>();
        Set<String> seen = new HashSet<>();
        return row -> {
            String monthText = row.text(MONTH);
            YearMonth month = null;
            try {
                month = monthText == null ? null : YearMonth.parse(monthText.strip());
            } catch (DateTimeParseException e) {
                row.error("귀속월은 YYYY-MM 으로 써 주세요");
            }
            if (monthText == null) {
                row.error("귀속월을 써 주세요");
            }
            String empNo = row.text(EMP_NO);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            String insurance = PayInsuranceBaseImportTarget.code(row.text(INSURANCE),
                    PayInsuranceBaseImportTarget.INSURANCE_NAMES);
            if (insurance == null) {
                row.error("보험은 국민연금·건강보험·장기요양·고용보험·산재보험 중 하나예요");
            }
            Long employee = row.longValue(EMPLOYEE);
            Long employer = row.longValue(EMPLOYER);
            if (row.errors().isEmpty() && (employee == null || employer == null || employee < 0 || employer < 0)) {
                row.error("근로자부담·사업주부담은 0 이상 원 단위 정수로 써 주세요(없으면 0)");
            }
            Long included = row.longValue(INCLUDED);
            if (included != null && (included < 0 || employee == null || included > employee
                    || (included > 0 && !"HEALTH".equals(insurance) && !"LONG_TERM_CARE".equals(insurance)))) {
                row.error("고지포함정산액은 건강보험·장기요양 근로자부담 범위에서 입력해 주세요");
            }
            Long empId = empNo == null ? null : byNo.computeIfAbsent(empNo, no -> empInfo.empIdByNo(enterCd, no)).orElse(null);
            if (empNo != null && empId == null) {
                row.error("없는 사번이에요: " + empNo);
            }
            if (empId == null || !row.errors().isEmpty()) {
                return null;
            }
            if (!seen.add(month + "|" + empNo + "|" + insurance)) {
                row.error("파일 안에 같은 귀속월·사번·보험이 두 번 있어요: " + empNo);
                return null;
            }
            if (store.find(enterCd, month, empId, insurance).isPresent()) {
                row.warn("이미 올린 고지 금액을 새 값으로 바꿔요");
            }
            return new Item(month, empId, empNo, insurance, employee, employer, included == null ? 0 : included);
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        long id = item.included() > 0
                ? store.upsert(enterCd, item.month(), item.empId(), item.insurance(), item.employee(), item.employer(),
                        item.included(), actor.actorId())
                : store.upsert(enterCd, item.month(), item.empId(), item.insurance(), item.employee(), item.employer(),
                actor.actorId());
        return new Applied(id, item.month() + " " + item.empNo() + " " + item.insurance(), item.empId());
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        throw new DataImportException(HttpStatus.CONFLICT,
                "고지 금액 업로드는 되돌리지 않아요(이전 값을 바꿨을 수 있어요). 4대보험 관리 › 고지 금액에서 귀속월째 지우고 다시 올려 주세요");
    }
}
