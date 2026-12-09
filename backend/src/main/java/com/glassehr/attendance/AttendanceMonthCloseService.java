package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceMonthCloseMapper.CheckItem;
import com.glassehr.attendance.AttendanceMonthCloseMapper.CloseHead;
import com.glassehr.attendance.AttendanceMonthCloseMapper.ClosedEmp;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.workperiod.PeriodAdvanceListener;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 *   <li>사원별 시간 분류 합계를 확정 테이블(V083)에 새 마감 번호로 넣는다.</li>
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
    private final Clock clock;

    @Autowired
    public AttendanceMonthCloseService(AttendanceMonthCloseMapper mapper, WorkHoursService workHours,
            EmployeeRepository employees, WorkPeriodGuard periods) {
        this(mapper, workHours, employees, periods, Clock.system(WorkHoursService.SEOUL));
    }

    AttendanceMonthCloseService(AttendanceMonthCloseMapper mapper, WorkHoursService workHours,
            EmployeeRepository employees, WorkPeriodGuard periods, Clock clock) {
        this.mapper = mapper;
        this.workHours = workHours;
        this.employees = employees;
        this.periods = periods;
        this.clock = clock;
    }

    /** 점검 목록. blocking = 마감을 막는 항목 수(퇴근 누락 중 정책이 종업 시각으로 채운 날은 참고만). */
    public record Checklist(YearMonth month, String stage, List<CheckItem> items, int blocking) {
    }

    public record CloseView(Checklist checklist, List<CloseHead> closes) {
    }

    /** 급여 모듈용 확정 데이터. */
    public record Confirmed(YearMonth month, int closeSeq, LocalDateTime closedAt, List<ClosedEmp> employees) {
    }

    @Transactional(readOnly = true)
    public CloseView view(String enterCd, YearMonth month) {
        return new CloseView(checklist(enterCd, month), mapper.heads(enterCd, month(month)));
    }

    /** 마감 전 점검 목록(저장된 일별 집계 기준 — 마감 때는 다시 계산한 뒤 한 번 더 본다). */
    @Transactional(readOnly = true)
    public Checklist checklist(String enterCd, YearMonth month) {
        LocalDate from = month.atDay(1);
        LocalDate to = month.atEndOfMonth();
        List<CheckItem> items = new ArrayList<>();
        items.addAll(mapper.pendingCorrections(enterCd, from, to));
        items.addAll(mapper.pendingLeaves(enterCd, from, to));
        items.addAll(mapper.missingOuts(enterCd, from, to));
        int blocking = (int) items.stream().filter(i -> !i.resolved()).count();
        return new Checklist(month, periods.stage(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, month), List.copyOf(items),
                blocking);
    }

    @Override
    public void beforeAdvance(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId) {
        if (kind != WorkPeriodKind.ATTENDANCE_MONTH || !CLOSED.equals(to)) {
            return;
        }
        if (!LocalDate.now(clock).isAfter(month.atEndOfMonth())) {
            throw conflict(month + " 근태 월이 끝난 뒤(다음 달 1일부터) 마감할 수 있어요");
        }
        LocalDate monthStart = month.atDay(1);
        LocalDate monthEnd = month.atEndOfMonth();
        TreeSet<Long> targets = new TreeSet<>();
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
        }
        Checklist check = checklist(enterCd, month);
        if (check.blocking() > 0) {
            throw conflict("마감 전 처리할 항목이 " + check.blocking()
                    + "건 있어요(결재 중 정정·휴가, 퇴근 누락). 점검 목록을 확인해 주세요");
        }
        Map<Long, List<DailyWorkSummaryRow>> byEmp = new LinkedHashMap<>();
        targets.forEach(id -> byEmp.put(id, new ArrayList<>()));
        for (DailyWorkSummaryRow r : mapper.findMonthRows(enterCd, monthStart, monthEnd)) {
            byEmp.computeIfAbsent(r.empId(), k -> new ArrayList<>()).add(r);
        }
        String m = month(month);
        int seq = mapper.maxCloseSeq(enterCd, m) + 1;
        mapper.insertHead(enterCd, m, seq, byEmp.size(), actorLoginId, actorEmpId);
        byEmp.forEach((empId, rows) -> mapper.insertEmp(enterCd, m, seq, MonthlyAttendanceTotals.sum(empId, rows)));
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

    static String month(YearMonth m) {
        return m.format(MONTH);
    }

    private static WorkPeriodException conflict(String message) {
        return new WorkPeriodException(HttpStatus.CONFLICT, message);
    }
}
