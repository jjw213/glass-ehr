package com.glassehr.attendance;

import com.glassehr.attendance.DailyWorkSummaryMapper.EmpPunch;
import com.glassehr.attendance.DailyWorkSummaryMapper.PunchRecord;
import com.glassehr.attendance.LeaveDtos.LeaveView;
import com.glassehr.attendance.LeaveDtos.TeamLeaveView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeCsv;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근태 현황(#40). 저장된 일별 집계(attendance_daily_summary)·출퇴근 기록·휴가 신청을 읽어 보여 주기만 한다(계산·저장 없음).
 * <ul>
 *   <li>개인 월간 캘린더: 로그인 사원 본인의 날마다 근무구분·출퇴근·근무/연장/야간/휴일 분·휴가</li>
 *   <li>팀 현황: 한 부서의 오늘 상태(근무 중·퇴근·휴가·미출근·휴무)와 월간 표. 전체 조회 권한은 모든 부서,
 *       부서장은 맡은 부서·하위부서만. 법정휴가 종류명은 {@link LeaveService#team}이 가린다(#36)</li>
 * </ul>
 * 그날 적용 실적 방식이 간주(SCHEDULE, #285)면 출퇴근 기록과 관계없이 근무한 것으로 본다({@link DailyAttendanceService}와
 * 같은 기준): 오늘 상태는 기록이 없어도 근무 중(승인된 결근 신청이 있으면 미출근), 월간 표는 퇴근 누락을 표시하지 않는다.
 * 실적 방식은 저장된 일별 집계 행의 값을 먼저 쓰고, 집계가 없는 날만 적용 정책({@link AttendanceRecordPolicyService})에서 읽는다.
 */
@Service
public class AttendanceStatusService {

    /** Oracle IN 목록 한도(1000)보다 작게 나눠 조회한다. */
    private static final int IN_CHUNK = 500;
    private static final String APPROVED = LeaveRequest.Status.APPROVED.name();
    private static final String IN_PROGRESS = LeaveRequest.Status.IN_PROGRESS.name();
    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");

    private final DailyWorkSummaryMapper mapper;
    private final WorkHoursService workHours;
    private final LeaveService leaves;
    private final EmployeeRepository employees;
    private final OrgDeptService org;
    private final AttendanceRecordPolicyService recordPolicies;
    private final WorkSummaryOverrideService overrides;
    private final ApprovedWorkTypes workTypes;
    private final WeekStartService weekStarts;
    private final Clock clock;

    @Autowired
    public AttendanceStatusService(DailyWorkSummaryMapper mapper, WorkHoursService workHours, LeaveService leaves,
            EmployeeRepository employees, OrgDeptService org, AttendanceRecordPolicyService recordPolicies,
            WorkSummaryOverrideService overrides, ApprovedWorkTypes workTypes, WeekStartService weekStarts) {
        this(mapper, workHours, leaves, employees, org, recordPolicies, overrides, workTypes, weekStarts,
                Clock.system(WorkHoursService.SEOUL));
    }

    AttendanceStatusService(DailyWorkSummaryMapper mapper, WorkHoursService workHours, LeaveService leaves,
            EmployeeRepository employees, OrgDeptService org, AttendanceRecordPolicyService recordPolicies,
            WorkSummaryOverrideService overrides, ApprovedWorkTypes workTypes, WeekStartService weekStarts,
            Clock clock) {
        this.workTypes = workTypes;
        this.weekStarts = weekStarts;
        this.mapper = mapper;
        this.workHours = workHours;
        this.leaves = leaves;
        this.employees = employees;
        this.org = org;
        this.recordPolicies = recordPolicies;
        this.overrides = overrides;
        this.clock = clock.withZone(WorkHoursService.SEOUL);
    }

    /** 그날 휴가 하나. status = IN_PROGRESS(결재 중)·APPROVED. */
    public record LeaveMark(String typeName, String unit, String status) {
    }

    /**
     * 캘린더 하루. calculated = 일별 집계가 있는지(없으면 분 값은 null). firstIn/lastOut 은 원시 출퇴근 기록(정정 전).
     * provisional = 저장된 집계가 없는 간주 날을 저장하지 않고 계산한 미확정 값(#333). 이때 calculated 는 false 다.
     */
    public record CalendarDay(LocalDate date, String dayKind, LocalDateTime firstIn, LocalDateTime lastOut,
            boolean calculated, Integer workedMinutes, Integer overtimeMinutes, Integer nightMinutes,
            Integer holidayMinutes, Integer leaveMinutes, String issues, List<LeaveMark> leaves,
            boolean provisional) {
    }

    /** 월 합계. leaveDays = 승인 휴가가 있는 날 수(반차 포함). provisional = 미확정(계산 전) 값이 섞였는지(#333). */
    public record Totals(int workedMinutes, int overtimeMinutes, int nightMinutes, int holidayMinutes,
            int leaveDays, boolean provisional) {

        public Totals(int workedMinutes, int overtimeMinutes, int nightMinutes, int holidayMinutes, int leaveDays) {
            this(workedMinutes, overtimeMinutes, nightMinutes, holidayMinutes, leaveDays, false);
        }
    }

    public record MyMonth(YearMonth month, long empId, String empName, List<CalendarDay> days, Totals totals) {
    }

    public record DeptOption(long deptId, String name) {
    }

    /** 오늘 상태. 휴가는 출퇴근 기록이 없을 때만(반차 후 출근하면 근무 중·퇴근). */
    public enum TodayStatus { WORKING, DONE, LEAVE, NOT_IN, OFF }

    /** typeName = 그날 승인된 근태 구분(#374) 표시 이름(여럿이면 ·로 잇는다). 없으면 null. */
    public record EmpToday(long empId, String empNo, String name, TodayStatus status, LocalDateTime firstIn,
            LocalDateTime lastOut, String leaveName, String typeName) {
    }

    public record TeamToday(LocalDate date, Long deptId, String deptName, List<DeptOption> depts,
            Map<TodayStatus, Integer> counts, List<EmpToday> employees) {
    }

    /**
     * 팀 월간 표 한 칸. leaveName 은 가린 이름일 수 있다. missingOut = 출근만 있고 퇴근 기록이 없음.
     * provisional = 저장된 집계가 없는 간주 날의 미확정 값(#333). typeName = 그날 승인된 근태 구분(#374) 표시 이름.
     */
    public record TeamDay(LocalDate date, String dayKind, Integer workedMinutes, Integer overtimeMinutes,
            String leaveName, boolean leavePending, LocalDateTime firstIn, LocalDateTime lastOut,
            boolean missingOut, boolean provisional, String typeName) {
    }

    public record EmpMonth(long empId, String empNo, String name, List<TeamDay> days, Totals totals) {
    }

    public record TeamMonth(YearMonth month, Long deptId, String deptName, List<DeptOption> depts,
            List<EmpMonth> employees) {
    }

    /** 내보낸 파일과 로그 대상. */
    public record Export(String fileName, String csv, List<Long> empIds) {
    }

    // ---------------------------------------------------------------- 개인

    /** 로그인 사원 본인의 월간 캘린더. 사원과 연결되지 않은 계정은 403. */
    @Transactional(readOnly = true)
    public MyMonth myMonth(AuthUser user, YearMonth month) {
        if (user.empId() == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 볼 수 있어요", List.of());
        }
        String enterCd = user.enterCd();
        long empId = user.empId();
        Employee e = employees.findByEnterCdAndEmpId(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + empId));
        LocalDate from = month.atDay(1);
        LocalDate to = month.atEndOfMonth();

        Map<LocalDate, String> kinds = new HashMap<>();
        for (WorkHoursService.ScheduledDay d : workHours.scheduledDays(enterCd, empId, from, to)) {
            kinds.put(d.date(), d.kind().name());
        }
        Map<LocalDate, DailyWorkSummaryRow> sums = new HashMap<>();
        for (DailyWorkSummaryRow r : overrides.effective(enterCd, mapper.findRange(enterCd, empId, from, to))) {
            sums.put(r.workDate(), r);
        }
        Map<LocalDate, DailyWorkSummaryRow> prov = provisional(enterCd, empId, from, to, sums.keySet(),
                LocalDate.now(clock), new HashMap<>());
        sums.putAll(prov);
        Map<LocalDate, WorkHoursService.Shift> inOut = shifts(
                mapper.findPunches(enterCd, empId, from, to.plusDays(1)), from, to);
        Map<LocalDate, List<LeaveMark>> marks = new HashMap<>();
        for (LeaveView v : leaves.list(user, empId, from, to)) {
            if (!APPROVED.equals(v.status()) && !IN_PROGRESS.equals(v.status())) {
                continue;
            }
            for (LeaveDtos.DayView d : v.leaveDays()) {
                if (!d.date().isBefore(from) && !d.date().isAfter(to)) {
                    marks.computeIfAbsent(d.date(), k -> new ArrayList<>())
                            .add(new LeaveMark(v.leaveTypeName(), v.unit(), v.status()));
                }
            }
        }

        List<CalendarDay> days = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            DailyWorkSummaryRow s = sums.get(d);
            WorkHoursService.Shift io = inOut.get(d);
            String kind = s != null ? s.dayKind() : kinds.get(d);
            boolean p = prov.containsKey(d);
            days.add(new CalendarDay(d, kind, io == null ? null : io.start(), io == null ? null : io.end(),
                    s != null && !p,
                    s == null ? null : s.workedMinutes(), s == null ? null : s.overtimeMinutes(),
                    s == null ? null : s.nightMinutes(), s == null ? null : holidayMinutes(s),
                    s == null ? null : s.leaveMinutes(), s == null ? null : s.issues(),
                    marks.getOrDefault(d, List.of()), p));
        }
        int leaveDays = (int) days.stream()
                .filter(c -> c.leaves().stream().anyMatch(m -> APPROVED.equals(m.status()))).count();
        Totals totals = new Totals(sum(sums.values(), DailyWorkSummaryRow::workedMinutes),
                sum(sums.values(), DailyWorkSummaryRow::overtimeMinutes),
                sum(sums.values(), DailyWorkSummaryRow::nightMinutes),
                sum(sums.values(), AttendanceStatusService::holidayMinutes), leaveDays, !prov.isEmpty());
        return new MyMonth(month, empId, e.getName(), days, totals);
    }

    // ---------------------------------------------------------------- 팀

    /** 한 부서의 오늘(서울 기준) 상태. deptId 가 없으면 볼 수 있는 부서 중 본인 부서, 없으면 첫 부서. */
    @Transactional(readOnly = true)
    public TeamToday teamToday(AuthUser user, Long deptIdParam) {
        LocalDate today = LocalDate.now(clock);
        Scope scope = scope(user, deptIdParam, today);
        List<Employee> members = members(user.enterCd(), scope.deptId(), today, today);
        Map<Long, LocalDateTime[]> inOut = new HashMap<>();
        Map<Long, String> lastTypes = new HashMap<>();
        for (EmpPunch p : punches(user.enterCd(), ids(members), today, today)) {
            track(inOut, p.empId(), "IN".equals(p.type()), "OUT".equals(p.type()), p.punchedAt());
            lastTypes.put(p.empId(), p.type());
        }
        Map<Long, TeamLeaveView> leaveToday = new HashMap<>();
        if (!members.isEmpty()) {
            for (TeamLeaveView l : leaves.team(user, scope.deptId(), today, today).leaves()) {
                if (APPROVED.equals(l.status()) && l.leaveDates().contains(today)) {
                    leaveToday.putIfAbsent(l.empId(), l);
                }
            }
        }
        Map<Long, DailyWorkSummaryRow> todayRows = new HashMap<>();
        for (List<Long> chunk : chunks(ids(members))) {
            for (DailyWorkSummaryRow r : mapper.findRangeForEmps(user.enterCd(), chunk, today, today)) {
                todayRows.put(r.empId(), r);
            }
        }
        Map<Long, Map<LocalDate, List<ApprovedWorkTypes.Day>>> typesToday =
                members.isEmpty() ? Map.of() : workTypes.ofEmps(user.enterCd(), ids(members), today, today);
        Map<TodayStatus, Integer> counts = new EnumMap<>(TodayStatus.class);
        for (TodayStatus s : TodayStatus.values()) {
            counts.put(s, 0);
        }
        List<EmpToday> rows = new ArrayList<>();
        for (Employee e : members) {
            LocalDateTime[] io = inOut.get(e.getEmpId());
            TeamLeaveView leave = leaveToday.get(e.getEmpId());
            List<ApprovedWorkTypes.Day> types = typesToday.getOrDefault(e.getEmpId(), Map.of())
                    .getOrDefault(today, List.of());
            TodayStatus st;
            if ("IN".equals(lastTypes.get(e.getEmpId())) && io != null && io[0] != null) {
                st = TodayStatus.WORKING;
            } else if ("OUT".equals(lastTypes.get(e.getEmpId())) && io != null && io[1] != null) {
                st = TodayStatus.DONE;
            } else if (leave != null) {
                st = TodayStatus.LEAVE;
            } else if (isWorkday(user.enterCd(), e.getEmpId(), today)) {
                DailyWorkSummaryRow row = todayRows.get(e.getEmpId());
                boolean absentRequest = row != null && hasIssue(row, WorkHoursService.ISSUE_EXCEPTION_ABSENT);
                // 출퇴근 기록 면제 근태 구분(#374, 출장 등)이 승인된 날은 기록이 없어도 미출근이 아니다.
                st = (deemed(user.enterCd(), e.getEmpId(), today, row) && !absentRequest) || recordExempt(types)
                        ? TodayStatus.WORKING : TodayStatus.NOT_IN;
            } else {
                st = TodayStatus.OFF;
            }
            counts.merge(st, 1, Integer::sum);
            rows.add(new EmpToday(e.getEmpId(), e.getEmpNo(), e.getName(), st, io == null ? null : io[0],
                    io == null ? null : io[1], leave == null ? null : leave.leaveTypeName(), typeName(types)));
        }
        return new TeamToday(today, scope.deptId(), scope.deptName(), scope.options(), counts, rows);
    }

    /** 그날 승인된 근태 구분 중 출퇴근 기록 면제 코드가 있는지(#374). */
    static boolean recordExempt(List<ApprovedWorkTypes.Day> types) {
        return types.stream().anyMatch(ApprovedWorkTypes.Day::recordExempt);
    }

    /**
     * 기록 면제 근태 구분(#374)이 그날 퇴근 기록 의무를 없애는지. 집계가 있으면 집계가 판정한 퇴근 누락
     * ({@link WorkHoursService#applyWorkTypes} — 면제 구간이 종업 쪽을 덮을 때만 뺀다)을 그대로 따른다.
     * 집계가 없으면 종업을 덮는 게 확실한 종일·뒤 반일 면제만 면제로 본다(#397 리뷰).
     */
    static boolean exemptOut(List<ApprovedWorkTypes.Day> types, DailyWorkSummaryRow row) {
        if (!recordExempt(types)) {
            return false;
        }
        if (row != null) {
            return !hasIssue(row, WorkHoursService.ISSUE_MISSING_OUT);
        }
        return types.stream().filter(ApprovedWorkTypes.Day::recordExempt)
                .anyMatch(t -> t.unit() == com.glassehr.code.WorkRecognition.Unit.DAY
                        || (t.unit() == com.glassehr.code.WorkRecognition.Unit.HALF_DAY
                                && t.half() == AttendanceTypeRequest.HalfPart.PM));
    }

    /** 그날 승인된 근태 구분 표시 이름(여럿이면 ·로 잇는다). 없으면 null. */
    static String typeName(List<ApprovedWorkTypes.Day> types) {
        return types.isEmpty() ? null
                : String.join("·", types.stream().map(ApprovedWorkTypes.Day::name).distinct().toList());
    }

    /** 한 부서의 월간 표. 그달에 재직한 사원만. */
    @Transactional(readOnly = true)
    public TeamMonth teamMonth(AuthUser user, Long deptIdParam, YearMonth month) {
        LocalDate today = LocalDate.now(clock);
        Scope scope = scope(user, deptIdParam, today);
        LocalDate from = month.atDay(1);
        LocalDate to = month.atEndOfMonth();
        List<Employee> members = members(user.enterCd(), scope.deptId(), from, to);
        List<Long> ids = ids(members);

        Map<Long, Map<LocalDate, DailyWorkSummaryRow>> sums = new HashMap<>();
        for (List<Long> chunk : chunks(ids)) {
            for (DailyWorkSummaryRow r : overrides.effective(user.enterCd(),
                    mapper.findRangeForEmps(user.enterCd(), chunk, from, to))) {
                sums.computeIfAbsent(r.empId(), k -> new HashMap<>()).put(r.workDate(), r);
            }
        }
        Map<Long, List<PunchRecord>> punchMap = new HashMap<>();
        for (EmpPunch p : punches(user.enterCd(), ids, from, to.plusDays(1))) {
            punchMap.computeIfAbsent(p.empId(), k -> new ArrayList<>())
                    .add(new PunchRecord(p.type(), p.punchedAt(), p.workDate()));
        }
        Map<Long, Map<LocalDate, TeamLeaveView>> leaveMap = new HashMap<>();
        if (!members.isEmpty()) {
            for (TeamLeaveView l : leaves.team(user, scope.deptId(), from, to).leaves()) {
                Map<LocalDate, TeamLeaveView> byDate = leaveMap.computeIfAbsent(l.empId(), k -> new HashMap<>());
                for (LocalDate d : l.leaveDates()) {
                    // 같은 날 승인 휴가를 결재 중 휴가보다 앞에 보인다.
                    byDate.merge(d, l, (a, b) -> APPROVED.equals(a.status()) ? a : b);
                }
            }
        }

        Map<Long, Map<LocalDate, List<ApprovedWorkTypes.Day>>> typeMap =
                members.isEmpty() ? Map.of() : workTypes.ofEmps(user.enterCd(), ids, from, to);

        List<EmpMonth> rows = new ArrayList<>();
        // 같은 법인·같은 주의 휴일 달력·기준값은 사원마다 다시 읽지 않는다.
        Map<LocalDate, WorkHoursService.WeekInputs> weekCache = new HashMap<>();
        for (Employee e : members) {
            Map<LocalDate, DailyWorkSummaryRow> es = new HashMap<>(sums.getOrDefault(e.getEmpId(), Map.of()));
            Map<LocalDate, DailyWorkSummaryRow> prov = provisional(user.enterCd(), e.getEmpId(), from, to,
                    es.keySet(), today, weekCache);
            es.putAll(prov);
            Map<LocalDate, WorkHoursService.Shift> eio = shifts(
                    punchMap.getOrDefault(e.getEmpId(), List.of()), from, to);
            Map<LocalDate, TeamLeaveView> el = leaveMap.getOrDefault(e.getEmpId(), Map.of());
            List<TeamDay> days = new ArrayList<>();
            int leaveDays = 0;
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                DailyWorkSummaryRow s = es.get(d);
                WorkHoursService.Shift io = eio.get(d);
                TeamLeaveView l = el.get(d);
                List<ApprovedWorkTypes.Day> types = typeMap.getOrDefault(e.getEmpId(), Map.of())
                        .getOrDefault(d, List.of());
                boolean approved = l != null && APPROVED.equals(l.status());
                if (approved) {
                    leaveDays++;
                }
                // 오늘은 아직 근무 중일 수 있어 퇴근 누락으로 보지 않는다.
                // 간주(#285) 날은 퇴근 기록이 없어도 근무일정대로 인정하므로 누락으로 보지 않는다.
                // 출퇴근 기록 면제 근태 구분(#374)이 종업 쪽을 덮는 날도 누락으로 보지 않는다(exemptOut).
                boolean missingOut = io != null && io.start() != null && io.end() == null && d.isBefore(today)
                        && !exemptOut(types, s) && !deemed(user.enterCd(), e.getEmpId(), d, s);
                days.add(new TeamDay(d, s == null ? null : s.dayKind(), s == null ? null : s.workedMinutes(),
                        s == null ? null : s.overtimeMinutes(), l == null ? null : l.leaveTypeName(),
                        l != null && !approved, io == null ? null : io.start(), io == null ? null : io.end(), missingOut,
                        prov.containsKey(d), typeName(types)));
            }
            rows.add(new EmpMonth(e.getEmpId(), e.getEmpNo(), e.getName(), days,
                    new Totals(sum(es.values(), DailyWorkSummaryRow::workedMinutes),
                            sum(es.values(), DailyWorkSummaryRow::overtimeMinutes),
                            sum(es.values(), DailyWorkSummaryRow::nightMinutes),
                            sum(es.values(), AttendanceStatusService::holidayMinutes), leaveDays,
                            !prov.isEmpty())));
        }
        return new TeamMonth(month, scope.deptId(), scope.deptName(), scope.options(), rows);
    }

    /**
     * 팀 월간 표 CSV(엑셀에서 열리게 UTF-8 BOM). 사원·날짜마다 한 줄. 화면과 같은 범위·같은 휴가 가림을 쓴다.
     * 개인정보 다운로드 로그는 컨트롤러가 대상 사원마다 남긴다.
     */
    @Transactional(readOnly = true)
    public Export exportTeamMonth(AuthUser user, Long deptIdParam, YearMonth month) {
        TeamMonth t = teamMonth(user, deptIdParam, month);
        StringBuilder sb = new StringBuilder("﻿");
        sb.append("사번,성명,일자,근무구분,출근,퇴근,근무(분),연장(분),휴가,퇴근누락\r\n");
        for (EmpMonth e : t.employees()) {
            for (TeamDay d : e.days()) {
                sb.append(EmployeeCsv.cell(e.empNo())).append(',')
                        .append(EmployeeCsv.cell(e.name())).append(',')
                        .append(d.date()).append(',')
                        .append(EmployeeCsv.cell(d.provisional() ? d.dayKind() + "(미확정)" : d.dayKind())).append(',')
                        .append(d.firstIn() == null ? "" : d.firstIn().format(HM)).append(',')
                        .append(d.lastOut() == null ? "" : d.lastOut().format(HM)).append(',')
                        .append(d.workedMinutes() == null ? "" : d.workedMinutes()).append(',')
                        .append(d.overtimeMinutes() == null ? "" : d.overtimeMinutes()).append(',')
                        .append(EmployeeCsv.cell(d.leaveName() == null ? null
                                : d.leavePending() ? d.leaveName() + "(결재 중)" : d.leaveName())).append(',')
                        .append(d.missingOut() ? "Y" : "")
                        .append("\r\n");
            }
        }
        String file = "attendance-" + month + "-" + t.deptId() + ".csv";
        return new Export(file, sb.toString(), t.employees().stream().map(EmpMonth::empId).toList());
    }

    // ---------------------------------------------------------------- 내부

    private record Scope(Long deptId, String deptName, List<DeptOption> options) {
    }

    /**
     * 볼 수 있는 부서: 전체 조회 권한이면 오늘 조직도의 모든 부서, 부서장 범위 권한이면 맡은 부서·하위부서.
     * 고른 부서가 범위 밖이면 403. 볼 부서가 하나도 없으면 403.
     */
    private Scope scope(AuthUser user, Long deptIdParam, LocalDate today) {
        Map<Long, String> names = new LinkedHashMap<>();
        collect(org.tree(user.enterCd(), today).roots(), names);
        List<DeptOption> options = new ArrayList<>();
        boolean all = user.has(Permission.EMP_READ_ALL);
        boolean dept = user.has(Permission.EMP_READ_DEPT);
        for (Map.Entry<Long, String> en : names.entrySet()) {
            if (all || (dept && user.managedDeptIds().contains(en.getKey()))) {
                options.add(new DeptOption(en.getKey(), en.getValue()));
            }
        }
        if (options.isEmpty()) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "근태 현황을 볼 수 있는 부서가 없어요", List.of());
        }
        Long chosen = deptIdParam;
        if (chosen == null) {
            Long own = user.empId() == null ? null
                    : employees.findByEnterCdAndEmpId(user.enterCd(), user.empId())
                            .map(Employee::getCurrentDeptId).orElse(null);
            chosen = options.stream().anyMatch(o -> Objects.equals(o.deptId(), own)) ? own
                    : options.get(0).deptId();
        }
        Long target = chosen;
        DeptOption hit = options.stream().filter(o -> o.deptId() == target).findFirst()
                .orElseThrow(() -> new AttendanceException(HttpStatus.FORBIDDEN,
                        "이 부서의 근태 현황을 볼 권한이 없어요", List.of()));
        return new Scope(hit.deptId(), hit.name(), options);
    }

    private static void collect(List<DeptNode> nodes, Map<Long, String> out) {
        for (DeptNode n : nodes) {
            out.put(n.deptId(), n.name());
            collect(n.children(), out);
        }
    }

    /** 그 부서 현재 소속 중 [from, to]에 재직한 사원(입사일 ≤ to, 퇴직일 ≥ from), 사번 순. */
    private List<Employee> members(String enterCd, long deptId, LocalDate from, LocalDate to) {
        return employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(enterCd, deptId).stream()
                .filter(e -> (e.getHireDate() == null || !e.getHireDate().isAfter(to))
                        && (e.getRetireDate() == null || !e.getRetireDate().isBefore(from)))
                .toList();
    }

    /** 그날 실적 방식이 간주(SCHEDULE)인지. 저장된 집계 행이 있으면 그 값, 없으면 적용 정책. */
    private boolean deemed(String enterCd, long empId, LocalDate d, DailyWorkSummaryRow row) {
        String mode;
        if (row != null) {
            mode = row.recordMode();
        } else {
            AttendanceRecordPolicyService.VersionView v = recordPolicies.versionsByDate(enterCd, empId, d, d).get(d);
            mode = v == null || v.recordMode() == null ? null : v.recordMode().name();
        }
        return AttendanceRecordPolicyService.RecordMode.SCHEDULE.name().equals(mode);
    }

    /**
     * 저장된 집계 행이 없는 [from, min(to, today)]의 간주(SCHEDULE, #285) 날을 근태 집계와 같은 규칙
     * ({@link WorkHoursService#computeWeek}, 저장하지 않음)으로 계산한 미확정 값(#333). 미래 날짜·타각 날은 계산하지 않는다.
     * 주 단위 계산이라 그 날이 속한 주 전체를 계산하고 대상 날만 쓴다. 기준값(legal_rate)이 없는 주는 비워 둔다.
     * weekCache 는 같은 법인 사원끼리 주 입력(휴일 달력·기준값)을 나눠 쓴다.
     */
    private Map<LocalDate, DailyWorkSummaryRow> provisional(String enterCd, long empId, LocalDate from, LocalDate to,
            java.util.Set<LocalDate> saved, LocalDate today, Map<LocalDate, WorkHoursService.WeekInputs> weekCache) {
        LocalDate end = to.isAfter(today) ? today : to;
        if (end.isBefore(from)) {
            return Map.of();
        }
        Map<LocalDate, AttendanceRecordPolicyService.VersionView> modes =
                recordPolicies.versionsByDate(enterCd, empId, from, end);
        java.util.Set<LocalDate> targets = new java.util.HashSet<>();
        // 그 사원의 1주 시작일(#355 법인 설정 주 시작 요일·근무유형 덮어쓰기). 주마다 한 번만 계산한다.
        java.util.Set<LocalDate> mondays = new java.util.TreeSet<>();
        WeekBoundary boundary = null;
        for (LocalDate d = from; !d.isAfter(end); d = d.plusDays(1)) {
            AttendanceRecordPolicyService.VersionView v = modes.get(d);
            if (!saved.contains(d) && v != null
                    && v.recordMode() == AttendanceRecordPolicyService.RecordMode.SCHEDULE) {
                targets.add(d);
                if (boundary == null) {
                    boundary = weekStarts.boundary(enterCd, empId);
                }
                mondays.add(boundary.weekOf(d).start());
            }
        }
        Map<LocalDate, DailyWorkSummaryRow> out = new HashMap<>();
        for (LocalDate monday : mondays) {
            try {
                WorkHoursService.WeekInputs week = weekCache.get(monday);
                if (week == null) {
                    week = workHours.weekInputs(enterCd, monday);
                    weekCache.put(monday, week);
                }
                for (DailyWorkSummaryRow r : workHours.computeWeek(empId, week)) {
                    if (targets.contains(r.workDate())) {
                        out.put(r.workDate(), r);
                    }
                }
            } catch (com.glassehr.legalrate.LegalRateException ex) {
                // 기준값이 없으면 집계도 못 하므로(409) 미확정 값도 보이지 않는다. 화면의 다른 값은 그대로 보인다.
            }
        }
        return out;
    }

    private static boolean hasIssue(DailyWorkSummaryRow row, String issue) {
        return row.issues() != null && List.of(row.issues().split(",")).contains(issue);
    }

    private boolean isWorkday(String enterCd, long empId, LocalDate d) {
        return workHours.scheduledDays(enterCd, empId, d, d).stream()
                .anyMatch(s -> s.kind() == WorkHoursCalculator.DayKind.WORKDAY);
    }

    private List<EmpPunch> punches(String enterCd, List<Long> ids, LocalDate from, LocalDate to) {
        List<EmpPunch> out = new ArrayList<>();
        for (List<Long> chunk : chunks(ids)) {
            out.addAll(mapper.findPunchesForEmps(enterCd, chunk, from, to));
        }
        return out;
    }

    private static List<Long> ids(List<Employee> members) {
        return members.stream().map(Employee::getEmpId).toList();
    }

    private static List<List<Long>> chunks(List<Long> ids) {
        List<List<Long>> out = new ArrayList<>();
        for (int i = 0; i < ids.size(); i += IN_CHUNK) {
            out.add(ids.subList(i, Math.min(ids.size(), i + IN_CHUNK)));
        }
        return out;
    }

    /** 첫 출근·마지막 퇴근을 모은다. 기록은 시각 순으로 들어온다. */
    private static <K> void track(Map<K, LocalDateTime[]> out, K key, boolean in, boolean outPunch,
            LocalDateTime at) {
        LocalDateTime[] io = out.computeIfAbsent(key, k -> new LocalDateTime[2]);
        if (in && io[0] == null) {
            io[0] = at;
        }
        if (outPunch) {
            io[1] = at;
        }
    }

    private static int sum(java.util.Collection<DailyWorkSummaryRow> rows,
            java.util.function.Function<DailyWorkSummaryRow, Integer> f) {
        int total = 0;
        for (DailyWorkSummaryRow r : rows) {
            Integer v = f.apply(r);
            if (v != null) {
                total += v;
            }
        }
        return total;
    }

    private static int holidayMinutes(DailyWorkSummaryRow row) {
        return value(row.holidayMinutes()) + value(row.holidayExcessMinutes());
    }

    private static int value(Integer minutes) {
        return minutes == null ? 0 : minutes;
    }

    /** 집계와 같은 규칙으로 자정을 넘긴 퇴근을 출근한 근무일에 연결한다. */
    private static Map<LocalDate, WorkHoursService.Shift> shifts(List<PunchRecord> punches, LocalDate from,
            LocalDate to) {
        Map<LocalDate, WorkHoursService.Shift> out = new HashMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            WorkHoursService.Shift shift = WorkHoursService.pairShift(punches, d);
            if (shift.start() != null) {
                out.put(d, shift);
            }
        }
        return out;
    }
}
