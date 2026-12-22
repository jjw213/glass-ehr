package com.glassehr.attendance;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.workperiod.WorkPeriodException;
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
 * 근무 집계 수정 엑셀 가져오기(#315). 데이터 가져오기 공통(#206: 양식 → 미리보기(행별 오류) → 확정)을 쓴다.
 * 법인 밖 사번·마감된 근태 월·집계 없는 날·형식 오류·파일 안 같은 칸 중복은 행 오류로 거부한다.
 * 확정한 행은 출처 EXCEL 수정 기록이 된다. 수정 기록은 추가만 하므로 묶음 되돌리기 대신 칸마다 수정 취소를 쓴다.
 */
@Component
public class WorkSummaryOverrideImportTarget implements ImportTarget<WorkSummaryOverrideImportTarget.Item> {

    static final String KEY = "WORK_SUMMARY_OVERRIDE";

    static final ImportColumn EMP_NO = new ImportColumn("사번", true, "법인 사원의 사번", "E0001", true);
    static final ImportColumn WORK_DATE = new ImportColumn("근무일", true, "YYYY-MM-DD", "2099-03-02", true);
    static final ImportColumn ITEM = new ImportColumn("항목", true,
            "실근로·소정·법내 초과·연장·야간·휴일·휴일 초과 중 하나(코드 WORKED 등도 됨)", "연장", true);
    static final ImportColumn MINUTES = new ImportColumn("값(분)", true, "0~1440 분 단위 정수", "60", true);
    static final ImportColumn REASON = new ImportColumn("사유", true, "500자 이하", "연장근로 신청 누락 반영", true);
    private static final List<ImportColumn> COLUMNS = List.of(EMP_NO, WORK_DATE, ITEM, MINUTES, REASON);

    private final WorkSummaryOverrideService service;
    private final EmployeeRepository employees;

    public WorkSummaryOverrideImportTarget(WorkSummaryOverrideService service, EmployeeRepository employees) {
        this.service = service;
        this.employees = employees;
    }

    public record Item(long empId, String empNo, LocalDate date, WorkSummaryOverrideItem item, int minutes,
            String reason) {
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "work-summary-override-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Employee>> byNo = new HashMap<>();
        Set<String> seen = new HashSet<>();
        return row -> {
            String empNo = row.text(EMP_NO);
            LocalDate date = row.date(WORK_DATE);
            String itemText = row.text(ITEM);
            WorkSummaryOverrideItem item = WorkSummaryOverrideItem.parse(itemText);
            Integer minutes = row.integer(MINUTES);
            String reason = row.text(REASON);
            if (empNo == null) {
                row.error("사번을 써 주세요");
            }
            if (date == null && row.text(WORK_DATE) == null) {
                row.error("근무일을 써 주세요");
            }
            if (item == null) {
                row.error(itemText == null ? "항목을 써 주세요" : "모르는 항목이에요");
            }
            if (minutes == null && row.text(MINUTES) == null) {
                row.error("값(분)을 써 주세요");
            } else if (minutes != null && (minutes < 0 || minutes > WorkSummaryOverrideService.MAX_MINUTES)) {
                row.error("값(분)은 0~" + WorkSummaryOverrideService.MAX_MINUTES + " 사이로 써 주세요");
            }
            if (reason == null) {
                row.error("사유를 써 주세요");
            } else if (reason.length() > WorkSummaryOverrideService.MAX_REASON) {
                row.error("사유는 " + WorkSummaryOverrideService.MAX_REASON + "자까지 쓸 수 있어요");
            }
            Employee e = empNo == null ? null
                    : byNo.computeIfAbsent(empNo, no -> employees.findByEnterCdAndEmpNo(enterCd, no)).orElse(null);
            if (empNo != null && e == null) {
                // 다른 법인 사번도 같은 메시지(존재 여부를 드러내지 않는다).
                row.error("없는 사번이에요: " + empNo);
            }
            if (e != null && date != null && item != null
                    && !seen.add(e.getEmpId() + "|" + date + "|" + item.name())) {
                row.error("같은 사원·근무일·항목이 파일에 두 번 있어요");
            }
            if (e != null && date != null) {
                String problem = service.precheck(enterCd, e.getEmpId(), date);
                if (problem != null) {
                    row.error(problem);
                }
            }
            return row.errors().isEmpty()
                    ? new Item(e.getEmpId(), e.getEmpNo(), date, item, minutes, reason)
                    : null;
        };
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        try {
            service.set(enterCd, item.empId(), item.date(), item.item(), item.minutes(), item.reason(),
                    WorkSummaryOverrideService.EXCEL, actor.actorId());
        } catch (AttendanceException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        } catch (WorkPeriodException e) {
            throw new DataImportException(e.status(), item.empNo() + ": " + e.getMessage());
        }
        // ref_id 는 사원 id(수정 기록은 되돌리기로 지우지 않는다).
        return new Applied(item.empId(), item.empNo() + " " + item.date() + " " + item.item().label(), item.empId());
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        throw new DataImportException(HttpStatus.CONFLICT,
                "근무 집계 수정은 되돌리기 대신 칸마다 수정 취소(사유 기록)를 써 주세요");
    }
}
