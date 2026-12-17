package com.glassehr.hrstats;

import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.appointment.AppointmentService.Retirement;
import com.glassehr.appointment.EmpStatus;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.BizSite;
import com.glassehr.employee.BizSiteRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeCsv;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.hrstats.HrStatsDtos.CountRow;
import com.glassehr.hrstats.HrStatsDtos.DeptCount;
import com.glassehr.hrstats.HrStatsDtos.DeptOption;
import com.glassehr.hrstats.HrStatsDtos.Export;
import com.glassehr.hrstats.HrStatsDtos.HeadcountFilter;
import com.glassehr.hrstats.HrStatsDtos.HeadcountView;
import com.glassehr.hrstats.HrStatsDtos.MonthRow;
import com.glassehr.hrstats.HrStatsDtos.SiteOption;
import com.glassehr.hrstats.HrStatsDtos.TrendsView;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 기본 인원현황(#293). 기준일 인원은 확정 발령 이력({@link AppointmentService#assignmentsOn}, DECISIONS #59)으로 계산한다 —
 * 전보·퇴직이 반영된 과거 기준일도 맞다. 퇴사 집계에는 확정·미취소 퇴직 발령을 우선하고 없으면 사원 퇴직일을 쓴다.
 *
 * <p>권한: 인사담당(EMP_READ_ALL)은 법인 전체, 부서장(EMP_READ_DEPT)은 맡은 부서와 모든 하위부서(DeptScope,
 * {@link AuthUser#managedDeptIds()}). 보는 범위를 벗어난 부서는 403, 그 법인에 없는 부서는 404(법인 격리).
 *
 * <p>법정 수치가 없는 집계다(인원·입퇴사·이직률은 사내 운영 지표). 이직률 = 기간 퇴사자 ÷ 평균 인원 × 100(이슈 #293 정의),
 * 평균 인원은 기간 중 각 달 말일 인원의 평균. 금액 계산이 없는 집계이고, 비율 표시만 소수 첫째 자리에서 반올림한다.
 */
@Service
public class HrStatsService {

    /** 추이 기간 한도(달). 한 달마다 발령 이력을 다시 읽으므로 너무 길게 받지 않는다. */
    static final int MAX_TREND_MONTHS = 24;

    private final AppointmentService appointments;
    private final EmployeeRepository employees;
    private final OrgDeptService org;
    private final BizSiteRepository sites;
    private final CommonCodeRepository codes;

    public HrStatsService(AppointmentService appointments, EmployeeRepository employees, OrgDeptService org,
            BizSiteRepository sites, CommonCodeRepository codes) {
        this.appointments = appointments;
        this.employees = employees;
        this.org = org;
        this.sites = sites;
        this.codes = codes;
    }

    // ---------------------------------------------------------------- 기준일 인원

    public HeadcountView headcount(AuthUser user, LocalDate asOf, HeadcountFilter f) {
        if (f.gender() != null && !f.gender().equals("M") && !f.gender().equals("F")) {
            throw HrStatsException.badRequest("성별은 M 또는 F예요");
        }
        Scope scope = scope(user, f.deptId(), f.includeSub(), asOf);
        Map<Long, AssignmentView> states = appointments.assignmentsOn(user.enterCd(), asOf);
        Map<Long, Employee> emps = employees.findByEnterCdOrderByEmpNoAsc(user.enterCd()).stream()
                .collect(Collectors.toMap(Employee::getEmpId, e -> e));
        List<Row> rows = new ArrayList<>();
        for (AssignmentView s : states.values()) {
            // 그날 기준 퇴직자는 인원현황에서 뺀다(휴직자는 세고 따로 표시)
            if (!inScope(scope, s.deptId())) {
                continue;
            }
            Employee e = emps.get(s.empId());
            if (e != null && countedOn(e, s, asOf) && matches(e, s, f)) {
                rows.add(new Row(s, e));
            }
        }
        long onLeave = rows.stream().filter(r -> r.state().empStatus() == EmpStatus.ON_LEAVE).count();
        Map<Long, String> deptNames = scope.deptNames();
        Map<Long, Long> deptCounts = new TreeMap<>();
        rows.forEach(r -> deptCounts.merge(r.state().deptId() == null ? -1L : r.state().deptId(), 1L, Long::sum));
        List<DeptCount> byDept = deptCounts.entrySet().stream()
                .map(en -> new DeptCount(en.getKey(), deptNames.getOrDefault(en.getKey(), "(소속 없음)"), en.getValue()))
                .toList();
        Map<String, String> siteNames = siteOptions(user.enterCd()).stream()
                .collect(Collectors.toMap(SiteOption::code, SiteOption::name, (a, b) -> a));
        return new HeadcountView(asOf, rows.size(), onLeave, byDept,
                countBy(rows, r -> r.employee().getEmploymentTypeCode(),
                        codeNames(user.enterCd(), CodeGroups.EMPLOYMENT_TYPE)),
                countBy(rows, r -> r.employee().getSiteCode(), siteNames),
                countBy(rows, r -> r.employee().getGender(), Map.of("M", "남성", "F", "여성")),
                countBy(rows, r -> r.state().jobGradeCode(), codeNames(user.enterCd(), CodeGroups.JOB_GRADE)),
                countBy(rows, r -> r.state().jobTitleCode(), codeNames(user.enterCd(), CodeGroups.JOB_TITLE)),
                scope.deptOptions(), siteOptions(user.enterCd()));
    }

    public Export exportHeadcount(AuthUser user, LocalDate asOf, HeadcountFilter f) {
        HeadcountView v = headcount(user, asOf, f);
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("기본 인원현황\r\n");
        sb.append("기준일,").append(asOf).append("\r\n");
        sb.append("총 인원,").append(v.total()).append("\r\n");
        sb.append("휴직자,").append(v.onLeaveCount()).append("\r\n\r\n");
        appendSection(sb, "부서별 인원", "부서ID,부서명,인원",
                v.byDept().stream().map(d -> d.deptId() + "," + EmployeeCsv.cell(d.name()) + "," + d.count()).toList());
        appendSection(sb, "고용형태별 인원", "코드,이름,인원", codeRows(v.byEmploymentType()));
        appendSection(sb, "사업장별 인원", "코드,이름,인원", codeRows(v.bySite()));
        appendSection(sb, "성별별 인원", "코드,이름,인원", codeRows(v.byGender()));
        appendSection(sb, "직급별 인원", "코드,이름,인원", codeRows(v.byGrade()));
        appendSection(sb, "직책별 인원", "코드,이름,인원", codeRows(v.byTitle()));
        return new Export("hr-headcount-" + asOf + ".csv", sb.toString());
    }

    // ---------------------------------------------------------------- 기간 추이

    public TrendsView trends(AuthUser user, YearMonth from, YearMonth to, Long deptId, boolean includeSub) {
        if (from.isAfter(to)) {
            throw HrStatsException.badRequest("시작 월이 끝 월보다 빠를 수 없어요");
        }
        if (ChronoUnit.MONTHS.between(from, to) + 1 > MAX_TREND_MONTHS) {
            throw HrStatsException.badRequest("추이 기간은 최대 " + MAX_TREND_MONTHS + "개월이에요");
        }
        Scope endScope = scope(user, deptId, includeSub, to.atEndOfMonth());
        List<Employee> emps = employees.findByEnterCdOrderByEmpNoAsc(user.enterCd());
        Map<Long, Long> hireDepts = endScope.targetDeptIds() == null
                ? Map.of() : appointments.departmentsAtHire(user.enterCd());
        Map<Long, Retirement> retirements = appointments.confirmedRetirements(user.enterCd());
        List<MonthRow> months = new ArrayList<>();
        Map<String, Long> reasonCounts = new TreeMap<>();
        long headSum = 0;
        long periodRetirements = 0;
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            LocalDate monthEnd = m.atEndOfMonth();
            Scope scope = endScope;
            if (deptId != null && includeSub && !m.equals(to)) {
                // 종료 월에 검증한 부서가 신설되기 전이면 해당 월은 집계 대상이 없다.
                scope = scope(user, deptId, true, monthEnd, true);
            }
            Map<Long, AssignmentView> states = appointments.assignmentsOn(user.enterCd(), monthEnd);
            long head = 0;
            long hires = 0;
            long rets = 0;
            for (Employee e : emps) {
                LocalDate hire = e.getHireDate();
                if (hire != null && !hire.isBefore(m.atDay(1)) && !hire.isAfter(monthEnd)
                        && inScope(scope, hireDepts.get(e.getEmpId()))) {
                    hires++;
                }
                AssignmentView s = states.get(e.getEmpId());
                if (s == null || !inScope(scope, s.deptId())) {
                    continue; // 입사일 전이거나 보는 범위 밖
                }
                Retirement appointment = retirements.get(e.getEmpId());
                LocalDate retire = appointment == null ? e.getRetireDate() : appointment.date();
                if (retire != null && !retire.isBefore(m.atDay(1)) && !retire.isAfter(monthEnd)) {
                    rets++;
                    reasonCounts.merge(retireReasonKey(e, appointment), 1L, Long::sum);
                }
                if (countedOn(e, s, monthEnd)) {
                    head++;
                }
            }
            months.add(new MonthRow(m.toString(), head, hires, rets, hires - rets));
            headSum += head;
            periodRetirements += rets;
        }
        double average = months.isEmpty() ? 0 : (double) headSum / months.size();
        double rate = average == 0 ? 0 : periodRetirements * 100.0 / average;
        Map<String, String> reasonNames = codeNames(user.enterCd(), CodeGroups.RETIREMENT_REASON);
        List<CountRow> reasons = reasonCounts.entrySet().stream()
                .map(en -> new CountRow(en.getKey(), reasonNames.getOrDefault(en.getKey(), en.getKey()), en.getValue()))
                .toList();
        return new TrendsView(from.toString(), to.toString(), months, reasons, periodRetirements,
                round1(average), round1(rate));
    }

    public Export exportTrends(AuthUser user, YearMonth from, YearMonth to, Long deptId, boolean includeSub) {
        TrendsView v = trends(user, from, to, deptId, includeSub);
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("인원 추이\r\n");
        sb.append("기간,").append(v.from()).append(" ~ ").append(v.to()).append("\r\n\r\n");
        sb.append("월,인원,입사,퇴사,순증\r\n");
        for (MonthRow r : v.months()) {
            sb.append(r.month()).append(',').append(r.headcount()).append(',').append(r.hires()).append(',')
                    .append(r.retirements()).append(',').append(r.netChange()).append("\r\n");
        }
        sb.append("\r\n퇴직 사유별 (기간 퇴사자)\r\n코드,이름,인원\r\n");
        for (CountRow r : v.retireReasons()) {
            sb.append(EmployeeCsv.cell(r.code())).append(',').append(EmployeeCsv.cell(r.name())).append(',')
                    .append(r.count()).append("\r\n");
        }
        sb.append("\r\n기간 퇴사자,").append(v.periodRetirements()).append("\r\n");
        sb.append("평균 인원,").append(v.averageHeadcount()).append("\r\n");
        sb.append("이직률(%),").append(v.turnoverRatePercent()).append("\r\n");
        sb.append("이직률은 기간 퇴사자 ÷ 평균 인원 × 100(이슈 #293 정의)\r\n");
        return new Export("hr-trends-" + v.from() + "-" + v.to() + ".csv", sb.toString());
    }

    // ---------------------------------------------------------------- 내부

    private record Row(AssignmentView state, Employee employee) {
    }

    /** 보는 범위. targetDeptIds 가 null 이면 부서 제한 없음(법인 전체). */
    private record Scope(Set<Long> targetDeptIds, List<DeptOption> deptOptions, Map<Long, String> deptNames) {
    }

    /**
     * 볼 수 있는 부서 범위(AttendanceStatusService.scope 와 같은 기준): 전체 조회 권한이면 모든 부서,
     * 부서장 범위 권한이면 맡은 부서·하위부서. 고른 부서에 없으면 404(다른 법인 격리), 범위 밖이면 403.
     */
    private Scope scope(AuthUser user, Long deptId, boolean includeSub, LocalDate treeDate) {
        return scope(user, deptId, includeSub, treeDate, false);
    }

    private Scope scope(AuthUser user, Long deptId, boolean includeSub, LocalDate treeDate,
            boolean allowMissingDept) {
        OrgTree tree = org.tree(user.enterCd(), treeDate);
        Map<Long, String> names = new LinkedHashMap<>();
        Map<Long, List<Long>> children = new HashMap<>();
        collect(tree.roots(), names, children);
        boolean all = user.has(Permission.EMP_READ_ALL);
        boolean deptHead = user.has(Permission.EMP_READ_DEPT);
        if (!all && !deptHead) {
            throw HrStatsException.forbidden("인원현황을 볼 권한이 없어요");
        }
        if (deptId != null && !names.containsKey(deptId)) {
            if (allowMissingDept) {
                return new Scope(Set.of(), List.of(), names);
            }
            throw HrStatsException.notFound("그 부서는 없어요");
        }
        List<DeptOption> options = names.entrySet().stream()
                .filter(en -> all || user.managedDeptIds().contains(en.getKey()))
                .map(en -> new DeptOption(en.getKey(), en.getValue()))
                .toList();
        if (options.isEmpty()) {
            throw HrStatsException.forbidden("인원현황을 볼 수 있는 부서가 없어요");
        }
        Set<Long> target;
        if (deptId == null) {
            target = all ? null : new LinkedHashSet<>(user.managedDeptIds());
        } else {
            if (!all && !user.managedDeptIds().contains(deptId)) {
                throw HrStatsException.forbidden("이 부서의 인원현황을 볼 권한이 없어요");
            }
            target = includeSub ? subtree(deptId, children) : Set.of(deptId);
            if (includeSub && !all) {
                target.retainAll(user.managedDeptIds());
            }
        }
        return new Scope(target, options, names);
    }

    private static boolean inScope(Scope scope, Long deptId) {
        return scope.targetDeptIds() == null || (deptId != null && scope.targetDeptIds().contains(deptId));
    }

    private static void collect(List<DeptNode> nodes, Map<Long, String> names, Map<Long, List<Long>> children) {
        for (DeptNode n : nodes) {
            names.put(n.deptId(), n.name());
            if (n.parentDeptId() != null) {
                children.computeIfAbsent(n.parentDeptId(), k -> new ArrayList<>()).add(n.deptId());
            }
            collect(n.children(), names, children);
        }
    }

    private static Set<Long> subtree(long deptId, Map<Long, List<Long>> children) {
        Set<Long> out = new LinkedHashSet<>();
        List<Long> stack = new ArrayList<>();
        stack.add(deptId);
        while (!stack.isEmpty()) {
            Long id = stack.remove(stack.size() - 1);
            if (out.add(id)) {
                stack.addAll(children.getOrDefault(id, List.of()));
            }
        }
        return out;
    }

    // 발령 상태에 반영되지 않은 별도 퇴직은 사원 퇴직일 다음 날부터 제외한다.
    private static boolean countedOn(Employee e, AssignmentView s, LocalDate date) {
        LocalDate retireDate = e.getRetireDate();
        return s.empStatus() != EmpStatus.RETIRED && (retireDate == null || !retireDate.isBefore(date));
    }

    private static boolean matches(Employee e, AssignmentView s, HeadcountFilter f) {
        return eq(f.employmentTypeCode(), e.getEmploymentTypeCode())
                && eq(f.siteCode(), e.getSiteCode())
                && eq(f.gender(), e.getGender())
                && eq(f.gradeCode(), s.jobGradeCode())
                && eq(f.titleCode(), s.jobTitleCode());
    }

    private static boolean eq(String filter, String value) {
        return filter == null || filter.equals(value);
    }

    private static List<CountRow> countBy(List<Row> rows, Function<Row, String> key, Map<String, String> names) {
        Map<String, Long> counts = new TreeMap<>();
        for (Row r : rows) {
            String k = key.apply(r);
            if (k != null) {
                counts.merge(k, 1L, Long::sum);
            }
        }
        return counts.entrySet().stream()
                .map(en -> new CountRow(en.getKey(), names.getOrDefault(en.getKey(), en.getKey()), en.getValue()))
                .toList();
    }

    /** 공통코드 이름(코드값 → 이름). 코드가 없으면 코드값을 이름으로 쓴다. */
    private Map<String, String> codeNames(String enterCd, String group) {
        Map<String, String> m = new LinkedHashMap<>();
        for (CommonCode c : codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(enterCd, group)) {
            m.putIfAbsent(c.getCode(), c.getCodeName());
        }
        return m;
    }

    private List<SiteOption> siteOptions(String enterCd) {
        return sites.findByEnterCdAndActiveTrueOrderBySiteCode(enterCd).stream()
                .map(s -> new SiteOption(s.getSiteCode(), s.getSiteName()))
                .toList();
    }

    private static String retireReasonKey(Employee e, Retirement appointment) {
        String code = appointment == null ? null : appointment.reasonCode();
        if (code == null || code.isBlank()) {
            code = e.getRetireReasonCode();
        }
        return code == null || code.isBlank() ? "(미지정)" : code;
    }

    private static void appendSection(StringBuilder sb, String title, String header, List<String> rows) {
        sb.append(title).append("\r\n").append(header).append("\r\n");
        rows.forEach(r -> sb.append(r).append("\r\n"));
        sb.append("\r\n");
    }

    private static List<String> codeRows(List<CountRow> rows) {
        return rows.stream()
                .map(r -> EmployeeCsv.cell(r.code()) + "," + EmployeeCsv.cell(r.name()) + "," + r.count())
                .toList();
    }

    /** 소수 첫째 자리 반올림(비율 표시용 — 이 서비스에는 금액 계산이 없고 비율 반올림만 한다). */
    private static double round1(double v) {
        return BigDecimal.valueOf(v).setScale(1, RoundingMode.HALF_UP).doubleValue();
    }
}