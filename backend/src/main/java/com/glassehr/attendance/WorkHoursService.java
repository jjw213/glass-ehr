package com.glassehr.attendance;

import com.glassehr.attendance.DailyWorkSummaryMapper.CorrectedShift;
import com.glassehr.attendance.DailyWorkSummaryMapper.PunchRecord;
import com.glassehr.attendance.WorkHoursCalculator.DayInput;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.attendance.WorkHoursCalculator.DayResult;
import com.glassehr.attendance.WorkHoursCalculator.Interval;
import com.glassehr.attendance.WorkHoursCalculator.Leave;
import com.glassehr.code.WorkRecognition;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 일별 근로시간 집계 저장·재계산(#29). 원자료(출퇴근 기록·근무유형 배정·휴일 달력·승인된 휴가)를 모아
 * {@link WorkHoursCalculator}로 계산하고 attendance_daily_summary(V023)에 다시 쓴다. 설계: docs/work-hours-design.md
 *
 * <p>1주 연장(근로기준법 제50조 제1항)이 주 전체에 걸리므로, 요청 기간을 그 사원의 1주 경계({@link WeekStartService},
 * 법인 설정 주 시작 요일 #355)로 넓혀 계산·저장한다.
 *
 * <p>일별 근무 실적(#285): 날마다 그날 적용되는 근태 실적 기준 정책({@link AttendanceRecordPolicyService#versionsByDate})
 * 으로 실근로 구간을 만든다. 간주(SCHEDULE)는 근무일정 + 승인된 연장·휴일근로 신청, 타각(PUNCH)은 출퇴근 기록 + 정책의
 * 미타각 처리·지각·조퇴 표시. 정책이 없는 날은 #285 이전과 같다. 쓴 방식은 행의 recordMode 에 남긴다.
 */
@Service
public class WorkHoursService {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 한 번에 재계산할 수 있는 최대 일수(운영 보호용, 법정 수치 아님). */
    static final int MAX_RANGE_DAYS = 93;

    static final String ISSUE_NO_WORK_PATTERN = "NO_WORK_PATTERN";
    static final String ISSUE_MISSING_OUT = "MISSING_OUT";
    /** 연장·휴일근로 실적이 있는데 그날 승인된 사전 신청(#30)이 없음. 관리자 확인 대상(계산값은 그대로). */
    static final String ISSUE_OVERTIME_NOT_APPROVED = "OVERTIME_NOT_APPROVED";

    private final DailyWorkSummaryMapper mapper;
    private final EmpWorkPatternRepository assignments;
    private final WorkPatternRepository patterns;
    private final HolidayService holidays;
    private final ApprovedLeaveProvider leaves;
    private final ApprovedOvertimeProvider overtimes;
    private final WorkHoursLegalRules legalRules;
    private final EmployeeRepository employees;
    private final WorkPolicyService policies;
    /** 타각 정책·미타각 '출근 간주'(#285): 출근 기록 없는 소정근로일을 근무일정대로 일한 것으로 채움. */
    static final String ISSUE_MISSING_PUNCH_DEEMED = "MISSING_PUNCH_DEEMED";
    /** 타각 정책·미타각 '확인 필요'(#285): 출근 기록 없는 소정근로일. 결근으로 세지 않고 확인 목록에 올린다. */
    static final String ISSUE_MISSING_PUNCH_REVIEW = "MISSING_PUNCH_REVIEW";
    /** 타각 정책 지각 자동 판정(#285): 첫 출근이 그날 시업(반차면 반차 뒤 시업) + 허용 분보다 늦음. */
    static final String ISSUE_LATE = "LATE";
    /** 타각 정책 조퇴 자동 판정(#285): 마지막 퇴근이 그날 종업(반차면 반차 앞 종업) − 허용 분보다 이름. */
    static final String ISSUE_EARLY_LEAVE = "EARLY_LEAVE";

    private final WorkPeriodGuard periods;
    private final AttendanceRecordPolicyService recordPolicies;
    private final AttendanceExceptionRequestRepository exceptions;
    private final WorkSummaryOverrideService overrides;
    private final ApprovedWorkTypes workTypes;
    private final WeekStartService weekStarts;
    private final Clock clock;

    /**
     * 승인된 근태 구분(#374) 중 근무 인정 방식이 '간주'(근무일정대로)인 구분이 그날에 있음. 일별 판정이 출근 기록이 없어도
     * 출근으로 본다.
     */
    static final String ISSUE_WORK_TYPE_SCHEDULE = "WORK_TYPE_SCHEDULE";
    /** 출퇴근 기록 면제 근태 구분(#374)이 승인된 날 빼는 기록 누락·지각·조퇴 표시. */
    static final Set<String> RECORD_ISSUES = Set.of(ISSUE_MISSING_OUT, WorkPolicyRules.ISSUE_OUT_SET_TO_SCHEDULE,
            WorkPolicyRules.ISSUE_OUT_CONFIRM_REQUESTED, ISSUE_MISSING_PUNCH_DEEMED, ISSUE_MISSING_PUNCH_REVIEW,
            ISSUE_LATE, ISSUE_EARLY_LEAVE);
    /** 기록 면제 근태 구분(#374)이 종업 쪽만 덮을 때 빼는 퇴근 기록 누락 표시. */
    static final Set<String> OUT_RECORD_ISSUES = Set.of(ISSUE_MISSING_OUT, WorkPolicyRules.ISSUE_OUT_SET_TO_SCHEDULE,
            WorkPolicyRules.ISSUE_OUT_CONFIRM_REQUESTED);

    /** 간주 실적의 승인된 결근 신청(#285): 그날 근무일정 구간을 빼고 일별 판정이 결근으로 본다. */
    static final String ISSUE_EXCEPTION_ABSENT = "EXCEPTION_ABSENT";
    /** 간주 실적의 승인된 외출 신청(#286): 외출 시각 구간을 근무일정 구간에서 뺐음. */
    static final String ISSUE_OUTING = "OUTING";

    private ModuleWindow window;

    /** 근태를 쓰지 않은 날(#430) 판정. 주입 전(단위 테스트)에는 모든 날을 집계한다. */
    @Autowired(required = false)
    void setModuleWindow(ModuleWindow window) {
        this.window = window;
    }

    @Autowired
    public WorkHoursService(DailyWorkSummaryMapper mapper, EmpWorkPatternRepository assignments,
            WorkPatternRepository patterns, HolidayService holidays, ApprovedLeaveProvider leaves,
            ApprovedOvertimeProvider overtimes, WorkHoursLegalRules legalRules, EmployeeRepository employees,
            WorkPolicyService policies, WorkPeriodGuard periods, AttendanceRecordPolicyService recordPolicies,
            AttendanceExceptionRequestRepository exceptions, WorkSummaryOverrideService overrides,
            ApprovedWorkTypes workTypes, WeekStartService weekStarts) {
        this(mapper, assignments, patterns, holidays, leaves, overtimes, legalRules, employees, policies, periods,
                recordPolicies, exceptions, overrides, workTypes, weekStarts, Clock.system(SEOUL));
    }

    WorkHoursService(DailyWorkSummaryMapper mapper, EmpWorkPatternRepository assignments,
            WorkPatternRepository patterns, HolidayService holidays, ApprovedLeaveProvider leaves,
            ApprovedOvertimeProvider overtimes, WorkHoursLegalRules legalRules, EmployeeRepository employees,
            WorkPolicyService policies, WorkPeriodGuard periods, AttendanceRecordPolicyService recordPolicies,
            AttendanceExceptionRequestRepository exceptions, WorkSummaryOverrideService overrides,
            ApprovedWorkTypes workTypes, WeekStartService weekStarts, Clock clock) {
        this.workTypes = workTypes;
        this.weekStarts = weekStarts;
        this.recordPolicies = recordPolicies;
        this.exceptions = exceptions;
        this.periods = periods;
        this.policies = policies;
        this.mapper = mapper;
        this.assignments = assignments;
        this.patterns = patterns;
        this.holidays = holidays;
        this.leaves = leaves;
        this.overtimes = overtimes;
        this.legalRules = legalRules;
        this.employees = employees;
        this.overrides = overrides;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<DailyWorkSummaryRow> find(String enterCd, long empId, LocalDate from, LocalDate to) {
        checkRange(from, to);
        requireEmployee(enterCd, empId);
        return overrides.effective(enterCd, mapper.findRange(enterCd, empId, from, to));
    }

    /** 세션 현재 법인 사원만. 다른 법인 사원은 존재 여부를 드러내지 않고 404(#125·#126). */
    private void requireEmployee(String enterCd, long empId) {
        if (employees.findByEnterCdAndEmpId(enterCd, empId).isEmpty()) {
            throw AttendanceException.notFound("사원이 없어요: " + empId);
        }
    }

    /**
     * [from, to]를 그 사원의 1주 단위(#355 주 시작 요일)로 넓혀 다시 계산하고 그 기간 행을 지운 뒤 새로 넣는다. 넓힌 기간의 결과를 돌려준다.
     * 기준값이 없으면 LegalRateException(409) — 아무 행도 바꾸지 않는다.
     */
    @Transactional
    public List<DailyWorkSummaryRow> recalculate(String enterCd, long empId, LocalDate from, LocalDate to,
            String actor) {
        checkRange(from, to);
        // 휴일 달력·근무유형·출퇴근 기록·집계 행도 그 법인 것만 쓴다.
        requireEmployee(enterCd, empId);
        // 근태 월 마감(docs/common-parts-design.md 5.2): 요청한 날이 마감된 월에 있으면 409.
        for (YearMonth m = YearMonth.from(from); !m.isAfter(YearMonth.from(to)); m = m.plusMonths(1)) {
            periods.requireOpen(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m);
        }
        List<WeekBoundary.WeekRange> weeks = weekStarts.weeksCovering(enterCd, empId, from, to);
        // 7일 미만 주(#355 전환 주)는 근로기준법 제50조 제1항 1주 기준시간 적용 기준이 미확인이라 저장하지 않는다(409).
        for (WeekBoundary.WeekRange w : weeks) {
            if (w.isShort()) {
                throw AttendanceException.conflict(WeekBoundary.shortWeekMessage(w));
            }
        }
        LocalDate weekStart = weeks.get(0).start();
        LocalDate weekEnd = weeks.get(weeks.size() - 1).end();
        Set<LocalDate> holidayDates = holidays.holidayDates(enterCd, weekStart, weekEnd.plusDays(2));
        Map<LocalDate, WorkHoursLegalRules.Applied> appliedByDate = new HashMap<>();
        List<DailyWorkSummaryRow> rows = compute(enterCd, empId, weeks, holidayDates, appliedByDate, actor);
        // 주 단위로 넓힌 날 중 마감된 월(앞뒤 월)의 행은 그대로 두고 열린 월의 행만 바꾼다.
        Set<YearMonth> locked = new HashSet<>();
        for (YearMonth m = YearMonth.from(weekStart); !m.isAfter(YearMonth.from(weekEnd)); m = m.plusMonths(1)) {
            if (periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m)) {
                locked.add(m);
            }
        }
        if (locked.isEmpty()) {
            mapper.deleteRange(enterCd, empId, weekStart, weekEnd);
        } else {
            for (YearMonth m = YearMonth.from(weekStart); !m.isAfter(YearMonth.from(weekEnd)); m = m.plusMonths(1)) {
                if (!locked.contains(m)) {
                    LocalDate s = m.atDay(1).isBefore(weekStart) ? weekStart : m.atDay(1);
                    LocalDate e = m.atEndOfMonth().isAfter(weekEnd) ? weekEnd : m.atEndOfMonth();
                    mapper.deleteRange(enterCd, empId, s, e);
                }
            }
            rows = rows.stream().filter(r -> !locked.contains(YearMonth.from(r.workDate()))).toList();
        }
        // 근태를 쓰지 않은 날(#430: 종료일 뒤·재구독 전 빈 기간)은 집계 행을 만들지 않는다 — 출퇴근 기록이 없다고 결근으로
        // 만들지 않는다. 그 날의 옛 행은 위에서 지운 그대로 둔다(그 날은 calculateWeeks 에서 근로 없는 날로 계산했다).
        if (window != null) {
            Predicate<LocalDate> off = window.offDays(enterCd, TenantModules.ATTENDANCE);
            rows = rows.stream().filter(r -> !off.test(r.workDate())).toList();
        }
        for (DailyWorkSummaryRow row : rows) {
            mapper.insert(enterCd, row);
        }
        return rows;
    }

    /**
     * 같은 법인 여러 사원의 같은 주 계산에 함께 쓰는 자료(휴일 달력·legal_rate 기준값). {@link #weekInputs}로 만든다.
     * 휴일 달력은 법인마다 다르므로 enterCd 법인 사원에게만 쓴다(#125).
     */
    public record WeekInputs(String enterCd, LocalDate date, LocalDate weekStart, LocalDate weekEnd,
            Set<LocalDate> holidayDates, Map<LocalDate, WorkHoursLegalRules.Applied> appliedByDate) {
        /** 기준일 = 법인 주 시작일인 묶음(테스트·단순 호출용). */
        public WeekInputs(String enterCd, LocalDate weekStart, Set<LocalDate> holidayDates,
                Map<LocalDate, WorkHoursLegalRules.Applied> appliedByDate) {
            this(enterCd, weekStart, weekStart, weekStart.plusDays(6), holidayDates, appliedByDate);
        }
    }

    /**
     * {@code date}가 속한 주의 enterCd 법인 공유 자료를 한 번 읽는다. weekStart·weekEnd 는 법인 기준 1주(#355)이고,
     * 근무유형으로 시작 요일을 덮어쓴 사원도 계산할 수 있게 휴일 달력은 date 앞뒤 7일(+다음 날 2일)을 읽는다. 기준값이 없으면 LegalRateException(409).
     * 읽기 전용이라 그 예외로 호출한 쪽 트랜잭션을 롤백 전용으로 만들지 않는다(근태 현황이 잡아서 비워 둔다, #333).
     */
    @Transactional(readOnly = true, noRollbackFor = com.glassehr.legalrate.LegalRateException.class)
    public WeekInputs weekInputs(String enterCd, LocalDate date) {
        WeekBoundary.WeekRange week = weekStarts.weekOf(enterCd, date);
        Map<LocalDate, WorkHoursLegalRules.Applied> applied = new HashMap<>();
        for (LocalDate d = week.start(); !d.isAfter(week.end()); d = d.plusDays(1)) {
            applied.put(d, legalRules.asOf(d));
        }
        return new WeekInputs(enterCd, date, week.start(), week.end(),
                holidays.holidayDates(enterCd, date.minusDays(6), date.plusDays(8)), Map.copyOf(applied));
    }

    /**
     * 한 사원의 한 주를 저장하지 않고 계산한다(#31 주 52시간 모니터링 — 아직 재계산하지 않은 오늘까지의 기록도 반영).
     * 계산 규칙은 {@link #recalculate}와 같다. 사원은 week.enterCd() 법인 사원이어야 한다(호출하는 쪽이 확인).
     * 근태 현황의 미확정 값(#333)에도 쓴다.
     */
    @Transactional(readOnly = true, noRollbackFor = com.glassehr.legalrate.LegalRateException.class)
    public List<DailyWorkSummaryRow> computeWeek(long empId, WeekInputs week) {
        // week.date()가 속한 그 사원의 1주(근무유형 덮어쓰기 포함, #355).
        WeekBoundary.WeekRange range = weekStarts.weekOf(week.enterCd(), empId, week.date());
        return compute(week.enterCd(), empId, List.of(range), week.holidayDates(),
                new HashMap<>(week.appliedByDate()), PREVIEW_ACTOR);
    }

    /** 저장하지 않는 계산 결과의 calculatedBy 값. */
    static final String PREVIEW_ACTOR = "PREVIEW";

    private List<DailyWorkSummaryRow> compute(String enterCd, long empId, List<WeekBoundary.WeekRange> weeks,
            Set<LocalDate> holidayDates, Map<LocalDate, WorkHoursLegalRules.Applied> appliedByDate, String actor) {
        LocalDate weekStart = weeks.get(0).start();
        LocalDate weekEnd = weeks.get(weeks.size() - 1).end();
        Set<LocalDate> approvedOvertime = new HashSet<>(overtimes.approvedDates(enterCd, empId, weekStart, weekEnd));
        // 외부 근태 가져오기(#357): 법인 설정이 '가져온 날은 연장 미승인 표시 안 함'이면 가져올 때 표시해 둔다.
        for (DailyWorkSummaryMapper.ImportDay d : mapper.findImportDays(enterCd, empId, weekStart, weekEnd)) {
            if ("Y".equals(d.overtimeApprovedYn())) {
                approvedOvertime.add(d.workDate());
            }
        }
        LocalDateTime now = LocalDateTime.now(clock.withZone(SEOUL)).truncatedTo(ChronoUnit.MICROS);
        List<DailyWorkSummaryRow> rows = new ArrayList<>();
        for (WeekCalc week : calculateWeeks(enterCd, empId, weeks, holidayDates, appliedByDate)) {
            List<Meta> metas = week.metas();
            List<DayResult> results = week.raw();
            int otWeek = 0;
            int nightWeek = 0;
            int holWeek = 0;
            for (int i = 0; i < results.size(); i++) {
                Meta meta = metas.get(i);
                WorkPolicyRules.Policy policy = meta.policy();
                // 인정 단위·올림/내림·법내 초과 구분. 휴일 기준시간(근로기준법 제56조 제2항)은 legal_rate 적용값.
                DayResult r = WorkPolicyRules.recognizeDay(results.get(i), policy,
                        meta.applied().rules().holidayThresholdMinutes());
                int hol = r.holidayMinutes() + r.holidayExcessMinutes();
                otWeek += r.overtimeMinutes();
                nightWeek += r.nightMinutes();
                holWeek += hol;
                // 허용 방식 위반은 표시만 한다. 실제로 일한 시간은 줄이지 않는다(근로기준법 제43조).
                addIfPresent(meta.issues(), WorkPolicyRules.allowanceIssue("OVERTIME", policy.overtime(),
                        r.overtimeMinutes(), otWeek));
                addIfPresent(meta.issues(), WorkPolicyRules.allowanceIssue("NIGHT", policy.night(),
                        r.nightMinutes(), nightWeek));
                addIfPresent(meta.issues(), WorkPolicyRules.allowanceIssue("HOLIDAY", policy.holiday(), hol, holWeek));
                if (r.overtimeMinutes() + r.holidayMinutes() + r.holidayExcessMinutes() > 0
                        && !approvedOvertime.contains(r.workDate())) {
                    metas.get(i).issues().add(ISSUE_OVERTIME_NOT_APPROVED);
                }
                rows.add(toRow(empId, r, metas.get(i), actor, now));
            }
        }
        return rows;
    }

    /** 한 주의 계산 입력·메타와 인정 정책을 적용하기 전 분류(WorkHoursCalculator 결과). */
    private record WeekCalc(List<DayInput> inputs, List<Meta> metas, List<DayResult> raw) {
    }

    /** 주({@code weeks}, 날짜순·연속)마다 출퇴근 짝짓기·승인 정정·근무 정책·근무유형 휴게로 입력을 만들어 분류한다(저장 안 함). */
    private List<WeekCalc> calculateWeeks(String enterCd, long empId, List<WeekBoundary.WeekRange> weeks,
            Set<LocalDate> holidayDates, Map<LocalDate, WorkHoursLegalRules.Applied> appliedByDate) {
        LocalDate weekStart = weeks.get(0).start();
        LocalDate weekEnd = weeks.get(weeks.size() - 1).end();
        Employee employee = employees.findByEnterCdAndEmpId(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + empId));
        // 다음 근무일 첫 출근까지 봐야 마지막 날 야간 근무의 퇴근을 찾는다.
        List<PunchRecord> punchList = mapper.findPunches(enterCd, empId, weekStart, weekEnd.plusDays(2));
        Map<LocalDate, CorrectedShift> corrected = correctedShifts(enterCd, empId, weekStart, weekEnd.plusDays(2));
        List<EmpWorkPattern> assignList = assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(enterCd, empId);
        Map<Long, WorkPattern> patternById = new HashMap<>();
        for (EmpWorkPattern a : assignList) {
            patternById.computeIfAbsent(a.getPatternId(), id -> patterns.findByEnterCdAndPatternId(enterCd, id).orElseThrow(
                    () -> new IllegalStateException("배정된 근무유형이 없어요: " + id)));
        }
        Map<LocalDate, Leave> leaveByDate = leaves.approvedLeaves(enterCd, empId, weekStart, weekEnd);
        // 근무 정책(#159): 근무유형 재정의 → 법인 기본 → 시스템 기본(정책 도입 전과 같은 결과).
        WorkPolicyService.Resolved resolved = policies.resolved(enterCd);
        // 근태 실적 기준(#284·#285): 날짜마다 그날 적용 정책의 실적 방식. 없는 날은 #285 이전과 같은 타각 판정.
        Map<LocalDate, AttendanceRecordPolicyService.VersionView> recordPolicyByDate =
                recordPolicies.versionsByDate(enterCd, empId, weekStart, weekEnd);
        Map<LocalDate, List<ApprovedOvertimeProvider.ApprovedWork>> approvedWork = new HashMap<>();
        for (ApprovedOvertimeProvider.ApprovedWork w : overtimes.approvedWork(enterCd, empId, weekStart, weekEnd)) {
            approvedWork.computeIfAbsent(w.workDate(), k -> new ArrayList<>()).add(w);
        }
        Map<LocalDate, List<AttendanceExceptionRequest>> approvedExceptions = new HashMap<>();
        for (AttendanceExceptionRequest x : exceptions.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusIn(enterCd,
                empId, weekStart, weekEnd, List.of(AttendanceExceptionRequest.Status.APPROVED))) {
            approvedExceptions.computeIfAbsent(x.getWorkDate(), k -> new ArrayList<>()).add(x);
        }
        // 외부 근태 가져오기(#357): 가져온 날의 간주·휴게, 근태 구분 사용 기록(출장·교육 등)의 근무 인정 방식.
        Map<LocalDate, DailyWorkSummaryMapper.ImportDay> importDays = new HashMap<>();
        for (DailyWorkSummaryMapper.ImportDay x : mapper.findImportDays(enterCd, empId, weekStart, weekEnd)) {
            importDays.put(x.workDate(), x);
        }
        Map<LocalDate, List<DailyWorkSummaryMapper.TypeUse>> typeUses = new HashMap<>();
        for (DailyWorkSummaryMapper.TypeUse x : mapper.findTypeUses(enterCd, empId, weekStart, weekEnd)) {
            typeUses.computeIfAbsent(x.workDate(), k -> new ArrayList<>()).add(x);
        }
        // 승인된 근태 구분(#374): 출장·외근·재택·교육 등. 코드 속성의 근무 인정 방식대로 그날 구간을 바꾼다.
        Map<LocalDate, List<ApprovedWorkTypes.Day>> typesByDate = workTypes.of(enterCd, empId, weekStart, weekEnd);

        // 근태를 쓰지 않은 날(#430: 종료일 뒤·재구독 전 빈 기간)은 근로가 없는 날로 계산한다. 근무일정의 간주 근무가
        // 주간 누계(1주 기준시간)에 들어가 남은 날의 연장근로가 잘못 분류되지 않도록 계산 입력에서부터 뺀다.
        Predicate<LocalDate> moduleOff = window == null ? x -> false : window.offDays(enterCd, TenantModules.ATTENDANCE);
        List<WeekCalc> out = new ArrayList<>();
        // 날짜별 계산기는 각 행 안에서만 구간을 합치므로, 전날부터 이어진 근로와 다음 날 근무가 겹치면
        // 같은 시각이 두 번 집계된다. 먼저 귀속된 날의 구간을 유지하고 뒤 날짜의 중복 구간을 제거한다.
        List<Interval> claimedWork = new ArrayList<>();
        for (WeekBoundary.WeekRange weekRange : weeks) {
            List<DayInput> inputs = new ArrayList<>(7);
            List<Meta> metas = new ArrayList<>(7);
            for (LocalDate day = weekRange.start(); !day.isAfter(weekRange.end()); day = day.plusDays(1)) {
                final LocalDate d = day;
                Optional<WorkPattern> pattern = patternOn(assignList, patternById, d);
                Set<String> issues = new LinkedHashSet<>();
                if (pattern.isEmpty()) {
                    issues.add(ISSUE_NO_WORK_PATTERN);
                }
                DayKind kind = dayKind(pattern, holidayDates, d);
                boolean scheduledDay = kind == DayKind.WORKDAY && pattern.isPresent();
                int contract = scheduledDay ? pattern.get().getDailyContractMinutes() : 0;
                WorkPolicyRules.Policy policy = resolved.forPattern(pattern.map(WorkPattern::getPatternId).orElse(null));
                Shift shift = pairShift(punchList, corrected, d);
                List<Interval> breaks = new ArrayList<>(pattern.map(p -> scheduledBreaks(p.spec(), d)).orElse(List.of()));
                DailyWorkSummaryMapper.ImportDay imported = importDays.get(d);
                if (imported != null && imported.breakStartAt() != null) {
                    // 가져온 행에 휴게 시작·끝이 있으면 근무유형 휴게 대신 쓴다.
                    breaks = new ArrayList<>(List.of(new Interval(imported.breakStartAt(), imported.breakEndAt())));
                }
                List<DailyWorkSummaryMapper.TypeUse> uses = typeUses.getOrDefault(d, List.of());
                Leave leave = leaveByDate.get(d);
                // 소정근로일에 근무일정대로 일한 구간(승인된 반차 부분을 뺌). 종일 휴가면 null.
                Interval deemed = scheduledDay ? deemedWork(pattern.get().spec(), d, breaks, leave) : null;
                AttendanceRecordPolicyService.VersionView recordPolicy = recordPolicyByDate.get(d);
                List<Interval> work = new ArrayList<>();
                // 간주 실적에서 승인된 근태 예외(결근·지각·조퇴·외출)로 뺀 근무일정 구간과 그 표시. 근태 구분을 반영한 뒤
                // 다시 빼고 남긴다(#397 리뷰).
                List<Interval> exceptionCuts = new ArrayList<>();
                Set<String> exceptionIssues = new LinkedHashSet<>();
                boolean moduleOffDay = moduleOff.test(d);
                boolean employed = !moduleOffDay && !d.isBefore(employee.getHireDate())
                        && (employee.getRetireDate() == null || !d.isAfter(employee.getRetireDate()));
                // 가져온 간주 날(#357)은 그 날만 간주로 계산한다. 가져온 근태 구분은 아래에서 신청 구분과 같이
                // 코드의 근무 인정 방식(간주·기록대로·근무 아님)으로 반영한다.
                boolean scheduleDay = imported != null && "Y".equals(imported.deemedYn());
                if (scheduleDay || (recordPolicy != null
                        && recordPolicy.recordMode() == AttendanceRecordPolicyService.RecordMode.SCHEDULE)) {
                    // 간주(#285): 출퇴근 기록과 관계없이 근무일정의 소정근로시간대로 일한 것으로 본다. 휴일·휴무일·
                    // 종일 휴가는 근무일정 구간이 없다. 승인된 근태 예외 신청(결근·지각·조퇴)으로 근무일정 구간을 빼고,
                    // 승인된 연장·휴일근로 신청(#30)의 시각 구간을 실근로로 더한다.
                    if (employed && deemed != null) {
                        List<Interval> kept = applyExceptions(deemed, approvedExceptions.getOrDefault(d, List.of()),
                                exceptionIssues);
                        exceptionCuts.addAll(excludeClaimedWork(List.of(deemed), kept));
                        issues.addAll(exceptionIssues);
                        work.addAll(kept);
                    }
                    for (ApprovedOvertimeProvider.ApprovedWork w : employed
                            ? approvedWork.getOrDefault(d, List.of()) : List.<ApprovedOvertimeProvider.ApprovedWork>of()) {
                        if (w.endAt().isAfter(w.startAt())) {
                            work.add(new Interval(w.startAt(), w.endAt()));
                            breaks.addAll(requestBreaks(w, breaks));
                        }
                    }
                } else {
                    // 타각: 정시 인정·이른 출근·퇴근 누락·계획 기준을 정책으로 적용한 집계 구간. 행의 출퇴근 시각은 원래 기록 그대로.
                    WorkPolicyRules.Recorded rec = recorded(policy, shift, pattern, scheduledDay, d);
                    issues.addAll(rec.issues());
                    if (rec.end() != null) {
                        work.add(new Interval(rec.start(), rec.end()));
                    }
                    if (recordPolicy != null && deemed != null && employed) {
                        punchPolicy(recordPolicy, shift, deemed, work, issues);
                    }
                }
                List<ApprovedWorkTypes.Day> types = employed && deemed != null
                        ? typesByDate.getOrDefault(d, List.of()) : List.of();
                List<DailyWorkSummaryMapper.TypeUse> importedTypes = employed && deemed != null ? uses : List.of();
                if (!types.isEmpty() || !importedTypes.isEmpty()) {
                    List<TypeCover> covers = new ArrayList<>();
                    // 가져온 근태 구분(#357): 덮는 구간은 근무일정의 그 부분(종일·반일·시업부터 시간)이고 휴게 제외
                    // 소정근로 분을 넘지 않으므로 간주여도 그대로 인정한다(근로기준법 제58조 제1항).
                    for (DailyWorkSummaryMapper.TypeUse u : importedTypes) {
                        Interval c = importedCovered(pattern.get(), d, breaks, u);
                        if (c != null && u.workRecognition() != null) {
                            covers.add(new TypeCover(c, c, WorkRecognition.valueOf(u.workRecognition()),
                                    "Y".equals(u.recordExemptYn())));
                        }
                    }
                    for (ApprovedWorkTypes.Day t : types) {
                        Interval c = typeCovered(t, pattern.get().spec(), d, breaks, contract);
                        if (c != null && t.recognition() != null) {
                            // 근로기준법 제58조 제1항: 간주는 소정근로시간까지만 — 시간 단위 신청 구간이 길어도
                            // 휴게 제외 소정근로 분(contract)을 넘겨 인정하지 않는다(WorkRecognition#recognizedMinutes 와 같다).
                            Interval credited = t.recognition() == WorkRecognition.SCHEDULE
                                    && t.unit() == WorkRecognition.Unit.HOUR ? capWork(c, breaks, contract) : c;
                            covers.add(new TypeCover(c, credited, t.recognition(), t.recordExempt()));
                        }
                    }
                    boolean punchMode = recordPolicy != null
                            && recordPolicy.recordMode() != AttendanceRecordPolicyService.RecordMode.SCHEDULE;
                    work = applyWorkTypes(work, covers, shift, deemed, issues, punchMode ? recordPolicy : null);
                    // 승인된 외출·지각·조퇴·결근 차감은 근태 구분이 덮는 구간에서도 유지한다 — 간주 구분이 근무일정을
                    // 다시 채워 외출 구간을 근로로 되돌리지 않게 한다(#397 리뷰).
                    if (!exceptionCuts.isEmpty()) {
                        work = excludeClaimedWork(work, exceptionCuts);
                    }
                    issues.addAll(exceptionIssues);
                }
                if (moduleOffDay) {
                    work = new ArrayList<>();
                }
                work = excludeClaimedWork(work, claimedWork);
                claimedWork.addAll(actualWork(work, breaks));
                WorkHoursLegalRules.Applied applied = appliedByDate.computeIfAbsent(d, legalRules::asOf);
                inputs.add(new DayInput(d, kind, contract, work, breaks, leave, applied.rules()));
                metas.add(new Meta(pattern.map(WorkPattern::getPatternId).orElse(null), shift, issues, applied,
                        policy, recordPolicy == null ? null : recordPolicy.recordMode().name()));
            }
            out.add(new WeekCalc(inputs, metas, WorkHoursCalculator.calculateWeek(inputs)));
        }
        return out;
    }

    /**
     * 그날 실제로 일한 구간(근로 구간 − 휴게). 다음 날짜에서 빼는 "선점 구간"은 이것만 쓴다 — 앞 날짜의 휴게 시각까지
     * 선점하면 근무유형이 야간조→주간조로 바뀌어 일정이 겹칠 때 다음 날 실제 근로가 사라진다(#285 리뷰).
     */
    static List<Interval> actualWork(List<Interval> work, List<Interval> breaks) {
        return excludeClaimedWork(work, breaks);
    }

    /** 앞 날짜에 이미 귀속된 절대 시각 구간을 현재 날짜의 근로 구간에서 뺀다. */
    static List<Interval> excludeClaimedWork(List<Interval> work, List<Interval> claimed) {
        List<Interval> out = new ArrayList<>();
        for (Interval source : work) {
            List<Interval> remains = new ArrayList<>(List.of(source));
            for (Interval used : claimed) {
                List<Interval> next = new ArrayList<>();
                for (Interval r : remains) {
                    if (!used.end().isAfter(r.start()) || !used.start().isBefore(r.end())) {
                        next.add(r);
                        continue;
                    }
                    if (used.start().isAfter(r.start())) {
                        next.add(new Interval(r.start(), used.start().isBefore(r.end()) ? used.start() : r.end()));
                    }
                    if (used.end().isBefore(r.end())) {
                        next.add(new Interval(used.end().isAfter(r.start()) ? used.end() : r.start(), r.end()));
                    }
                }
                remains = next;
            }
            out.addAll(remains);
        }
        return out;
    }

    /**
     * 승인된 연장·휴일근로 신청의 휴게 분을 둘 구간. 신청의 휴게 분은 신청 구간 전체의 휴게라서(#30 예정분 = 구간 − 휴게),
     * 신청 구간 안에 이미 있는 휴게(근무유형 휴게·앞선 신청의 휴게)를 먼저 그 분으로 치고, 모자란 분만 신청 구간 앞쪽의
     * 휴게가 아닌 시각에 둔다. 같은 휴게를 두 번 빼지 않기 위함이다(#285, 회사 운영 설정 — 법정 수치 없음).
     */
    static List<Interval> requestBreaks(ApprovedOvertimeProvider.ApprovedWork w, List<Interval> existing) {
        List<Interval> inside = new ArrayList<>();
        for (Interval b : existing) {
            LocalDateTime s = b.start().isAfter(w.startAt()) ? b.start() : w.startAt();
            LocalDateTime e = b.end().isBefore(w.endAt()) ? b.end() : w.endAt();
            if (e.isAfter(s)) {
                inside.add(new Interval(s, e));
            }
        }
        inside.sort(java.util.Comparator.comparing(Interval::start));
        // 신청 구간 안의 기존 휴게(겹침은 한 번만) 분
        long remaining = w.breakMinutes();
        LocalDateTime covered = w.startAt();
        for (Interval b : inside) {
            if (b.end().isAfter(covered)) {
                LocalDateTime from = b.start().isAfter(covered) ? b.start() : covered;
                remaining -= java.time.Duration.between(from, b.end()).toMinutes();
                covered = b.end();
            }
        }
        // 모자란 분을 앞쪽의 휴게가 아닌 틈에 채운다.
        List<Interval> out = new ArrayList<>();
        LocalDateTime cursor = w.startAt();
        List<Interval> gaps = new ArrayList<>();
        for (Interval b : inside) {
            if (b.start().isAfter(cursor)) {
                gaps.add(new Interval(cursor, b.start()));
            }
            if (b.end().isAfter(cursor)) {
                cursor = b.end();
            }
        }
        if (w.endAt().isAfter(cursor)) {
            gaps.add(new Interval(cursor, w.endAt()));
        }
        for (Interval g : gaps) {
            if (remaining <= 0) {
                break;
            }
            long take = Math.min(remaining, java.time.Duration.between(g.start(), g.end()).toMinutes());
            out.add(new Interval(g.start(), g.start().plusMinutes(take)));
            remaining -= take;
        }
        return out;
    }

    /** 근무일 d 의 출퇴근에 근무 정책을 적용한 집계 구간. 소정근로일이면 근무유형 시업·종업을 정책 기준으로 넘긴다. */
    private static WorkPolicyRules.Recorded recorded(WorkPolicyRules.Policy policy, Shift shift,
            Optional<WorkPattern> pattern, boolean scheduledDay, LocalDate d) {
        LocalDateTime schedStart = null;
        LocalDateTime schedEnd = null;
        if (scheduledDay) {
            WorkPatternRules.Spec spec = pattern.get().spec();
            schedStart = d.atStartOfDay().plusMinutes(spec.workStartMin());
            schedEnd = schedStart.plusMinutes(WorkPatternRules.spanMinutes(spec.workStartMin(), spec.workEndMin()));
        }
        return WorkPolicyRules.record(policy, shift.start(), shift.end(), schedStart, schedEnd);
    }

    private record Meta(Long patternId, Shift shift, Set<String> issues, WorkHoursLegalRules.Applied applied,
            WorkPolicyRules.Policy policy, String recordMode) {
    }

    /**
     * 근무일 d 의 근무일정 구간(근무유형 시업~종업). 승인된 반차(#34)는 휴게가 아닌 분으로 반차 분만큼 앞(오전 반차)이나
     * 뒤(오후 반차)에서 빼고, 뺀 뒤 경계에 걸친 휴게는 넘긴다. 종일 휴가거나 남는 구간이 없으면 null.
     * 간주 실적과 타각 정책의 미타각 출근 간주·지각·조퇴 기준으로 쓴다(#285, 회사 운영 설정 — 법정 수치 없음).
     */
    /**
     * 가져온 근태 구분(#357)이 덮는 근무일정 부분. 종일 = 근무일정 전체, 오전반일 = 앞 절반, 오후반일 = 뒤 절반
     * (신청 구분 {@link #typeCovered}와 같은 절반), 시간 = 시업부터 그 분만큼(휴게 제외, 소정근로 분까지).
     * 근무일정 계산은 반차와 같은 {@link #deemedWork}로 나머지를 뺀다(회사 운영 설정 — 법정 수치 없음).
     */
    static Interval importedCovered(WorkPattern pattern, LocalDate d, List<Interval> breaks,
            DailyWorkSummaryMapper.TypeUse u) {
        int contract = pattern.getDailyContractMinutes();
        int other = contract - contract / 2;
        Leave rest = switch (u.useUnit()) {
            case "HALF_AM" -> new Leave(WorkHoursCalculator.LeaveKind.HALF_DAY_PM, other, true);
            case "HALF_PM" -> new Leave(WorkHoursCalculator.LeaveKind.HALF_DAY_AM, other, true);
            case "HOUR" -> u.useMinutes() == null || u.useMinutes() >= contract ? null
                    : new Leave(WorkHoursCalculator.LeaveKind.HALF_DAY_PM, contract - u.useMinutes(), true);
            default -> null;
        };
        return deemedWork(pattern.spec(), d, breaks, rest);
    }

    /** 그 날 근무일정의 종업 시각(근무유형이 없거나 소정근로일이 아니면 null). 외부 근태 가져오기의 승인 연장 시작(#357). */
    public LocalDateTime scheduledEnd(String enterCd, long empId, LocalDate d) {
        List<EmpWorkPattern> assignList = assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(enterCd, empId);
        Map<Long, WorkPattern> patternById = new HashMap<>();
        for (EmpWorkPattern a : assignList) {
            patterns.findByEnterCdAndPatternId(enterCd, a.getPatternId()).ifPresent(p -> patternById.put(p.getPatternId(), p));
        }
        Optional<WorkPattern> pattern = patternOn(assignList, patternById, d);
        if (pattern.isEmpty() || dayKind(pattern, holidays.holidayDates(enterCd, d, d.plusDays(1)), d) != DayKind.WORKDAY) {
            return null;
        }
        Interval schedule = deemedWork(pattern.get().spec(), d, List.of(), null);
        return schedule == null ? null : schedule.end();
    }

    static Interval deemedWork(WorkPatternRules.Spec spec, LocalDate d, List<Interval> breaks, Leave leave) {
        LocalDateTime s = d.atStartOfDay().plusMinutes(spec.workStartMin());
        LocalDateTime e = s.plusMinutes(WorkPatternRules.spanMinutes(spec.workStartMin(), spec.workEndMin()));
        if (leave != null) {
            if (leave.kind() == WorkHoursCalculator.LeaveKind.FULL_DAY) {
                return null;
            }
            boolean am = leave.kind() == WorkHoursCalculator.LeaveKind.HALF_DAY_AM;
            int remove = leave.minutes();
            while (remove > 0 && s.isBefore(e)) {
                if (am) {
                    if (!inBreak(s, breaks)) {
                        remove--;
                    }
                    s = s.plusMinutes(1);
                } else {
                    e = e.minusMinutes(1);
                    if (!inBreak(e, breaks)) {
                        remove--;
                    }
                }
            }
            while (s.isBefore(e) && am && inBreak(s, breaks)) {
                s = s.plusMinutes(1);
            }
            while (s.isBefore(e) && !am && inBreak(e.minusMinutes(1), breaks)) {
                e = e.minusMinutes(1);
            }
        }
        return s.isBefore(e) ? new Interval(s, e) : null;
    }

    /**
     * 간주 실적(#285)에 승인된 근태 예외 신청을 반영한다. 결근은 근무일정 구간을 모두 빼고 {@link #ISSUE_EXCEPTION_ABSENT},
     * 지각은 시업을 신청 분만큼 늦추고 {@link #ISSUE_LATE}, 조퇴는 종업을 신청 분만큼 당기고 {@link #ISSUE_EARLY_LEAVE}를
     * 남긴다. 외출(#286)은 외출 시각 구간(근무일 0시부터 분)을 빼고 {@link #ISSUE_OUTING}을 남긴다. 분은 시각 기준으로
     * 옮기고, 옮긴 구간에 걸친 휴게는 집계가 뺀다(회사 운영 신청 — 법정 수치 없음). 남는 구간(시각 순)을 돌려준다.
     */
    static List<Interval> applyExceptions(Interval deemed, List<AttendanceExceptionRequest> approved,
            Set<String> issues) {
        LocalDateTime s = deemed.start();
        LocalDateTime e = deemed.end();
        List<Interval> outings = new ArrayList<>();
        for (AttendanceExceptionRequest x : approved) {
            switch (x.getKind()) {
                case ABSENT -> {
                    issues.add(ISSUE_EXCEPTION_ABSENT);
                    return List.of();
                }
                case LATE -> {
                    s = s.plusMinutes(x.getMinutes());
                    issues.add(ISSUE_LATE);
                }
                case EARLY_LEAVE -> {
                    e = e.minusMinutes(x.getMinutes());
                    issues.add(ISSUE_EARLY_LEAVE);
                }
                case OUTING -> {
                    LocalDateTime day = x.getWorkDate().atStartOfDay();
                    outings.add(new Interval(day.plusMinutes(x.getOutingStartMin()),
                            day.plusMinutes(x.getOutingEndMin())));
                    issues.add(ISSUE_OUTING);
                }
            }
        }
        return s.isBefore(e) ? excludeClaimedWork(List.of(new Interval(s, e)), outings) : List.of();
    }

    /**
     * 근태 구분(#374) 하루 몫이 덮는 구간, 간주(SCHEDULE)일 때 근로로 채우는 구간(소정근로 상한 적용, 없으면 null),
     * 그 코드의 근무 인정 방식·출퇴근 기록 면제.
     */
    record TypeCover(Interval covered, Interval credited, WorkRecognition recognition, boolean recordExempt) {
    }

    /**
     * 구간 앞에서부터 휴게가 아닌 분을 maxMinutes 까지만 남긴 구간(근로기준법 제58조 제1항: 간주는 소정근로시간까지).
     * 휴게가 아닌 분이 maxMinutes 이하면 구간 그대로, maxMinutes 가 0 이하면 null.
     */
    static Interval capWork(Interval cov, List<Interval> breaks, int maxMinutes) {
        if (maxMinutes <= 0) {
            return null;
        }
        List<Interval> inside = breaks.stream()
                .filter(b -> b.start().isBefore(cov.end()) && b.end().isAfter(cov.start()))
                .sorted(java.util.Comparator.comparing(Interval::start))
                .toList();
        LocalDateTime t = cov.start();
        long left = maxMinutes;
        for (Interval b : inside) {
            if (b.start().isAfter(t)) {
                long gap = ChronoUnit.MINUTES.between(t, b.start());
                if (gap >= left) {
                    return new Interval(cov.start(), t.plusMinutes(left));
                }
                left -= gap;
            }
            if (b.end().isAfter(t)) {
                t = b.end();
            }
        }
        LocalDateTime end = t.plusMinutes(left);
        return new Interval(cov.start(), end.isBefore(cov.end()) ? end : cov.end());
    }

    /**
     * 근태 구분 하루 몫이 덮는 절대 시각 구간. 종일은 근무일정 구간(시업~종업), 반일은 소정근로 분의 절반(내림,
     * {@link WorkRecognition#recognizedMinutes}와 같음)을 휴게가 아닌 분으로 앞(AM)이나 뒤(PM)에서 잡고(반차와 같은 방식,
     * {@link #deemedWork}), 시간은 신청한 시각 구간이다(회사 운영 신청 — 법정 수치 없음). 남는 구간이 없으면 null.
     */
    static Interval typeCovered(ApprovedWorkTypes.Day t, WorkPatternRules.Spec spec, LocalDate d,
            List<Interval> breaks, int contractMinutes) {
        return switch (t.unit()) {
            case DAY -> deemedWork(spec, d, breaks, null);
            case HALF_DAY -> {
                // 앞 반을 덮으려면 나머지(뒤)를 반차처럼 빼고, 뒤 반을 덮으려면 나머지(앞)를 뺀다.
                int other = contractMinutes - contractMinutes / 2;
                WorkHoursCalculator.LeaveKind cut = t.half() == AttendanceTypeRequest.HalfPart.AM
                        ? WorkHoursCalculator.LeaveKind.HALF_DAY_PM : WorkHoursCalculator.LeaveKind.HALF_DAY_AM;
                yield deemedWork(spec, d, breaks, new Leave(cut, other, true));
            }
            case HOUR -> new Interval(d.atStartOfDay().plusMinutes(t.startMin()),
                    d.atStartOfDay().plusMinutes(t.endMin()));
        };
    }

    /**
     * 그날 근로 구간에 승인된 근태 구분(#374)을 반영한다. 구분이 덮는 구간의 기존 근로(간주 근무일정·출퇴근 기록)를 먼저
     * 빼고 근무 인정 방식대로 다시 채운다.
     * <ul>
     *   <li>간주(SCHEDULE): 덮는 구간을 근로로 본다(출퇴근 기록과 관계없음). 시간 단위는 소정근로 분까지만
     *       ({@link TypeCover#credited}). {@link #ISSUE_WORK_TYPE_SCHEDULE}.</li>
     *   <li>기록대로(RECORD): 덮는 구간 안의 출퇴근 기록(원래 출근~퇴근)만 근로로 본다. 기록이 없으면 0.</li>
     *   <li>근무로 보지 않음(NONE): 덮는 구간은 0.</li>
     * </ul>
     * 지각·조퇴 표시: 구분들이 근무일정 전체를 덮으면 뺀다. 일부만 덮으면 덮지 않은 남은 근무 구간을 기준으로 타각
     * 정책(punchRules, 타각 정책일 때만)으로 다시 판정한다 — 반일·시간 구분 밖의 출퇴근 의무는 남는다(#397 리뷰).
     * 기록대로(RECORD)이면서 기록 면제가 아닌 코드는 기록으로 판단하므로 덮는 구간으로 치지 않는다.
     * 기록 누락 표시: 기록 면제 코드가 근무일정 전체를 덮으면 모두 빼고, 종업 쪽만 덮으면 퇴근 누락 표시만 뺀다.
     * 휴게는 집계가 뺀다(회사 운영 신청 — 법정 수치 없음).
     */
    static List<Interval> applyWorkTypes(List<Interval> work, List<TypeCover> covers, Shift shift, Interval schedule,
            Set<String> issues, AttendanceRecordPolicyService.VersionView punchRules) {
        if (covers.isEmpty()) {
            return work;
        }
        List<Interval> out = excludeClaimedWork(work, covers.stream().map(TypeCover::covered).toList());
        for (TypeCover c : covers) {
            Interval cov = c.covered();
            switch (c.recognition()) {
                case SCHEDULE -> {
                    if (c.credited() != null) {
                        out.add(c.credited());
                    }
                    issues.add(ISSUE_WORK_TYPE_SCHEDULE);
                }
                case RECORD -> {
                    if (shift.start() != null && shift.end() != null) {
                        LocalDateTime s = shift.start().isAfter(cov.start()) ? shift.start() : cov.start();
                        LocalDateTime e = shift.end().isBefore(cov.end()) ? shift.end() : cov.end();
                        if (s.isBefore(e)) {
                            out.add(new Interval(s, e));
                        }
                    }
                }
                case NONE -> {
                    // 덮는 구간은 근로가 아니다.
                }
            }
        }
        // 기록대로 인정하고 기록 면제도 아니면 지각·조퇴는 출퇴근 기록으로 판단한 그대로 둔다(#397 리뷰).
        List<Interval> excused = covers.stream()
                .filter(c -> c.recognition() != WorkRecognition.RECORD || c.recordExempt())
                .map(TypeCover::covered).toList();
        List<Interval> rest = excludeClaimedWork(List.of(schedule), excused);
        if (rest.isEmpty()) {
            issues.remove(ISSUE_LATE);
            issues.remove(ISSUE_EARLY_LEAVE);
        } else if (punchRules != null && !excused.isEmpty()) {
            issues.remove(ISSUE_LATE);
            issues.remove(ISSUE_EARLY_LEAVE);
            judgeLateEarly(punchRules, shift, new Interval(rest.get(0).start(), rest.get(rest.size() - 1).end()),
                    issues);
        }
        List<Interval> exempt = covers.stream().filter(TypeCover::recordExempt).map(TypeCover::covered).toList();
        List<Interval> notExempt = excludeClaimedWork(List.of(schedule), exempt);
        if (notExempt.isEmpty()) {
            issues.removeAll(RECORD_ISSUES);
        } else if (!exempt.isEmpty() && notExempt.get(notExempt.size() - 1).end().isBefore(schedule.end())) {
            // 종업 쪽이 기록 면제 — 퇴근 기록 의무가 없다.
            issues.removeAll(OUT_RECORD_ISSUES);
        }
        out.sort(java.util.Comparator.comparing(Interval::start));
        return out;
    }

    private static boolean inBreak(LocalDateTime t, List<Interval> breaks) {
        for (Interval b : breaks) {
            if (!t.isBefore(b.start()) && t.isBefore(b.end())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 타각 정책(#284) 규칙을 소정근로일(종일 휴가 아님)에 적용한다. deemed = 그날 근무일정 구간.
     * <ul>
     *   <li>출근 기록이 없으면 미타각 처리: 출근 간주는 근무일정 구간을 실근로로 채우고 표시, 확인 필요는 표시만
     *       (일별 판정이 결근으로 세지 않고 확인 목록에 올린다), 결근은 #285 이전과 같다(표시 없음).</li>
     *   <li>지각·조퇴 자동 판정을 켰으면 첫 출근·마지막 퇴근을 근무일정 구간과 허용 분으로 비교해 표시한다.
     *       실근로 시간은 바꾸지 않는다(실제로 일한 시간 그대로).</li>
     * </ul>
     */
    static void punchPolicy(AttendanceRecordPolicyService.VersionView p, Shift shift, Interval deemed,
            List<Interval> work, Set<String> issues) {
        if (shift.start() == null) {
            if (p.missingPunch() == AttendanceRecordPolicyService.MissingPunch.DEEM_PRESENT) {
                work.add(deemed);
                issues.add(ISSUE_MISSING_PUNCH_DEEMED);
            } else if (p.missingPunch() == AttendanceRecordPolicyService.MissingPunch.NEEDS_REVIEW) {
                issues.add(ISSUE_MISSING_PUNCH_REVIEW);
            }
            return;
        }
        judgeLateEarly(p, shift, deemed, issues);
    }

    /** 첫 출근·마지막 퇴근을 근무 구간(시업~종업)과 허용 분으로 비교해 지각·조퇴를 표시한다(타각 정책 #284). */
    static void judgeLateEarly(AttendanceRecordPolicyService.VersionView p, Shift shift, Interval deemed,
            Set<String> issues) {
        if (shift.start() == null) {
            return;
        }
        if (p.lateAuto() && shift.start().isAfter(deemed.start().plusMinutes(p.lateGraceMinutes()))) {
            issues.add(ISSUE_LATE);
        }
        if (p.earlyLeaveAuto() && shift.end() != null
                && shift.end().isBefore(deemed.end().minusMinutes(p.earlyLeaveGraceMinutes()))) {
            issues.add(ISSUE_EARLY_LEAVE);
        }
    }

    private static void addIfPresent(Set<String> issues, String issue) {
        if (issue != null) {
            issues.add(issue);
        }
    }

    /** 근무일 하루의 출근·퇴근. 퇴근을 못 찾으면 end = null. */
    public record Shift(LocalDateTime start, LocalDateTime end) {
    }

    /**
     * 근무일 d 의 근무: 시작은 그날 첫 출근(docs/DECISIONS.md #28 '첫 출근·마지막 퇴근').
     * 끝은 시작 뒤의 마지막 퇴근으로, 다음 근무일의 첫 출근 전이고 시작부터 24시간 이내인 것(자정을 넘는 근무 포함).
     */
    static Shift pairShift(List<PunchRecord> sortedPunches, LocalDate d) {
        return pairShift(sortedPunches, Map.of(), d);
    }

    /**
     * 승인 정정(#32)이 있는 근무일은 정정한 출근·퇴근을 그대로 쓰고, 그날의 원시 출근은 다음 근무일 경계로도 쓰지 않는다
     * (정정 출근이 대신한다). 원시 퇴근은 앞 근무일의 자정 넘긴 퇴근일 수 있어 그대로 둔다.
     */
    static Shift pairShift(List<PunchRecord> sortedPunches, Map<LocalDate, CorrectedShift> corrected, LocalDate d) {
        CorrectedShift fixed = corrected.get(d);
        if (fixed != null) {
            LocalDateTime limit = nextWorkStart(sortedPunches, corrected, d, fixed.inAt().plusHours(24));
            return new Shift(fixed.inAt(), fixed.outAt().isAfter(limit) ? limit : fixed.outAt());
        }
        LocalDateTime start = null;
        for (PunchRecord p : sortedPunches) {
            if (p.isIn() && p.workDate().equals(d)) {
                start = p.punchedAt();
                break;
            }
        }
        if (start == null) {
            return new Shift(null, null);
        }
        LocalDateTime limit = nextWorkStart(sortedPunches, corrected, d, start.plusHours(24));
        LocalDateTime end = null;
        for (PunchRecord p : sortedPunches) {
            if (p.isOut() && p.punchedAt().isAfter(start) && !p.punchedAt().isAfter(limit)) {
                end = p.punchedAt();
            }
        }
        LocalDateTime maxEnd = d.plusDays(2).atStartOfDay();
        if (end != null && end.isAfter(maxEnd)) {
            end = null;
        }
        return new Shift(start, end);
    }

    /** 다음 근무일의 정정 출근(없으면 원시 출근)을 현재 근무의 상한으로 삼는다. */
    private static LocalDateTime nextWorkStart(List<PunchRecord> sortedPunches,
            Map<LocalDate, CorrectedShift> corrected, LocalDate d, LocalDateTime limit) {
        for (PunchRecord p : sortedPunches) {
            if (p.isIn() && p.workDate().isAfter(d) && !corrected.containsKey(p.workDate())
                    && p.punchedAt().isBefore(limit)) {
                limit = p.punchedAt();
            }
        }
        for (CorrectedShift c : corrected.values()) {
            if (c.workDate().isAfter(d) && c.inAt().isBefore(limit)) {
                limit = c.inAt();
            }
        }
        return limit;
    }

    private Map<LocalDate, CorrectedShift> correctedShifts(String enterCd, long empId, LocalDate from, LocalDate to) {
        Map<LocalDate, CorrectedShift> byDate = new HashMap<>();
        for (CorrectedShift c : mapper.findCorrectedShifts(enterCd, empId, from, to)) {
            byDate.put(c.workDate(), c);
        }
        return byDate;
    }

    /** 지금 집계가 근무일 d 에 쓰는 출근·퇴근(원시 기록 + 승인 정정, #32 정정 전 값 기록용). 저장하지 않는다. */
    @Transactional(readOnly = true)
    public Shift currentShift(String enterCd, long empId, LocalDate d) {
        return pairShift(mapper.findPunches(enterCd, empId, d, d.plusDays(2)),
                correctedShifts(enterCd, empId, d, d.plusDays(2)), d);
    }

    /**
     * 날마다의 근무일 구분과 소정근로 분(휴가 신청 #34가 휴가일·휴가 분을 정할 때 쓴다). 집계와 같은 규칙
     * ({@link #dayKind})이다. patternAssigned 가 false 면 근무유형 미배정일(소정근로 분을 모른다).
     */
    public record ScheduledDay(LocalDate date, DayKind kind, boolean patternAssigned, int contractMinutes) {
    }

    /** [from, to](양 끝 포함) 날마다 {@link ScheduledDay}. 사원은 enterCd 법인 사원이어야 한다(호출하는 쪽이 확인). */
    @Transactional(readOnly = true)
    public List<ScheduledDay> scheduledDays(String enterCd, long empId, LocalDate from, LocalDate to) {
        Set<LocalDate> holidayDates = holidays.holidayDates(enterCd, from, to.plusDays(1));
        List<EmpWorkPattern> assignList = assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(enterCd, empId);
        Map<Long, WorkPattern> patternById = patternsById(enterCd, assignList);
        List<ScheduledDay> days = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            Optional<WorkPattern> pattern = patternOn(assignList, patternById, d);
            DayKind kind = dayKind(pattern, holidayDates, d);
            int contract = kind == DayKind.WORKDAY && pattern.isPresent() ? pattern.get().getDailyContractMinutes() : 0;
            days.add(new ScheduledDay(d, kind, pattern.isPresent(), contract));
        }
        return days;
    }

    /** 외부 근태 가져오기(#357)로 넣은 근태 구분 사용 기록(휴가 신청 겹침 검사용). */
    @Transactional(readOnly = true)
    public List<DailyWorkSummaryMapper.TypeUse> typeUses(String enterCd, long empId, LocalDate from, LocalDate to) {
        return mapper.findTypeUses(enterCd, empId, from, to);
    }

    /**
     * [from, to](양 끝 포함) 근무유형이 배정된 소정근로일마다 근무일정 구간(시업~종업 절대 시각, 자정을 넘으면 다음 날까지,
     * {@link #deemedWork}와 같음). 근태 구분(#374)이 이웃 날짜 신청과 자정을 넘겨 겹치는지 볼 때 쓴다. 사원은 enterCd
     * 법인 사원이어야 한다(호출하는 쪽이 확인).
     */
    @Transactional(readOnly = true)
    public Map<LocalDate, Interval> scheduleSpans(String enterCd, long empId, LocalDate from, LocalDate to) {
        Set<LocalDate> holidayDates = holidays.holidayDates(enterCd, from, to.plusDays(1));
        List<EmpWorkPattern> assignList = assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(enterCd, empId);
        Map<Long, WorkPattern> patternById = patternsById(enterCd, assignList);
        Map<LocalDate, Interval> spans = new HashMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            Optional<WorkPattern> pattern = patternOn(assignList, patternById, d);
            if (pattern.isPresent() && dayKind(pattern, holidayDates, d) == DayKind.WORKDAY) {
                Interval span = deemedWork(pattern.get().spec(), d, List.of(), null);
                if (span != null) {
                    spans.put(d, span);
                }
            }
        }
        return spans;
    }

    private Map<Long, WorkPattern> patternsById(String enterCd, List<EmpWorkPattern> assignList) {
        Map<Long, WorkPattern> patternById = new HashMap<>();
        for (EmpWorkPattern a : assignList) {
            patternById.computeIfAbsent(a.getPatternId(), id -> patterns.findByEnterCdAndPatternId(enterCd, id)
                    .orElseThrow(() -> new IllegalStateException("배정된 근무유형이 없어요: " + id)));
        }
        return patternById;
    }

    /**
     * 근태 집계가 근무일 하루에 실근로로 본 구간. work 는 출퇴근에 근무 정책(퇴근 누락의 종업 시각 인정 등)을 적용한
     * 구간이고 자정을 넘긴 계속근로도 출근일에 붙는다. 구간을 정하지 못한 날은 null. breaks 는 그 날 뺀 휴게 구간.
     * raw 는 근무 정책의 인정 단위·올림/내림을 적용하기 전 분류(실제 분), policy·holidayThresholdMinutes 는 집계 행에
     * 쓴 인정 정책과 휴일 기준시간이다. 저장된 집계 행은 {@code WorkPolicyRules.recognizeDay(raw, policy, threshold)}다.
     */
    public record WorkSpan(List<Interval> works, List<Interval> breaks, DayResult raw, WorkPolicyRules.Policy policy,
            int holidayThresholdMinutes) {
        public WorkSpan(Interval work, List<Interval> breaks, DayResult raw, WorkPolicyRules.Policy policy,
                int holidayThresholdMinutes) {
            this(work == null ? List.of() : List.of(work), breaks, raw, policy, holidayThresholdMinutes);
        }

        public Interval work() {
            return works.isEmpty() ? null : works.get(0);
        }
    }

    /**
     * [from, to](양 끝 포함) 근무일마다 {@link #recalculate}와 같은 규칙(출퇴근 짝짓기·승인 정정·근무 정책·근무유형 휴게,
     * 1주 기준시간을 위해 주 단위 계산)으로 정한 {@link WorkSpan}. 저장하지 않는다. 사원은 enterCd 법인 사원이어야 한다
     * (호출하는 쪽이 확인). 기준값이 없으면 LegalRateException(409) — 읽기 전용이라 호출한 쪽을 롤백 전용으로 만들지 않는다.
     */
    @Transactional(readOnly = true, noRollbackFor = com.glassehr.legalrate.LegalRateException.class)
    public Map<LocalDate, WorkSpan> workSpansByDate(String enterCd, long empId, LocalDate from, LocalDate to) {
        checkRange(from, to);
        List<WeekBoundary.WeekRange> weeks = weekStarts.weeksCovering(enterCd, empId, from, to);
        Set<LocalDate> holidayDates = holidays.holidayDates(enterCd, weeks.get(0).start(),
                weeks.get(weeks.size() - 1).end().plusDays(2));
        Map<LocalDate, WorkSpan> out = new HashMap<>();
        for (WeekCalc week : calculateWeeks(enterCd, empId, weeks, holidayDates, new HashMap<>())) {
            for (int i = 0; i < week.inputs().size(); i++) {
                DayInput in = week.inputs().get(i);
                if (in.workDate().isBefore(from) || in.workDate().isAfter(to)) {
                    continue;
                }
                Meta meta = week.metas().get(i);
                out.put(in.workDate(), new WorkSpan(List.copyOf(in.work()), in.breaks(),
                        week.raw().get(i), meta.policy(), meta.applied().rules().holidayThresholdMinutes()));
            }
        }
        return out;
    }

    /** 근무유형의 휴게 한 구간을 근무일 시각으로. 휴게 시작이 시업보다 이르면 다음 날(야간조). */
    static List<Interval> scheduledBreaks(WorkPatternRules.Spec spec, LocalDate d) {
        if (spec.breakMinutes() == 0 || spec.breakStartMin() == null) {
            return List.of();
        }
        LocalDate day = spec.breakStartMin() >= spec.workStartMin() ? d : d.plusDays(1);
        LocalDateTime start = day.atStartOfDay().plusMinutes(spec.breakStartMin());
        return List.of(new Interval(start, start.plusMinutes(spec.breakMinutes())));
    }

    /**
     * 근무유형 요일 구분(W 소정근로일·O 휴무일·H 주휴일, 근로기준법 제55조 제1항)과 휴일 달력(제55조 제2항, 회사휴일 포함)으로 정한다.
     * 휴일 달력에 있으면 휴일. 근무유형이 없으면 휴일 달력에 없는 날은 소정근로일로 본다(NO_WORK_PATTERN 표시).
     */
    static DayKind dayKind(Optional<WorkPattern> pattern, Set<LocalDate> holidayDates, LocalDate d) {
        if (holidayDates.contains(d)) {
            return DayKind.HOLIDAY;
        }
        if (pattern.isEmpty()) {
            return DayKind.WORKDAY;
        }
        char c = pattern.get().spec().dayTypes().charAt(d.getDayOfWeek().getValue() - 1);
        return switch (c) {
            case 'W' -> DayKind.WORKDAY;
            case 'O' -> DayKind.OFFDAY;
            case 'H' -> DayKind.HOLIDAY;
            default -> throw new IllegalStateException("요일 구분 값이 잘못됐어요: " + c);
        };
    }

    private static Optional<WorkPattern> patternOn(List<EmpWorkPattern> assignList, Map<Long, WorkPattern> byId,
            LocalDate d) {
        return assignList.stream().filter(a -> a.isEffectiveOn(d)).findFirst().map(a -> byId.get(a.getPatternId()));
    }

    private static DailyWorkSummaryRow toRow(long empId, DayResult r, Meta m, String actor, LocalDateTime now) {
        WorkHoursLegalRules.Rates rates = m.applied().rates();
        return new DailyWorkSummaryRow(empId, r.workDate(), r.dayKind().name(), m.patternId(), r.contractMinutes(),
                r.leaveKind() == null ? null : r.leaveKind().name(), r.leaveMinutes(),
                m.shift().start(), m.shift().end(), r.breakMinutes(), r.workedMinutes(), recognizedMinutes(r),
                r.regularMinutes(), r.extraMinutes(), r.overtimeMinutes(), r.nightMinutes(), r.holidayMinutes(),
                r.holidayExcessMinutes(),
                rates.overtime(), rates.night(), rates.holiday(), rates.holidayExcess(),
                m.issues().isEmpty() ? null : String.join(",", m.issues()), actor, now, m.recordMode());
    }

    private static int recognizedMinutes(DayResult r) {
        return r.regularMinutes() + r.extraMinutes() + r.overtimeMinutes()
                + r.holidayMinutes() + r.holidayExcessMinutes();
    }

    private static void checkRange(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw AttendanceException.badRequest("기간(from, to)을 보내 주세요");
        }
        if (to.isBefore(from)) {
            throw AttendanceException.badRequest("끝 날짜가 시작 날짜보다 앞이에요");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_RANGE_DAYS) {
            throw AttendanceException.badRequest("한 번에 " + MAX_RANGE_DAYS + "일까지 볼 수 있어요");
        }
    }
}
