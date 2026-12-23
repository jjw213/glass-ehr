package com.glassehr.attendance;

import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeCsv;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근무 집계 화면(#314). 저장된 일별 집계(attendance_daily_summary)를 여러 사원·기간으로 보여 주고, 법인 재직 사원 전체나
 * 고른 사원들을 한 번에 다시 계산한다.
 * <ul>
 *   <li>조회: 기간·부서(하위 포함 선택)·사번/이름 검색. 그 기간에 재직한(입사일 ≤ 끝, 퇴직일 ≥ 시작) 세션 법인 사원만</li>
 *   <li>일괄 재계산: 사원마다 {@link WorkHoursService#recalculate}를 따로 부른다(사원마다 따로 커밋 — 한 사원이 실패해도
 *       다른 사원 결과는 남는다). 근태 월이 마감된 날은 계산하지 않고 응답의 skippedMonths 에 적는다</li>
 * </ul>
 * 이 클래스 메서드에는 일괄 재계산 전체를 묶는 트랜잭션을 두지 않는다(사원별 부분 성공을 위해).
 */
@Service
public class DailySummaryBoardService {

    /** Oracle IN 목록 한도(1000)보다 작게 나눠 조회한다. */
    private static final int IN_CHUNK = 500;
    /** 한 번에 고를 수 있는 사원 수(운영 보호용, 법정 수치 아님). */
    static final int MAX_SELECTED = 1000;
    /** 응답에 이름을 적어 주는 실패·건너뜀 사원 수(나머지는 인원수만). */
    static final int MAX_LISTED = 50;

    private final DailyWorkSummaryMapper mapper;
    private final WorkHoursService workHours;
    private final EmployeeRepository employees;
    private final OrgDeptService org;
    private final WorkPeriodGuard periods;
    private final WorkSummaryOverrideService overrides;

    public DailySummaryBoardService(DailyWorkSummaryMapper mapper, WorkHoursService workHours,
            EmployeeRepository employees, OrgDeptService org, WorkPeriodGuard periods,
            WorkSummaryOverrideService overrides) {
        this.mapper = mapper;
        this.workHours = workHours;
        this.employees = employees;
        this.org = org;
        this.periods = periods;
        this.overrides = overrides;
    }

    public record DeptOption(long deptId, String name, Long parentId) {
    }

    /**
     * 하루. 시간 값은 유효 값(담당자 수정 값이 있으면 그 값, 없으면 계산값 — #315). holidayMinutes = 휴일근로 8시간 이내 +
     * 초과 합계. items = 항목별 계산값·수정 값·사유·수정자, overridden = 수정된 칸이 있음, calcChanged = 수정한 뒤
     * 다시 계산해 계산값이 달라진 칸이 있음.
     */
    public record Day(LocalDate date, String dayKind, Integer contractMinutes, Integer workedMinutes,
            Integer overtimeMinutes, Integer nightMinutes, Integer holidayMinutes, String leaveKind, String issues,
            LocalDateTime calculatedAt, List<WorkSummaryOverrideService.Cell> items, boolean overridden,
            boolean calcChanged) {
    }

    public record Totals(int contractMinutes, int workedMinutes, int overtimeMinutes, int nightMinutes,
            int holidayMinutes, int days) {
    }

    public record EmpBoard(long empId, String empNo, String name, String deptName, List<Day> days, Totals totals) {
    }

    /** lockedMonths = 기간 안에서 근태 월이 마감된 달(다시 계산하지 않는다). */
    public record Board(LocalDate from, LocalDate to, List<DeptOption> depts, List<YearMonth> lockedMonths,
            List<EmpBoard> employees) {
    }

    public record Export(String fileName, String csv, List<Long> empIds) {
    }

    public record EmpRef(long empId, String empNo, String name, String reason) {
    }

    /**
     * 일괄 재계산 결과. targets = 대상 인원, processed = 계산한 인원, failed/skipped = 실패·건너뜀 인원
     * (앞 {@value #MAX_LISTED}명만 이름과 이유), skippedMonths = 마감돼 건너뛴 달.
     */
    public record BulkResult(int targets, int processed, int failed, int skipped, List<EmpRef> failures,
            List<EmpRef> skips, List<YearMonth> skippedMonths) {
    }

    // ---------------------------------------------------------------- 조회

    @Transactional(readOnly = true)
    public Board board(String enterCd, LocalDate from, LocalDate to, Long deptId, boolean includeSub, String q) {
        checkRange(from, to);
        Map<Long, DeptOption> depts = new LinkedHashMap<>();
        Map<Long, List<Long>> children = new HashMap<>();
        // 사원 필터가 current_dept_id를 사용하므로 조직 트리도 같은 현재 기준으로 조회한다.
        collect(org.tree(enterCd, org.today()).roots(), null, depts, children);
        Set<Long> deptFilter = null;
        if (deptId != null) {
            // 다른 법인 부서나 없는 부서는 드러내지 않고 404(#125).
            if (!depts.containsKey(deptId)) {
                throw AttendanceException.notFound("부서가 없어요: " + deptId);
            }
            deptFilter = new HashSet<>();
            addDept(deptId, includeSub, children, deptFilter);
        }
        String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
        List<Employee> targets = new ArrayList<>();
        for (Employee e : employed(enterCd, from, to)) {
            if (deptFilter != null && !deptFilter.contains(e.getCurrentDeptId())) {
                continue;
            }
            if (!needle.isEmpty() && !contains(e.getEmpNo(), needle) && !contains(e.getName(), needle)) {
                continue;
            }
            targets.add(e);
        }
        Map<Long, List<DailyWorkSummaryRow>> rows = rowsByEmp(enterCd, targets, from, to);
        Map<WorkSummaryOverrideService.Key, Map<WorkSummaryOverrideItem, WorkSummaryOverrideStore.Entry>> active =
                overrides.active(enterCd, rows.values().stream().flatMap(List::stream).toList());
        List<EmpBoard> out = new ArrayList<>();
        for (Employee e : targets) {
            List<Day> days = new ArrayList<>();
            int contract = 0;
            int worked = 0;
            int overtime = 0;
            int night = 0;
            int holiday = 0;
            for (DailyWorkSummaryRow calc : rows.getOrDefault(e.getEmpId(), List.of())) {
                if (!employedOn(e, calc.workDate())) {
                    continue;
                }
                Map<WorkSummaryOverrideItem, WorkSummaryOverrideStore.Entry> m =
                        active.get(new WorkSummaryOverrideService.Key(calc.empId(), calc.workDate()));
                DailyWorkSummaryRow r = m == null ? calc : WorkSummaryOverrideService.apply(calc, m);
                List<WorkSummaryOverrideService.Cell> cells = WorkSummaryOverrideService.cells(calc, m);
                int hol = n(r.holidayMinutes()) + n(r.holidayExcessMinutes());
                days.add(new Day(r.workDate(), r.dayKind(), r.contractMinutes(), r.workedMinutes(),
                        r.overtimeMinutes(), r.nightMinutes(), hol, r.leaveKind(), r.issues(), r.calculatedAt(),
                        cells, m != null, cells.stream().anyMatch(WorkSummaryOverrideService.Cell::calcChanged)));
                contract += n(r.contractMinutes());
                worked += n(r.workedMinutes());
                overtime += n(r.overtimeMinutes());
                night += n(r.nightMinutes());
                holiday += hol;
            }
            DeptOption d = e.getCurrentDeptId() == null ? null : depts.get(e.getCurrentDeptId());
            out.add(new EmpBoard(e.getEmpId(), e.getEmpNo(), e.getName(), d == null ? null : d.name(), days,
                    new Totals(contract, worked, overtime, night, holiday, days.size())));
        }
        return new Board(from, to, List.copyOf(depts.values()), lockedMonths(enterCd, from, to), out);
    }

    /** 화면과 같은 범위의 CSV(엑셀에서 열리게 UTF-8 BOM). 사원·날짜마다 한 줄. 다운로드 로그는 컨트롤러가 남긴다. */
    @Transactional(readOnly = true)
    public Export export(String enterCd, LocalDate from, LocalDate to, Long deptId, boolean includeSub, String q) {
        Board b = board(enterCd, from, to, deptId, includeSub, q);
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("사번,성명,부서,일자,근무구분,소정(분),실근로(분),연장(분),야간(분),휴일(분),휴가,계산 시각,수정 항목\r\n");
        for (EmpBoard e : b.employees()) {
            for (Day d : e.days()) {
                sb.append(EmployeeCsv.cell(e.empNo())).append(',')
                        .append(EmployeeCsv.cell(e.name())).append(',')
                        .append(EmployeeCsv.cell(e.deptName())).append(',')
                        .append(d.date()).append(',')
                        .append(EmployeeCsv.cell(d.dayKind())).append(',')
                        .append(num(d.contractMinutes())).append(',')
                        .append(num(d.workedMinutes())).append(',')
                        .append(num(d.overtimeMinutes())).append(',')
                        .append(num(d.nightMinutes())).append(',')
                        .append(num(d.holidayMinutes())).append(',')
                        .append(EmployeeCsv.cell(d.leaveKind())).append(',')
                        .append(d.calculatedAt() == null ? "" : d.calculatedAt().toString().replace('T', ' '))
                        .append(',')
                        .append(EmployeeCsv.cell(String.join(" ", d.items().stream()
                                .filter(c -> c.valueMinutes() != null).map(c -> c.item().label()).toList())))
                        .append("\r\n");
            }
        }
        return new Export("work-summary-" + from + "_" + to + ".csv", sb.toString(),
                b.employees().stream().map(EmpBoard::empId).toList());
    }

    // ---------------------------------------------------------------- 일괄 재계산

    /**
     * empIds 가 null 이면 [from, to]에 재직한 법인 사원 전체, 아니면 고른 사원들(모두 세션 법인 사원이어야 함 — 아니면 404).
     * 사원마다 재직 기간과 열린(마감 안 된) 달로 잘라 계산한다. 계산할 날이 없으면 건너뜀, 예외가 나면 실패로 센다.
     */
    public BulkResult recalculateBulk(String enterCd, List<Long> empIds, LocalDate from, LocalDate to,
            String actor) {
        checkRange(from, to);
        List<Employee> targets;
        if (empIds == null) {
            targets = employed(enterCd, from, to);
        } else {
            Set<Long> ids = new LinkedHashSet<>(empIds);
            if (ids.isEmpty()) {
                throw AttendanceException.badRequest("다시 계산할 사원을 골라 주세요");
            }
            if (ids.size() > MAX_SELECTED) {
                throw AttendanceException.badRequest("한 번에 " + MAX_SELECTED + "명까지 고를 수 있어요");
            }
            Map<Long, Employee> found = new HashMap<>();
            for (Employee e : employees.findByEnterCdAndEmpIdIn(enterCd, ids)) {
                found.put(e.getEmpId(), e);
            }
            targets = new ArrayList<>();
            for (Long id : ids) {
                Employee e = found.get(id);
                if (e == null) {
                    // 다른 법인 사원은 존재 여부를 드러내지 않고 404(#125·#126).
                    throw AttendanceException.notFound("사원이 없어요: " + id);
                }
                targets.add(e);
            }
        }
        List<YearMonth> locked = lockedMonths(enterCd, from, to);
        List<LocalDate[]> open = openRanges(from, to, new HashSet<>(locked));
        int processed = 0;
        int failed = 0;
        int skipped = 0;
        List<EmpRef> failures = new ArrayList<>();
        List<EmpRef> skips = new ArrayList<>();
        for (Employee e : targets) {
            List<LocalDate[]> ranges = clip(open, e.getHireDate(), e.getRetireDate());
            if (ranges.isEmpty()) {
                skipped++;
                if (skips.size() < MAX_LISTED) {
                    skips.add(ref(e, open.isEmpty() ? "마감된 달이에요" : "이 기간에 재직하지 않았어요"));
                }
                continue;
            }
            try {
                for (LocalDate[] r : ranges) {
                    workHours.recalculate(enterCd, e.getEmpId(), r[0], r[1], actor);
                }
                processed++;
            } catch (RuntimeException ex) {
                failed++;
                if (failures.size() < MAX_LISTED) {
                    failures.add(ref(e, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage()));
                }
            }
        }
        return new BulkResult(targets.size(), processed, failed, skipped, failures, skips, locked);
    }

    // ---------------------------------------------------------------- 내부

    private static EmpRef ref(Employee e, String reason) {
        return new EmpRef(e.getEmpId(), e.getEmpNo(), e.getName(), reason);
    }

    /** [from, to] 중 마감 안 된 달의 연속 구간들. */
    static List<LocalDate[]> openRanges(LocalDate from, LocalDate to, Set<YearMonth> locked) {
        List<LocalDate[]> out = new ArrayList<>();
        LocalDate start = null;
        LocalDate end = null;
        for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)); m = m.plusMonths(1)) {
            LocalDate s = m.atDay(1).isBefore(from) ? from : m.atDay(1);
            LocalDate e = m.atEndOfMonth().isAfter(to) ? to : m.atEndOfMonth();
            if (locked.contains(m)) {
                if (start != null) {
                    out.add(new LocalDate[] {start, end});
                    start = null;
                }
                continue;
            }
            if (start == null) {
                start = s;
            }
            end = e;
        }
        if (start != null) {
            out.add(new LocalDate[] {start, end});
        }
        return out;
    }

    /** 구간들을 재직 기간 [hire, retire]로 자른다(빈 구간은 버림). */
    private static List<LocalDate[]> clip(List<LocalDate[]> ranges, LocalDate hire, LocalDate retire) {
        List<LocalDate[]> out = new ArrayList<>();
        for (LocalDate[] r : ranges) {
            LocalDate s = hire != null && hire.isAfter(r[0]) ? hire : r[0];
            LocalDate e = retire != null && retire.isBefore(r[1]) ? retire : r[1];
            if (!s.isAfter(e)) {
                out.add(new LocalDate[] {s, e});
            }
        }
        return out;
    }

    private List<YearMonth> lockedMonths(String enterCd, LocalDate from, LocalDate to) {
        List<YearMonth> out = new ArrayList<>();
        for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)); m = m.plusMonths(1)) {
            if (periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m)) {
                out.add(m);
            }
        }
        return out;
    }

    /** 세션 법인 사원 중 [from, to]에 재직한 사원(입사일 ≤ to, 퇴직일 ≥ from), 사번 순. */
    private List<Employee> employed(String enterCd, LocalDate from, LocalDate to) {
        return employees.findByEnterCdOrderByEmpNoAsc(enterCd).stream()
                .filter(e -> (e.getHireDate() == null || !e.getHireDate().isAfter(to))
                        && (e.getRetireDate() == null || !e.getRetireDate().isBefore(from)))
                .toList();
    }

    private static boolean employedOn(Employee employee, LocalDate date) {
        return (employee.getHireDate() == null || !date.isBefore(employee.getHireDate()))
                && (employee.getRetireDate() == null || !date.isAfter(employee.getRetireDate()));
    }

    private Map<Long, List<DailyWorkSummaryRow>> rowsByEmp(String enterCd, List<Employee> targets, LocalDate from,
            LocalDate to) {
        Map<Long, List<DailyWorkSummaryRow>> out = new HashMap<>();
        List<Long> ids = targets.stream().map(Employee::getEmpId).toList();
        for (int i = 0; i < ids.size(); i += IN_CHUNK) {
            Collection<Long> chunk = ids.subList(i, Math.min(ids.size(), i + IN_CHUNK));
            for (DailyWorkSummaryRow r : mapper.findRangeForEmps(enterCd, chunk, from, to)) {
                out.computeIfAbsent(r.empId(), k -> new ArrayList<>()).add(r);
            }
        }
        out.values().forEach(l -> l.sort((a, b) -> a.workDate().compareTo(b.workDate())));
        return out;
    }

    private static void collect(List<DeptNode> nodes, Long parent, Map<Long, DeptOption> out,
            Map<Long, List<Long>> children) {
        for (DeptNode n : nodes) {
            out.put(n.deptId(), new DeptOption(n.deptId(), n.name(), parent));
            if (parent != null) {
                children.computeIfAbsent(parent, k -> new ArrayList<>()).add(n.deptId());
            }
            collect(n.children(), n.deptId(), out, children);
        }
    }

    private static void addDept(long deptId, boolean includeSub, Map<Long, List<Long>> children, Set<Long> out) {
        out.add(deptId);
        if (includeSub) {
            for (Long c : children.getOrDefault(deptId, List.of())) {
                addDept(c, true, children, out);
            }
        }
    }

    private static boolean contains(String s, String needle) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static int n(Integer v) {
        return v == null ? 0 : v;
    }

    private static String num(Integer v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw AttendanceException.badRequest("기간(from, to)을 보내 주세요");
        }
        if (to.isBefore(from)) {
            throw AttendanceException.badRequest("끝 날짜가 시작 날짜보다 앞이에요");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > WorkHoursService.MAX_RANGE_DAYS) {
            throw AttendanceException.badRequest("한 번에 " + WorkHoursService.MAX_RANGE_DAYS + "일까지 볼 수 있어요");
        }
    }
}
