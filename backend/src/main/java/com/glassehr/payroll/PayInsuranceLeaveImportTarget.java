package com.glassehr.payroll;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.InsuranceLeaveService.LeaveRequest;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 4대보험 관리 › 휴직 신고 엑셀 가져오기(#493). 한 행 = 사원·보험의 휴직 처리 기간(직접 등록과 같다). 같은 보험 기간이 겹치면
 * 저장하지 않는다. 되돌리기는 가져온 행을 지운다.
 */
@Component
public class PayInsuranceLeaveImportTarget implements ImportTarget<PayInsuranceLeaveImportTarget.Item> {

    public static final String KEY = "PAY_INSURANCE_LEAVE";

    static final ImportColumn EMP_NO = col("사번", true, "필수. 이미 등록된 사원의 사번", "2026001");
    static final ImportColumn INSURANCE = col("보험", true, "필수. 국민연금·건강보험·고용보험·산재보험(또는 코드)", "건강보험");
    static final ImportColumn START = col("시작일", true, "필수. YYYY-MM-DD", "2026-10-01");
    static final ImportColumn END = col("종료일", false, "선택. YYYY-MM-DD(비우면 계속)", "2027-09-30");
    static final ImportColumn KIND = col("휴직유형", false, "선택. 휴직 유형 코드(예: PARENTAL_LEAVE)", "PARENTAL_LEAVE");
    static final ImportColumn REPORT = col("신고일", false, "선택. YYYY-MM-DD", "");
    static final ImportColumn REDUCTION = col("경감대상", false, "선택. 건강보험 육아휴직 경감 대상이면 Y", "Y");
    static final ImportColumn MEMO = col("메모", false, "선택. 200자 이내", "");

    static final List<ImportColumn> COLUMNS = List.of(EMP_NO, INSURANCE, START, END, KIND, REPORT, REDUCTION, MEMO);

    /** 고지 금액 업로드와 달리 장기요양은 건강보험에 딸려 따로 두지 않는다. */
    private static final Map<String, String> NAMES = Map.of("국민연금", "NATIONAL_PENSION", "건강보험", "HEALTH",
            "고용보험", "EMPLOYMENT", "산재보험", "INDUSTRIAL_ACCIDENT");

    private static ImportColumn col(String label, boolean required, String description, String example) {
        return new ImportColumn(label, required, description, example, true);
    }

    public record Item(long empId, String empNo, LeaveRequest req) {
    }

    private final PayEmpInfoStore empInfo;
    private final InsuranceLeaveService service;
    private final InsuranceLeaveStore store;

    public PayInsuranceLeaveImportTarget(PayEmpInfoStore empInfo, InsuranceLeaveService service,
            InsuranceLeaveStore store) {
        this.empInfo = empInfo;
        this.service = service;
        this.store = store;
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "insurance-leave-import-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Long>> byNo = new HashMap<>();
        return row -> {
            String empNo = row.text(EMP_NO);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            String insurance = PayInsuranceBaseImportTarget.code(row.text(INSURANCE), NAMES);
            if (insurance == null) {
                row.error("보험은 국민연금·건강보험·고용보험·산재보험 중 하나예요");
            }
            LocalDate start = row.date(START);
            if (row.text(START) == null) {
                row.error("시작일을 써 주세요");
            }
            LocalDate end = row.date(END);
            LocalDate report = row.date(REPORT);
            String red = row.text(REDUCTION);
            if (red != null && !red.equalsIgnoreCase("Y") && !red.equalsIgnoreCase("N")) {
                row.error("경감대상은 Y 또는 N 으로 써 주세요");
            }
            Long empId = empNo == null ? null : byNo.computeIfAbsent(empNo, no -> empInfo.empIdByNo(enterCd, no)).orElse(null);
            if (empNo != null && empId == null) {
                row.error("없는 사번이에요: " + empNo);
            }
            if (empId == null || !row.errors().isEmpty()) {
                return null;
            }
            LeaveRequest req = new LeaveRequest(insurance, row.text(KIND), start, end, report,
                    "Y".equalsIgnoreCase(red), row.text(MEMO));
            String error = service.checkManual(empId, req);
            if (error != null) {
                row.error(error);
                return null;
            }
            return new Item(empId, empNo, req);
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        try {
            long id = service.insertManual(enterCd, item.empId(), item.req(), actor.actorId());
            return new Applied(id, item.empNo() + " " + item.req().insurance() + " " + item.req().startDate(),
                    item.empId());
        } catch (PayrollInputException e) {
            throw new DataImportException(HttpStatus.CONFLICT, item.empNo() + ": " + e.getMessage());
        }
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        store.delete(enterCd, refId);
    }
}
