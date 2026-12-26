package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceMonthCloseMapper.CheckItem;
import com.glassehr.attendance.AttendanceMonthCloseMapper.CloseHead;
import com.glassehr.attendance.AttendanceMonthCloseMapper.ClosedEmp;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.payroll.PayrollInputItem;
import com.glassehr.payroll.PayrollInputSource;
import com.glassehr.payroll.PayrollInputWriter;
import com.glassehr.overtime.OvertimeCompensationService;
import com.glassehr.overtime.OvertimeCompensationService.PayrollDeduction;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.PeriodAdvanceListener;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 월 근태 마감(#39). 근태 월 단계(#219 OPEN → REVIEW → CLOSED) 중 REVIEW → CLOSED 진행 직전에
 * <ol>
 *   <li>그 월에 재직한 사원의 일별 집계를 다시 계산하고(원자료가 바뀌었을 수 있다),</li>
 *   <li>점검 목록(결재 중 정정·휴가, 퇴근 시각이 비어 있는 퇴근 누락)이 남아 있으면 마감을 거부하고,</li>
 *   <li>사원별 시간 분류 합계를 확정 테이블(V083)에 새 마감 번호로 넣고,</li>
 *   <li>연장·야간·휴일(8시간 이내·초과) 분을 같은 귀속월 급여 입력 원장(#216, 출처 ATTENDANCE, 출처 ID = 근태 월)에 넣는다.
 *       다시 마감하면 같은 출처라 앞 값을 취소하고 바꾼다(0분이면 취소만). 급여 월이 마감됐으면 근태 마감도 409.</li>
 * </ol>
 * 확정 데이터는 근로기준법 제48조 제1항·같은 법 시행령 제27조(임금대장 기재사항)를 급여 모듈이 적는 데 쓴다.
 * 마감 해제(CLOSED → REVIEW)는 #219 되돌리기(ATTENDANCE_CLOSE_REVERT, 기본 관리자만, 사유·이력 필수)를 그대로 쓰고,
 * 해제된 동안 급여 조회는 거부한다. 다시 마감하면 새 번호로 확정본이 하나 더 쌓인다.
 */
@Service
public class AttendanceMonthCloseService implements PeriodAdvanceListener {

    static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("yyyyMM");
    static final String CLOSED = "CLOSED";

    private final AttendanceMonthCloseMapper mapper;
    private final WorkHoursService workHours;
    private final EmployeeRepository employees;
    private final WorkPeriodGuard periods;
    private final PayrollInputWriter payrollInputs;
    private final OvertimeCompensationService compensations;
    private final WorkSummaryOverrideService overrides;

    public AttendanceMonthCloseService(AttendanceMonthCloseMapper mapper, WorkHoursService workHours,
            EmployeeRepository employees, WorkPeriodGuard periods, PayrollInputWriter payrollInputs,
            OvertimeCompensationService compensations, WorkSummaryOverrideService overrides) {
        this.overrides = overrides;
        this.mapper = mapper;
        this.workHours = workHours;
        this.employees = employees;
        this.periods = periods;
        this.payrollInputs = payrollInputs;
        this.compensations = compensations;
    }

    /**
     * 점검 목록. blocking = 마감을 막는 항목 수(퇴근 누락 중 정책이 종업 시각으로 채운 날은 참고만). notice = 근태 종료 뒤
     * 마지막 달 마감 안내(#430, 없으면 null).
     */
    public record Checklist(YearMonth month, String stage, List<CheckItem> items, int blocking, String notice) {
    }

    /** 결재 중 문서 점검 항목 종류(정정·휴가·예외 신청). 근태 종료 뒤에는 결재할 수 없어 마감을 막지 않는다(#430). */
    static final Set<String> APPROVAL_KINDS = Set.of("CORRECTION", "LEAVE", "EXCEPTION");

    /** 타각 누락 점검 항목 종류. 근태 종료 뒤에는 그 날의 담당자 수정으로 해소한다(#430). */
    static final Set<String> PUNCH_KINDS = Set.of("MISSING_OUT", "MISSING_PUNCH_REVIEW");

    static final String FINAL_CLOSE_NOTICE = "근태 사용이 끝나 결재 중인 근태 문서는 조회만 돼요. 승인되지 않은 신청은 반영하지 않고"
            + " 마감하니, 필요한 날은 근무 집계에서 담당자 수정으로 고친 뒤 마감해 주세요. 타각 누락도 그 날을 담당자 수정하면 해소돼요";

    private ModuleWindow window;

    /** 근태만 중간 해지(#430) 판정. 주입 전(단위 테스트)에는 늘 근태를 쓰는 것으로 본다. */
    @Autowired(required = false)
    void setModuleWindow(ModuleWindow window) {
        this.window = window;
    }

    /** payrollExport = 급여 연계 자료 내려받기 허용(#427, 화면이 버튼을 보일지). 서버도 내려받을 때 다시 검사한다. */
    public record CloseView(Checklist checklist, List<CloseHead> closes, boolean payrollExport) {
        public CloseView withPayrollExport(boolean allowed) {
            return new CloseView(checklist, closes, allowed);
        }
    }

    /** 급여 모듈용 확정 데이터. */
    public record Confirmed(YearMonth month, int closeSeq, LocalDateTime closedAt, List<ClosedEmp> employees) {
    }

    @Transactional(readOnly = true)
    public CloseView view(String enterCd, YearMonth month) {
        return new CloseView(checklist(enterCd, month), mapper.heads(enterCd, month(month)), false);
    }

    /** 마감 전 점검 목록(저장된 일별 집계 기준 — 마감 때는 다시 계산한 뒤 한 번 더 본다). */
    @Transactional(readOnly = true)
    public Checklist checklist(String enterCd, YearMonth month) {
        LocalDate from = month.atDay(1);
        LocalDate to = lastDay(enterCd, month);
        List<CheckItem> items = new ArrayList<>();
        items.addAll(mapper.pendingCorrections(enterCd, from, to));
        items.addAll(mapper.pendingLeaves(enterCd, from, to));
        items.addAll(mapper.pendingExceptions(enterCd, from, to));
        items.addAll(mapper.missingOuts(enterCd, from, to));
        items.addAll(mapper.missingPunchReviews(enterCd, from, to));
        String notice = null;
        if (window != null && !window.enabled(enterCd, TenantModules.ATTENDANCE)) {
            // 근태 종료 뒤(#430): 결재 중 근태 문서는 #287 처럼 조회만 돼 승인·반려할 수 없다. 마지막 달 마감이 막히지
            // 않게 참고 항목으로 바꾸고 안내한다 — 승인되지 않은 신청은 반영하지 않는다.
            // 안내는 마지막 달 마감을 할 수 있는 달(종료일이 속한 달까지)에만 — 화면은 이 값이 있을 때 읽기 전용이어도
            // 마감 버튼을 보인다.
            notice = window.finalCloseAllowed(enterCd, TenantModules.ATTENDANCE, month) ? FINAL_CLOSE_NOTICE : null;
            // 타각 누락(퇴근 누락·누락 확인)은 원자료 정정·승인 API 가 읽기 전용으로 막혀 고칠 수 없다. 그 날에 담당자
            // 수정(#315, 마감 확정본·급여 원장이 우선해 쓰는 값)이 있으면 담당자가 확인한 것으로 보고 해소한다.
            Set<Long> missingEmps = new TreeSet<>();
            items.stream().filter(i -> PUNCH_KINDS.contains(i.kind()) && !i.resolved())
                    .forEach(i -> missingEmps.add(i.empId()));
            Set<WorkSummaryOverrideService.Key> overridden = overrides.overriddenDays(enterCd, missingEmps, from, to);
            items.replaceAll(i -> !i.resolved() && (APPROVAL_KINDS.contains(i.kind()) || PUNCH_KINDS.contains(i.kind())
                    && overridden.contains(new WorkSummaryOverrideService.Key(i.empId(), i.workDate())))
                    ? new CheckItem(i.kind(), i.refId(), i.empId(), i.empNo(), i.empName(), i.workDate(), true)
                    : i);
        }
        int blocking = (int) items.stream().filter(i -> !i.resolved()).count();
        return new Checklist(month, periods.stage(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, month), List.copyOf(items),
                blocking, notice);
    }

    /** 그 월에서 집계할 마지막 날 = 월말, 근태 종료일(#430)이 그 월 안이면 종료일. 종료일 뒤 날짜는 집계하지 않는다. */
    private LocalDate lastDay(String enterCd, YearMonth month) {
        LocalDate end = month.atEndOfMonth();
        LocalDate lastOn = window == null ? null : window.lastOnDay(enterCd, TenantModules.ATTENDANCE);
        return lastOn != null && lastOn.isBefore(end) && !lastOn.isBefore(month.atDay(1)) ? lastOn : end;
    }

    @Override
    public void beforeAdvance(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId) {
        if (kind != WorkPeriodKind.ATTENDANCE_MONTH || !CLOSED.equals(to)) {
            return;
        }
        LocalDate monthStart = month.atDay(1);
        // 근태만 중간 해지(#430): 종료일이 이 월 안이면 종료일까지만 집계한다. 재구독 전 빈 기간은 WorkHoursService 가
        // 집계 행을 만들지 않는다(결근으로 만들지 않음).
        LocalDate monthEnd = lastDay(enterCd, month);
        TreeSet<Long> targets = new TreeSet<>();
        Map<Long, EmploymentPeriod> employmentPeriods = new LinkedHashMap<>();
        for (Employee e : employees.findByEnterCdOrderByEmpNoAsc(enterCd)) {
            LocalDate s = e.getHireDate() == null || e.getHireDate().isBefore(monthStart) ? monthStart : e.getHireDate();
            LocalDate t = e.getRetireDate() == null || e.getRetireDate().isAfter(monthEnd) ? monthEnd : e.getRetireDate();
            if (s.isAfter(t)) {
                continue; // 그 월에 재직하지 않음
            }
            try {
                workHours.recalculate(enterCd, e.getEmpId(), s, t, actorLoginId);
            } catch (LegalRateException ex) {
                throw conflict("법령 기준값(" + ex.itemCode() + ", " + ex.asOfDate()
                        + " 적용)을 찾지 못해 근태를 다시 집계할 수 없어요. 기준값 입력 후 마감해 주세요");
            }
            targets.add(e.getEmpId());
            employmentPeriods.put(e.getEmpId(), new EmploymentPeriod(s, t));
        }
        Checklist check = checklist(enterCd, month);
        if (check.blocking() > 0) {
            // 다시 집계하며 처음 발견한 퇴근 누락은 이 예외로 트랜잭션이 롤백되면 저장된 점검 목록에 남지 않는다.
            // 그래서 거부 응답에 처리할 사원·날짜를 직접 담는다(#39 리뷰).
            throw conflict("마감 전 처리할 항목이 " + check.blocking() + "건 있어요: " + describe(check.items()));
        }
        Map<Long, List<DailyWorkSummaryRow>> byEmp = new LinkedHashMap<>();
        targets.forEach(id -> byEmp.put(id, new ArrayList<>()));
        // 담당자 수정 값이 있으면 그 값, 없으면 계산값(#315). 확정본과 급여 입력 원장이 같은 유효 값을 쓴다.
        for (DailyWorkSummaryRow r : overrides.effective(enterCd,
                mapper.findMonthRows(enterCd, monthStart, monthEnd))) {
            EmploymentPeriod period = employmentPeriods.get(r.empId());
            if (period != null && period.includes(r.workDate())) {
                byEmp.get(r.empId()).add(r);
            }
        }
        String m = month(month);
        int seq = mapper.maxCloseSeq(enterCd, m) + 1;
        List<CloseHead> previousHeads = mapper.heads(enterCd, m);
        mapper.insertHead(enterCd, m, seq, byEmp.size(), actorLoginId, actorEmpId);
        if (!previousHeads.isEmpty()) {
            CloseHead previous = previousHeads.get(previousHeads.size() - 1);
            mapper.closedEmps(enterCd, m, previous.closeSeq(), null).stream()
                    .filter(e -> !byEmp.containsKey(e.empId()))
                    .forEach(e -> cancelPayrollInput(enterCd, month, e.empId(), actorLoginId));
        }
        byEmp.forEach((empId, rows) -> {
            MonthlyAttendanceTotals t = MonthlyAttendanceTotals.sum(empId, rows);
            mapper.insertEmp(enterCd, m, seq, t, MonthlyAttendanceDays.count(rows));
            Map<LocalDate, DailyWorkSummaryRow> byDate = new LinkedHashMap<>();
            rows.forEach(r -> byDate.put(r.workDate(), r));
            MonthlyAttendanceTotals payable = deductCompLeave(t, byDate,
                    compensations.compLeavePayrollDeductions(enterCd, empId, monthStart, monthEnd, byDate,
                            workHours.workSpansByDate(enterCd, empId, monthStart, monthEnd)));
            toPayrollInput(enterCd, month, payable, actorLoginId);
        });
    }

    /**
     * 확정 근태는 유지하고 보상휴가로 갈음한 구간만 수당 입력에서 뺀다. 차감은 신청한 날의 실제 집계 시간을
     * 넘지 않게 날짜별로 자른 뒤 더하므로 다른 날의 지급 대상 시간은 줄지 않는다.
     */
    static MonthlyAttendanceTotals deductCompLeave(MonthlyAttendanceTotals totals,
            Map<LocalDate, DailyWorkSummaryRow> byDate, List<PayrollDeduction> deductions) {
        Map<LocalDate, int[]> perDay = new LinkedHashMap<>();
        for (PayrollDeduction d : deductions) {
            int[] sum = perDay.computeIfAbsent(d.workDate(), k -> new int[4]);
            sum[0] += d.overtimeMinutes();
            sum[1] += d.nightMinutes();
            sum[2] += d.holidayMinutes();
            sum[3] += d.holidayExcessMinutes();
        }
        int[] cut = new int[4];
        perDay.forEach((date, sum) -> {
            DailyWorkSummaryRow day = byDate.get(date);
            if (day == null) {
                return; // 그 날 집계된 근로가 없으면 뺄 것도 없다
            }
            cut[0] += Math.min(sum[0], n(day.overtimeMinutes()));
            cut[1] += Math.min(sum[1], n(day.nightMinutes()));
            cut[2] += Math.min(sum[2], n(day.holidayMinutes()));
            cut[3] += Math.min(sum[3], n(day.holidayExcessMinutes()));
        });
        return new MonthlyAttendanceTotals(totals.empId(), totals.scheduledDays(), totals.workedDays(),
                totals.leaveMinutes(), totals.recognizedMinutes(), totals.regularMinutes(), totals.extraMinutes(),
                Math.max(0, totals.overtimeMinutes() - cut[0]), Math.max(0, totals.nightMinutes() - cut[1]),
                Math.max(0, totals.holidayMinutes() - cut[2]), Math.max(0, totals.holidayExcessMinutes() - cut[3]));
    }

    private static int n(Integer v) {
        return v == null ? 0 : v;
    }

    /** 급여 입력 원장에 근태 확정 시간을 넣는다(가산 구분: 근로기준법 제56조 제1항 연장, 제2항 휴일, 제3항 야간). */
    private void toPayrollInput(String enterCd, YearMonth month, MonthlyAttendanceTotals t, String actor) {
        put(enterCd, month, t.empId(), PayrollInputItem.OVERTIME_MIN, t.overtimeMinutes(), actor);
        put(enterCd, month, t.empId(), PayrollInputItem.NIGHT_MIN, t.nightMinutes(), actor);
        put(enterCd, month, t.empId(), PayrollInputItem.HOLIDAY_MIN, t.holidayMinutes(), actor);
        put(enterCd, month, t.empId(), PayrollInputItem.HOLIDAY_EXCESS_MIN, t.holidayExcessMinutes(), actor);
    }

    private void cancelPayrollInput(String enterCd, YearMonth month, long empId, String actor) {
        toPayrollInput(enterCd, month, new MonthlyAttendanceTotals(empId, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0), actor);
    }

    private void put(String enterCd, YearMonth month, long empId, PayrollInputItem item, int minutes, String actor) {
        String ref = month(month);
        payrollInputs.put(enterCd, empId, month, item, minutes, PayrollInputSource.ATTENDANCE, ref,
                "근태 월 마감 " + ref, actor);
    }

    /**
     * 급여 모듈용: 근태 월이 CLOSED 일 때 마지막 확정본만. 마감 전·해제 중이면 409. empId 가 있으면 그 사원만.
     */
    @Transactional(readOnly = true)
    public Confirmed confirmed(String enterCd, YearMonth month, Long empId) {
        if (!CLOSED.equals(periods.stage(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, month))) {
            throw conflict(month + " 근태 월이 마감(CLOSED)되지 않아 확정 데이터가 없어요");
        }
        List<CloseHead> heads = mapper.heads(enterCd, month(month));
        if (heads.isEmpty()) {
            throw conflict(month + " 근태 월 확정 데이터가 없어요. 마감을 해제한 뒤 다시 마감해 주세요");
        }
        CloseHead last = heads.get(heads.size() - 1);
        return new Confirmed(month, last.closeSeq(), last.closedAt(),
                mapper.closedEmps(enterCd, month(month), last.closeSeq(), empId));
    }

    static final int MAX_LISTED = 10;

    /** 막는 항목을 "사번 이름 날짜 종류" 로 최대 {@value #MAX_LISTED}건까지 적는다. */
    static String describe(List<CheckItem> items) {
        List<CheckItem> open = items.stream().filter(i -> !i.resolved()).toList();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(open.size(), MAX_LISTED); i++) {
            CheckItem it = open.get(i);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(it.empNo()).append(' ').append(it.empName()).append(' ').append(it.workDate()).append(' ')
                    .append(switch (it.kind()) {
                        case "CORRECTION" -> "결재 중 정정";
                        case "LEAVE" -> "결재 중 휴가";
                        case "MISSING_OUT" -> "퇴근 누락";
                        default -> it.kind();
                    });
        }
        if (open.size() > MAX_LISTED) {
            sb.append(" 외 ").append(open.size() - MAX_LISTED).append("건");
        }
        return sb.toString();
    }

    static String month(YearMonth m) {
        return m.format(MONTH);
    }

    private record EmploymentPeriod(LocalDate from, LocalDate to) {
        boolean includes(LocalDate date) {
            return !date.isBefore(from) && !date.isAfter(to);
        }
    }

    private static WorkPeriodException conflict(String message) {
        return new WorkPeriodException(HttpStatus.CONFLICT, message);
    }
}
