package com.glassehr.attendance;

import com.glassehr.attendance.WeeklyHoursMonitor.Limits;
import com.glassehr.attendance.WeeklyHoursMonitor.Status;
import com.glassehr.attendance.WeeklyHoursMonitor.Week;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateItem;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주 52시간 모니터링(#31). 이번 주(서울 기준 오늘이 속한 1주, 시작 요일은 법인 설정 — {@link WeekStartService}, #355)를 저장 없이 계산해 본인 게이지와 부서별 표를 만든다.
 * 한도는 legal_rate(근로기준법 제50조 제1항 WEEKLY_STANDARD_WORK_HOURS, 제53조 제1항 WEEKLY_OVERTIME_LIMIT_HOURS)를
 * 그 주 월요일 기준으로 읽고, 경고 기준(남은 분)은 법인 설정 {@link EnterSettingKey#WEEKLY_HOURS_WARN_REMAIN_MINUTES}(#131).
 * 판정 규칙: {@link WeeklyHoursMonitor}. 설계: docs/weekly-hours-monitor-design.md
 */
@Service
public class WeeklyHoursService {

    /** 시간 → 분 환산(시계 단위, 법정 수치 아님). */
    private static final BigDecimal MINUTES_PER_HOUR = BigDecimal.valueOf(60);

    private final WorkHoursService workHours;
    private final LegalRateService legalRates;
    private final EmployeeRepository employees;
    private final OrgDeptService org;
    private final EnterSettingService settings;
    private final Clock clock;

    @Autowired
    public WeeklyHoursService(WorkHoursService workHours, LegalRateService legalRates, EmployeeRepository employees,
            OrgDeptService org, EnterSettingService settings) {
        this(workHours, legalRates, employees, org, settings, Clock.system(WorkHoursService.SEOUL));
    }

    WeeklyHoursService(WorkHoursService workHours, LegalRateService legalRates, EmployeeRepository employees,
            OrgDeptService org, EnterSettingService settings, Clock clock) {
        this.workHours = workHours;
        this.legalRates = legalRates;
        this.employees = employees;
        this.org = org;
        this.settings = settings;
        this.clock = clock.withZone(WorkHoursService.SEOUL);
    }

    public record EmpWeek(long empId, String empNo, String name, Long deptId, Week week) {
    }

    public record MyWeek(LocalDate weekStart, LocalDate weekEnd, LocalDate today, Limits limits, EmpWeek me) {
    }

    public record DeptWeek(Long deptId, String deptName, int nearCount, int overCount, List<EmpWeek> employees) {
    }

    public record TeamWeek(LocalDate weekStart, LocalDate weekEnd, LocalDate today, Limits limits, int nearCount,
            int overCount, List<DeptWeek> departments) {
    }

    /** 본인 이번 주. 사원과 연결되지 않은 계정은 403. */
    @Transactional(readOnly = true)
    public MyWeek mine(AuthUser user) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 볼 수 있어요", List.of());
        }
        Employee e = employees.findByEnterCdAndEmpId(user.enterCd(), user.empId())
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + user.empId()));
        LocalDate today = LocalDate.now(clock);
        WorkHoursService.WeekInputs week = workHours.weekInputs(e.getEnterCd(), today);
        // 본인 주는 근무유형 덮어쓰기까지 반영한 그 사원의 1주(#355). 계산 결과의 첫날·끝날이 그 주다.
        List<DailyWorkSummaryRow> all = workHours.computeWeek(e.getEmpId(), week);
        LocalDate start = all.isEmpty() ? week.weekStart() : all.get(0).workDate();
        LocalDate end = all.isEmpty() ? week.weekEnd() : all.get(all.size() - 1).workDate();
        Limits limits = limits(e.getEnterCd(), start);
        return new MyWeek(start, end, today, limits, toEmpWeek(e, all, limits, today));
    }

    /**
     * 볼 수 있는 사원(전체 조회 권한이면 전체, 부서장이면 맡은 부서·하위부서 소속)의 이번 주를 부서별로.
     * 그 주에 재직한 사원만(입사일 ≤ 일요일, 퇴직일 ≥ 월요일 — 퇴직일 당일까지 재직). 부서 안은 초과·근접 먼저, 사번 순.
     */
    @Transactional(readOnly = true)
    public TeamWeek team(AuthUser user) {
        LocalDate today = LocalDate.now(clock);
        WorkHoursService.WeekInputs week = workHours.weekInputs(user.enterCd(), today);
        // 표 머리의 이번 주는 법인 기준 1주(#355). 근무유형으로 시작 요일을 덮어쓴 사원은 그 사원의 주로 계산된다.
        LocalDate monday = week.weekStart();
        LocalDate sunday = week.weekEnd();
        Limits limits = limits(user.enterCd(), monday);
        Map<Long, String> deptNames = new HashMap<>();
        collectNames(org.tree(user.enterCd(), today).roots(), deptNames);

        Map<Long, List<EmpWeek>> byDept = new LinkedHashMap<>();
        // 휴일 달력(week)이 현재 법인 것이므로 현재 법인 사원만 계산한다(#125).
        for (Employee e : employees.findByEnterCdOrderByEmpNoAsc(user.enterCd())) {
            boolean employed = !e.getHireDate().isAfter(sunday)
                    && (e.getRetireDate() == null || !e.getRetireDate().isBefore(monday));
            if (!employed || !user.canSeeEmployee(e.getEmpId(), e.getCurrentDeptId())) {
                continue;
            }
            byDept.computeIfAbsent(e.getCurrentDeptId(), k -> new ArrayList<>()).add(empWeek(e, week, limits, today));
        }
        Comparator<EmpWeek> order = Comparator.comparingInt((EmpWeek w) -> -w.week().status().ordinal())
                .thenComparing(EmpWeek::empNo);
        List<DeptWeek> depts = new ArrayList<>();
        for (Map.Entry<Long, List<EmpWeek>> en : byDept.entrySet()) {
            List<EmpWeek> list = en.getValue().stream().sorted(order).toList();
            String name = en.getKey() == null ? "부서 없음" : deptNames.getOrDefault(en.getKey(), "부서 " + en.getKey());
            depts.add(new DeptWeek(en.getKey(), name, count(list, Status.NEAR), count(list, Status.OVER), list));
        }
        depts.sort(Comparator.comparing(DeptWeek::deptName));
        int near = depts.stream().mapToInt(DeptWeek::nearCount).sum();
        int over = depts.stream().mapToInt(DeptWeek::overCount).sum();
        return new TeamWeek(monday, sunday, today, limits, near, over, depts);
    }

    /**
     * 그 주 첫날(#355 주 시작 요일)부터 오늘까지만 더한다. computeWeek 는 1주 7일을 모두 계산하는데, 간주(SCHEDULE, #285) 날은
     * 근무일정만으로 근무시간이 나오므로 오지 않은 날까지 더하면 주 첫날부터 그 주 일정 전체가 누적으로 보인다.
     * 앞날을 빼도 지난 날의 연장 구분은 바뀌지 않는다(주 기준 초과는 날짜 순으로 쌓인다).
     */
    private EmpWeek empWeek(Employee e, WorkHoursService.WeekInputs week, Limits limits, LocalDate today) {
        return toEmpWeek(e, workHours.computeWeek(e.getEmpId(), week), limits, today);
    }

    private EmpWeek toEmpWeek(Employee e, List<DailyWorkSummaryRow> all, Limits limits, LocalDate today) {
        List<DailyWorkSummaryRow> rows = all.stream().filter(r -> !r.workDate().isAfter(today)).toList();
        Week w = WeeklyHoursMonitor.judge(rows, limits);
        return new EmpWeek(e.getEmpId(), e.getEmpNo(), e.getName(), e.getCurrentDeptId(), w);
    }

    /**
     * 근로기준법 제50조 제1항·제53조 제1항 한도를 그 주 월요일 기준으로 읽는다. 값이 없으면 LegalRateException(409).
     * 근접 경고 기준은 그 법인의 그 주 월요일 설정값(#131).
     */
    Limits limits(String enterCd, LocalDate monday) {
        return new Limits(hoursAsMinutes(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, monday),
                hoursAsMinutes(LegalRateItem.WEEKLY_OVERTIME_LIMIT_HOURS, monday),
                settings.value(enterCd, EnterSettingKey.WEEKLY_HOURS_WARN_REMAIN_MINUTES, monday));
    }

    private int hoursAsMinutes(LegalRateItem item, LocalDate date) {
        LegalRateRow row = legalRates.getEffective(item, date);
        try {
            return row.rateValue().multiply(MINUTES_PER_HOUR).intValueExact();
        } catch (ArithmeticException ex) {
            throw new IllegalStateException("기준값을 분 정수로 바꿀 수 없어요: " + row.itemCode() + " " + row.effectiveFrom());
        }
    }

    private static int count(List<EmpWeek> list, Status s) {
        return (int) list.stream().filter(w -> w.week().status() == s).count();
    }

    private static void collectNames(List<DeptNode> nodes, Map<Long, String> out) {
        for (DeptNode n : nodes) {
            out.put(n.deptId(), n.name());
            collectNames(n.children(), out);
        }
    }
}
