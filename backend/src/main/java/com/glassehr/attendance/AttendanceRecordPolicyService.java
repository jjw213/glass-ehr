package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceRecordPolicyStore.PolicyEnd;
import com.glassehr.attendance.AttendanceRecordPolicyStore.VersionRow;
import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptHist;
import com.glassehr.org.OrgDeptHistRepository;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import com.glassehr.target.TargetRuleException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근태 실적 기준 정책(#284, V089). 법인마다 정책 여러 개와 기본 정책 하나.
 * <ul>
 *   <li>정책 내용은 고치지 않고 새 적용 시작일 행으로 남긴다(행 = 변경 기록: 누가·언제·사유).</li>
 *   <li>적용 시작일은 마감된 근태 월 이전으로 둘 수 없다(마감된 달의 판정 기준이 바뀌지 않게).</li>
 *   <li>사원 한 명의 기준일 적용 정책: 기본이 아닌 사용 중 정책을 우선순위(작은 값 먼저, 같으면 정책 ID) 순으로 보고
 *       대상자 조건에 처음 걸리는 정책, 어디에도 안 걸리면 기본 정책. 기본 정책도 없으면 "적용 정책 없음".</li>
 *   <li>정책 끝내기(#310): 이미 적용된 적이 있는 정책은 적용 종료일(그날부터 적용 안 함)로 끝내고, 아직 적용 전인
 *       정책은 완전히 지운다(종료·삭제 기록은 attendance_record_policy_log). 기본 정책은 다른 정책이 있고
 *       남은 정책들이 모든 재직 사원을 받을 때만 끝낼 수 있다.</li>
 * </ul>
 * 일별 근무 실적(#285 {@link WorkHoursService})이 {@link #versionsByDate}로 날짜별 적용 내용을 읽는다.
 * 법령 수치 없음(회사 운영 설정).
 */
@Service
public class AttendanceRecordPolicyService {

    private static final TargetRule ALL_ACTIVE_EMPLOYEES =
            new TargetRule(TargetRule.VERSION, List.of(), List.of(), List.of());

    /** 실적 방식: SCHEDULE 근무일정에서 만든다(간주) / PUNCH 출퇴근 기록에서 만든다(타각). */
    public enum RecordMode { SCHEDULE, PUNCH }

    /** 타각 정책에서 출근 기록이 없는 소정근로일 처리. */
    public enum MissingPunch { DEEM_PRESENT, NEEDS_REVIEW, ABSENT }

    static final int MAX_GRACE_MINUTES = 240;
    static final int MAX_PRIORITY = 9999;
    /**
     * 휴대폰 GPS 정확도 기준(m) 기본값과 허용 범위(#73 사람 답변 2026-12-12: 정책마다 고름, 기본 100m).
     * 회사 운영 설정이며 법정 기준값이 아니다. V095 gps_accuracy_limit_m DEFAULT·CHECK 와 같다.
     */
    static final int DEFAULT_GPS_ACCURACY_LIMIT_M = 100;
    static final int MIN_GPS_ACCURACY_LIMIT_M = 10;
    static final int MAX_GPS_ACCURACY_LIMIT_M = 1000;
    /** 겹침 명단에 보여 줄 최대 인원(정책마다). */
    static final int SHADOW_LIMIT = 50;
    /** 저장 전 미리보기의 새 정책 ID 자리(같은 우선순위면 가장 나중에 만든 정책으로 본다). */
    static final long NEW_POLICY_ID = Long.MAX_VALUE;

    private final AttendanceRecordPolicyStore store;
    private final TargetEvaluator targets;
    private final WorkPeriodGuard periods;
    private final EmployeeRepository employees;
    private final OrgDeptHistRepository depts;
    private final AppointmentService appointments;
    private final Clock clock;

    @Autowired
    public AttendanceRecordPolicyService(AttendanceRecordPolicyStore store, TargetEvaluator targets,
            WorkPeriodGuard periods, EmployeeRepository employees, OrgDeptHistRepository depts,
            AppointmentService appointments) {
        this(store, targets, periods, employees, depts, appointments, Clock.system(PunchDtos.SEOUL));
    }

    AttendanceRecordPolicyService(AttendanceRecordPolicyStore store, TargetEvaluator targets, WorkPeriodGuard periods,
            EmployeeRepository employees, OrgDeptHistRepository depts, AppointmentService appointments, Clock clock) {
        this.store = store;
        this.targets = targets;
        this.periods = periods;
        this.employees = employees;
        this.depts = depts;
        this.appointments = appointments;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 화면·API 형식

    /**
     * 정책 저장 요청(새 정책 또는 기존 정책의 새 적용 시작일 행). 기본 정책은 priority·target 없이, 끌 수 없다.
     * 지각·조퇴 자동 판정은 타각 정책만, 끄면 허용 분은 0 으로 저장한다.
     */
    public record PolicyRequest(String name, Integer priority, TargetRule target, RecordMode recordMode,
            MissingPunch missingPunch, Boolean lateAuto, Integer lateGraceMinutes, Boolean earlyLeaveAuto,
            Integer earlyLeaveGraceMinutes, Boolean mobileGps, Boolean active, LocalDate effectiveFrom,
            String changeReason, Boolean gpsOutsideAllowed, Integer gpsAccuracyLimitM, Boolean aggregateOnPunch) {

        /** 타각 즉시 집계(#313) 없이 — 끈 것으로 저장한다. */
        public PolicyRequest(String name, Integer priority, TargetRule target, RecordMode recordMode,
                MissingPunch missingPunch, Boolean lateAuto, Integer lateGraceMinutes, Boolean earlyLeaveAuto,
                Integer earlyLeaveGraceMinutes, Boolean mobileGps, Boolean active, LocalDate effectiveFrom,
                String changeReason, Boolean gpsOutsideAllowed, Integer gpsAccuracyLimitM) {
            this(name, priority, target, recordMode, missingPunch, lateAuto, lateGraceMinutes, earlyLeaveAuto,
                    earlyLeaveGraceMinutes, mobileGps, active, effectiveFrom, changeReason, gpsOutsideAllowed,
                    gpsAccuracyLimitM, null);
        }

        /** 휴대폰 GPS 세부 설정(#73) 없이 — 기본값(반경 밖 허용, 정확도 기준 기본값)으로 저장한다. */
        public PolicyRequest(String name, Integer priority, TargetRule target, RecordMode recordMode,
                MissingPunch missingPunch, Boolean lateAuto, Integer lateGraceMinutes, Boolean earlyLeaveAuto,
                Integer earlyLeaveGraceMinutes, Boolean mobileGps, Boolean active, LocalDate effectiveFrom,
                String changeReason) {
            this(name, priority, target, recordMode, missingPunch, lateAuto, lateGraceMinutes, earlyLeaveAuto,
                    earlyLeaveGraceMinutes, mobileGps, active, effectiveFrom, changeReason, null, null);
        }
    }

    /**
     * gpsOutsideAllowed·gpsAccuracyLimitM(#73): 휴대폰 GPS 타각의 반경 밖 기록 허용 여부와 정확도 기준(m).
     * aggregateOnPunch(#313): 타각 시 바로 개인 집계(타각 정책만).
     */
    public record VersionView(LocalDate effectiveFrom, String name, Integer priority, TargetRule target,
            RecordMode recordMode, MissingPunch missingPunch, boolean lateAuto, int lateGraceMinutes,
            boolean earlyLeaveAuto, int earlyLeaveGraceMinutes, boolean mobileGps, boolean active, String changeReason,
            String createdBy, LocalDateTime createdAt, boolean gpsOutsideAllowed, int gpsAccuracyLimitM,
            boolean aggregateOnPunch) {

        public VersionView(LocalDate effectiveFrom, String name, Integer priority, TargetRule target,
                RecordMode recordMode, MissingPunch missingPunch, boolean lateAuto, int lateGraceMinutes,
                boolean earlyLeaveAuto, int earlyLeaveGraceMinutes, boolean mobileGps, boolean active,
                String changeReason, String createdBy, LocalDateTime createdAt, boolean gpsOutsideAllowed,
                int gpsAccuracyLimitM) {
            this(effectiveFrom, name, priority, target, recordMode, missingPunch, lateAuto, lateGraceMinutes,
                    earlyLeaveAuto, earlyLeaveGraceMinutes, mobileGps, active, changeReason, createdBy, createdAt,
                    gpsOutsideAllowed, gpsAccuracyLimitM, false);
        }

        /** 타각할 때 바로 그 사원의 그날을 다시 집계하는 정책인지(#313): 사용 중 + 타각 정책 + 옵션 켬. */
        public boolean aggregatesOnPunch() {
            return active && aggregateOnPunch && recordMode == RecordMode.PUNCH;
        }

        public VersionView(LocalDate effectiveFrom, String name, Integer priority, TargetRule target,
                RecordMode recordMode, MissingPunch missingPunch, boolean lateAuto, int lateGraceMinutes,
                boolean earlyLeaveAuto, int earlyLeaveGraceMinutes, boolean mobileGps, boolean active,
                String changeReason, String createdBy, LocalDateTime createdAt) {
            this(effectiveFrom, name, priority, target, recordMode, missingPunch, lateAuto, lateGraceMinutes,
                    earlyLeaveAuto, earlyLeaveGraceMinutes, mobileGps, active, changeReason, createdBy, createdAt,
                    true, DEFAULT_GPS_ACCURACY_LIMIT_M);
        }

        /** 휴대폰 브라우저 GPS 타각을 쓰는 정책인지(#73): 사용 중 + 타각 정책 + 휴대폰 GPS 사용. */
        public boolean mobileGpsPunch() {
            return active && mobileGps && recordMode == RecordMode.PUNCH;
        }
    }

    /**
     * current = 오늘 적용 중인 행(아직 시작 전이거나 종료됐으면 null), versions = 적용 시작일 순 전체 이력.
     * applied = 이미 적용된 적이 있음(가장 이른 적용 시작일 <= 오늘) — 끝낼 때 "종료", 아니면 "삭제".
     * effectiveTo = 적용 종료일(이 날부터 적용 안 함, null = 계속)과 종료 사유·처리자·처리 시각.
     */
    public record PolicyView(long policyId, boolean defaultPolicy, boolean applied, LocalDate effectiveTo,
            String endReason, String endedBy, LocalDateTime endedAt, VersionView current, List<VersionView> versions) {
    }

    /**
     * minEffectiveFrom = 지금 고를 수 있는 가장 이른 적용 시작일·종료일(마감된 근태 월 다음 달 1일, 마감 없으면 null).
     * hasDefault = 끝나지 않은 기본 정책이 있음(없으면 화면에 "기본 정책 만들기").
     */
    public record PolicyList(LocalDate today, LocalDate minEffectiveFrom, boolean hasDefault, List<PolicyView> policies) {
    }

    /**
     * 사원의 기준일 적용 정책. defaultPolicy = 어느 정책에도 안 걸려 기본 정책을 씀.
     * policyId·version 이 null 이면 적용 정책 없음(기본 정책이 없는 법인에서 어느 정책에도 안 걸림, #310).
     */
    public record Applied(long empId, LocalDate date, Long policyId, boolean defaultPolicy, VersionView version) {
    }

    /** 정책 종료 요청. effectiveTo = 이 날부터 적용 안 함. */
    public record EndRequest(LocalDate effectiveTo, String reason) {
    }

    /** 정책이 없는 사원 한 명(사번·이름·소속). */
    public record UncoveredPerson(long empId, String empNo, String name, String deptName) {
    }

    /** 기준일에 어느 정책도 받지 못하는 재직 사원. people = 사번 순 앞 {@value #SHADOW_LIMIT}명, count = 총 인원. */
    public record Uncovered(LocalDate date, int count, List<UncoveredPerson> people) {
    }

    /**
     * 정책 종료·삭제 전 점검. uncovered = 이 정책을 빼면 기준일에 어느 정책도 받지 못하는 재직 사원.
     * allowed = false 면 message 가 막는 이유(기본 정책: 다른 정책이 없거나 안 걸리는 사원이 있음).
     */
    public record EndCheck(LocalDate date, long policyId, boolean defaultPolicy, boolean allowed, String message,
            Uncovered uncovered) {
    }

    /** 겹친 사원: 이 정책 조건에도 걸리지만 실제로는 policyId(앞선 정책)를 받는다. */
    public record CoveragePerson(long empId, String empNo, String name, long policyId, String policyName) {
    }

    /**
     * 정책 하나의 기준일 인원(재직 사원 기준). matched = 대상 조건에 걸리는 수, applied = 실제로 이 정책을 받는 수,
     * shadowedCount = 조건엔 걸리지만 우선순위가 앞선 정책을 받는 수, shadowed = 그중 앞 {@value #SHADOW_LIMIT}명.
     * 기본 정책은 matched = 재직 사원 전체, applied = 어느 정책에도 안 걸린 사원. policyId 가 null 이면 저장 전 새 정책.
     */
    public record PolicyCoverage(Long policyId, String name, boolean defaultPolicy, Integer priority, boolean draft,
            int matched, int applied, int shadowedCount, List<CoveragePerson> shadowed) {
    }

    /** uncovered = 기본 정책이 없어 어떤 정책도 받지 못하는 재직 사원 수. warnings = 저장 전 내용의 문제(같은 우선순위 등). */
    public record Coverage(LocalDate date, int employees, int uncovered, List<PolicyCoverage> policies, List<String> warnings) {
    }

    /** 미리보기 요청. policyId = 바꾸려는 정책(새 정책이면 null), defaultPolicy = 새 기본 정책 여부. */
    public record CoverageRequest(LocalDate date, Long policyId, Boolean defaultPolicy, PolicyRequest draft) {
    }

    // ------------------------------------------------------------------ 조회

    @Transactional(readOnly = true)
    public PolicyList list(String enterCd) {
        LocalDate today = LocalDate.now(clock);
        List<PolicyView> out = new ArrayList<>();
        boolean hasDefault = false;
        for (List<VersionRow> rows : byPolicy(store.versions(enterCd)).values()) {
            VersionRow first = rows.get(0);
            VersionRow at = at(rows, today);
            PolicyEnd end = first.end();
            hasDefault |= first.defaultPolicy() && end == null;
            out.add(new PolicyView(first.policyId(), first.defaultPolicy(), !first.effectiveFrom().isAfter(today),
                    end == null ? null : end.effectiveTo(), end == null ? null : end.reason(),
                    end == null ? null : end.endedBy(), end == null ? null : end.endedAt(),
                    at == null ? null : view(at), rows.stream().map(this::view).toList()));
        }
        // 화면 순서: 기본 정책 맨 끝, 나머지는 오늘(없으면 첫 행) 우선순위 순
        out.sort(Comparator.comparing(PolicyView::defaultPolicy)
                .thenComparing(p -> sortPriority(p), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(PolicyView::policyId));
        return new PolicyList(today, minEffectiveFrom(enterCd), hasDefault, out);
    }

    private static Integer sortPriority(PolicyView p) {
        return (p.current() != null ? p.current() : p.versions().get(0)).priority();
    }

    /** 사원 한 명의 기준일 적용 정책. 다른 법인 사원은 404. */
    @Transactional(readOnly = true)
    public Applied resolve(String enterCd, long empId, LocalDate date) {
        if (employees.findByEnterCdAndEmpId(enterCd, empId).isEmpty()) {
            throw AttendanceException.notFound("사원을 찾을 수 없어요");
        }
        LocalDate d = date == null ? LocalDate.now(clock) : date;
        VersionRow v = pick(enterCd, empId, d, byPolicy(store.versions(enterCd)));
        if (v == null) {
            // 기본 정책이 없는 법인(#310): 적용 정책 없음. 일별 실적은 이 날을 #285 이전과 같은 타각 판정으로 만든다.
            return new Applied(empId, d, null, false, null);
        }
        return new Applied(empId, d, v.policyId(), v.defaultPolicy(), view(v));
    }

    /**
     * 일별 근무 실적(#285)이 쓰는 사원의 [from, to](양 끝 포함) 날짜별 적용 정책 내용. 정책 행은 한 번만 읽고
     * 대상자 조건은 날마다 본다(같은 달 안에서 정책이 바뀌어도 날짜별로 맞게). 그날 적용되는 정책이 없으면(기본 정책도
     * 시작 전) 그 날은 넣지 않는다 — 집계는 #285 이전과 같은 타각 판정을 쓴다. 사원은 enterCd 법인 사원이어야 한다
     * (호출하는 쪽이 확인).
     */
    @Transactional(readOnly = true)
    public Map<LocalDate, VersionView> versionsByDate(String enterCd, long empId, LocalDate from, LocalDate to) {
        Map<Long, List<VersionRow>> policies = byPolicy(store.versions(enterCd));
        Map<LocalDate, VersionView> out = new HashMap<>();
        if (policies.isEmpty()) {
            return out;
        }
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            VersionRow v = pick(enterCd, empId, d, policies);
            if (v != null) {
                out.put(d, view(v));
            }
        }
        return out;
    }

    /** 기준일 d 에 사원에게 적용되는 정책 행. 기본 정책도 없으면 null. 순서는 클래스 설명 참고. */
    private VersionRow pick(String enterCd, long empId, LocalDate d, Map<Long, List<VersionRow>> policies) {
        List<VersionRow> candidates = new ArrayList<>();
        VersionRow fallback = null;
        for (List<VersionRow> rows : policies.values()) {
            VersionRow at = at(rows, d);
            if (at == null || !at.active()) {
                continue;
            }
            if (at.defaultPolicy()) {
                fallback = at;
            } else {
                candidates.add(at);
            }
        }
        candidates.sort(Comparator.comparing(VersionRow::priority, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(VersionRow::policyId));
        for (VersionRow v : candidates) {
            TargetRule rule = v.targetRule() == null ? ALL_ACTIVE_EMPLOYEES : targets.fromJson(v.targetRule());
            if (targets.matches(enterCd, empId, rule, d)) {
                return v;
            }
        }
        return fallback;
    }

    /** 기준일(없으면 오늘)에 어느 정책도 받지 못하는 재직 사원(기본 정책이 없는 법인에서만 생긴다). */
    @Transactional(readOnly = true)
    public Uncovered uncovered(String enterCd, LocalDate date) {
        LocalDate d = date == null ? LocalDate.now(clock) : date;
        return uncoveredView(enterCd, d, uncoveredIds(enterCd, d, null));
    }

    /**
     * 정책 종료·삭제 전 점검. 기준일: date, 없으면 이미 적용된 정책은 오늘·아직 적용 전인 정책은 처음 적용 시작일
     * (삭제하면 그날부터 빠지므로). 다른 법인 정책은 404.
     */
    @Transactional(readOnly = true)
    public EndCheck endCheck(String enterCd, long policyId, LocalDate date) {
        List<VersionRow> rows = policyRows(enterCd, policyId);
        VersionRow first = rows.get(0);
        LocalDate today = LocalDate.now(clock);
        LocalDate d = date != null ? date : first.effectiveFrom().isAfter(today) ? first.effectiveFrom() : today;
        Optional<String> block = first.defaultPolicy() ? defaultEndBlock(enterCd, policyId, d) : Optional.empty();
        return new EndCheck(d, policyId, first.defaultPolicy(), block.isEmpty(), block.orElse(null),
                uncoveredView(enterCd, d, uncoveredIds(enterCd, d, policyId)));
    }

    /**
     * 기준일 정책별 인원과 겹침. 판정 순서는 {@link #resolve}와 같다(우선순위 작은 값 먼저, 같으면 정책 ID, 처음 걸린 정책 하나).
     * draft 가 있으면 저장하지 않고 그 내용으로 바꿔 계산한다(저장 전 미리보기). 기준일이 없으면 draft 시작일과 오늘 중 늦은 날.
     */
    @Transactional(readOnly = true)
    public Coverage coverage(String enterCd, CoverageRequest req) {
        LocalDate today = LocalDate.now(clock);
        CoverageRequest r = req == null ? new CoverageRequest(null, null, null, null) : req;
        VersionRow draft = null;
        List<String> warnings = new ArrayList<>();
        if (r.draft() != null) {
            boolean isDefault = r.policyId() == null ? Boolean.TRUE.equals(r.defaultPolicy())
                    : store.isDefault(enterCd, r.policyId())
                            .orElseThrow(() -> AttendanceException.notFound("정책을 찾을 수 없어요"));
            draft = withId(validate(enterCd, r.draft(), isDefault), r.policyId() == null ? NEW_POLICY_ID : r.policyId(),
                    null);
            priorityConflict(enterCd, r.policyId(), draft).ifPresent(warnings::add);
        }
        LocalDate d = r.date() != null ? r.date()
                : draft != null && draft.effectiveFrom().isAfter(today) ? draft.effectiveFrom() : today;

        List<VersionRow> candidates = new ArrayList<>();
        VersionRow fallback = null;
        for (List<VersionRow> rows : byPolicy(store.versions(enterCd)).values()) {
            if (draft != null && rows.get(0).policyId() == draft.policyId()) {
                continue;
            }
            VersionRow at = at(rows, d);
            if (at == null || !at.active()) {
                continue;
            }
            if (at.defaultPolicy()) {
                fallback = at;
            } else {
                candidates.add(at);
            }
        }
        if (draft != null && draft.active()) {
            if (draft.defaultPolicy()) {
                fallback = draft;
            } else {
                candidates.add(draft);
            }
        }
        candidates.sort(Comparator.comparing(VersionRow::priority, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparingLong(VersionRow::policyId));

        Set<Long> population = new LinkedHashSet<>(targets.targets(enterCd, ALL_ACTIVE_EMPLOYEES, d));
        Map<Long, VersionRow> assigned = new HashMap<>();
        Map<VersionRow, int[]> counts = new LinkedHashMap<>();     // [matched, applied, shadowed]
        Map<VersionRow, List<Long>> shadowIds = new HashMap<>();
        for (VersionRow v : candidates) {
            TargetRule rule = v.targetRule() == null ? ALL_ACTIVE_EMPLOYEES : targets.fromJson(v.targetRule());
            int[] c = new int[3];
            List<Long> shadow = new ArrayList<>();
            for (Long id : targets.targets(enterCd, rule, d)) {
                if (!population.contains(id)) {
                    continue;
                }
                c[0]++;
                if (assigned.containsKey(id)) {
                    c[2]++;
                    if (shadow.size() < SHADOW_LIMIT) {
                        shadow.add(id);
                    }
                } else {
                    assigned.put(id, v);
                    c[1]++;
                }
            }
            counts.put(v, c);
            shadowIds.put(v, shadow);
        }

        Set<Long> nameIds = shadowIds.values().stream().flatMap(List::stream).collect(Collectors.toSet());
        Map<Long, Employee> people = nameIds.isEmpty() ? Map.of()
                : employees.findByEnterCdAndEmpIdIn(enterCd, nameIds).stream()
                        .collect(Collectors.toMap(Employee::getEmpId, Function.identity(), (a, b) -> a));
        List<PolicyCoverage> out = new ArrayList<>();
        for (VersionRow v : candidates) {
            int[] c = counts.get(v);
            List<CoveragePerson> shadowed = shadowIds.get(v).stream().map(id -> {
                Employee e = people.get(id);
                VersionRow got = assigned.get(id);
                return new CoveragePerson(id, e == null ? null : e.getEmpNo(), e == null ? null : e.getName(),
                        got.policyId() == NEW_POLICY_ID ? 0 : got.policyId(), got.name());
            }).toList();
            out.add(new PolicyCoverage(v.policyId() == NEW_POLICY_ID ? null : v.policyId(), v.name(), false,
                    v.priority(), v == draft, c[0], c[1], c[2], shadowed));
        }
        int rest = population.size() - assigned.size();
        if (fallback != null) {
            out.add(new PolicyCoverage(fallback.policyId(), fallback.name(), true, null, fallback == draft,
                    population.size(), rest, 0, List.of()));
        }
        return new Coverage(d, population.size(), fallback == null ? rest : 0, out, warnings);
    }

    /**
     * 같은 우선순위를 쓰는 다른 사용 중 정책(적용 시작일 기준 그날 적용 행, 그 뒤 변경 행 포함)이 있으면 안내 문구.
     * 같은 우선순위면 판정이 정책 ID 순이라는 보이지 않는 규칙으로 갈리므로 저장을 막는다.
     */
    private Optional<String> priorityConflict(String enterCd, Long policyId, VersionRow row) {
        if (row.defaultPolicy() || !row.active() || row.priority() == null) {
            return Optional.empty();
        }
        for (List<VersionRow> rows : byPolicy(store.versions(enterCd)).values()) {
            if (policyId != null && rows.get(0).policyId() == policyId) {
                continue;
            }
            List<VersionRow> check = new ArrayList<>();
            VersionRow at = at(rows, row.effectiveFrom());
            if (at != null) {
                check.add(at);
            }
            rows.stream().filter(x -> x.effectiveFrom().isAfter(row.effectiveFrom()))
                    .filter(x -> x.end() == null || x.effectiveFrom().isBefore(x.end().effectiveTo()))
                    .forEach(check::add);
            for (VersionRow x : check) {
                if (x.active() && !x.defaultPolicy() && Objects.equals(x.priority(), row.priority())) {
                    return Optional.of("우선순위 " + row.priority() + "은(는) '" + x.name() + "' 정책(" + x.effectiveFrom()
                            + " 적용분)이 이미 쓰고 있어요. 다른 숫자를 골라 주세요");
                }
            }
        }
        return Optional.empty();
    }

    private void requireUniquePriority(String enterCd, Long policyId, VersionRow row) {
        priorityConflict(enterCd, policyId, row).ifPresent(m -> {
            throw AttendanceException.badRequest(m);
        });
    }

    // ------------------------------------------------------------------ 저장

    /** 기본이 아닌 새 정책. */
    @Transactional
    public PolicyView create(AuthUser user, PolicyRequest req) {
        String enterCd = user.enterCd();
        periods.lockAttendancePolicyBoundary(enterCd);
        VersionRow row = validate(enterCd, req, false);
        requireUniquePriority(enterCd, null, row);
        long id = store.insertPolicy(enterCd, false, user.loginId());
        store.insertVersion(enterCd, withId(row, id, user.loginId()));
        return find(enterCd, id);
    }

    /**
     * 기본 정책 만들기(#310, 대상 조건 없음). 끝나지 않은 기본 정책이 없을 때만. 앞서 종료된 기본 정책이 있으면
     * 그 종료일부터 시작해야 한다(두 기본 정책이 같은 날 겹치지 않게).
     */
    @Transactional
    public PolicyView createDefault(AuthUser user, PolicyRequest req) {
        String enterCd = user.enterCd();
        periods.lockAttendancePolicyBoundary(enterCd);
        List<VersionRow> all = store.versions(enterCd);
        if (all.stream().anyMatch(v -> v.defaultPolicy() && v.end() == null)) {
            throw AttendanceException.conflict("기본 정책이 이미 있어요");
        }
        VersionRow row = validate(enterCd, req, true);
        requireAfterPreviousDefaultEnd(all, null, row);
        long id = store.insertPolicy(enterCd, true, user.loginId());
        store.insertVersion(enterCd, withId(row, id, user.loginId()));
        return find(enterCd, id);
    }

    private void requireAfterPreviousDefaultEnd(List<VersionRow> all, Long policyId, VersionRow row) {
        Optional<LocalDate> lastEnd = all.stream()
                .filter(v -> v.defaultPolicy() && v.end() != null)
                .filter(v -> policyId == null || v.policyId() != policyId)
                .map(v -> v.end().effectiveTo()).max(Comparator.naturalOrder());
        if (lastEnd.isPresent() && row.effectiveFrom().isBefore(lastEnd.get())) {
            throw AttendanceException.badRequest("적용 시작일은 이전 기본 정책의 종료일(" + lastEnd.get()
                    + ") 이후로 골라 주세요");
        }
    }

    /**
     * 이미 적용된 적이 있는 정책 종료(#310): effectiveTo 부터 적용 안 함, 과거 내용 행은 그대로.
     * 종료일은 마감된 근태 월 이전 불가(400)·처음 적용 시작일 뒤. 아직 적용 전이거나 이미 종료됐으면 409.
     * 기본 정책은 다른 정책이 있고 종료일에 남은 정책들이 모든 재직 사원을 받을 때만(아니면 409).
     */
    @Transactional
    public PolicyView end(AuthUser user, long policyId, EndRequest req) {
        String enterCd = user.enterCd();
        policyRows(enterCd, policyId);
        periods.lockAttendancePolicyBoundary(enterCd);
        store.lock(enterCd, policyId);
        List<VersionRow> rows = policyRows(enterCd, policyId);
        VersionRow first = rows.get(0);
        if (first.end() != null) {
            throw AttendanceException.conflict("이미 " + first.end().effectiveTo() + " 부터 종료된 정책이에요");
        }
        if (first.effectiveFrom().isAfter(LocalDate.now(clock))) {
            throw AttendanceException.conflict("아직 적용 전인 정책은 종료하지 않고 삭제해요");
        }
        LocalDate to = req == null ? null : req.effectiveTo();
        if (to == null) {
            throw AttendanceException.badRequest("종료일을 골라 주세요");
        }
        LocalDate min = minEffectiveFrom(enterCd);
        if (min != null && to.isBefore(min)) {
            throw AttendanceException.badRequest("종료일은 마감된 근태 월 이전으로 둘 수 없어요. " + min + " 이후로 골라 주세요");
        }
        if (!to.isAfter(first.effectiveFrom())) {
            throw AttendanceException.badRequest("종료일은 처음 적용 시작일(" + first.effectiveFrom() + ") 뒤로 골라 주세요");
        }
        String reason = reason(req.reason());
        if (first.defaultPolicy()) {
            defaultEndBlock(enterCd, policyId, to).ifPresent(m -> {
                throw AttendanceException.conflict(m);
            });
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (store.end(enterCd, policyId, new PolicyEnd(to, reason, user.loginId(), now)) == 0) {
            throw AttendanceException.conflict("이미 종료된 정책이에요");
        }
        store.insertLog(enterCd, policyId, "END", rows.get(rows.size() - 1).name(), first.defaultPolicy(), to, reason,
                user.loginId(), now);
        return find(enterCd, policyId);
    }

    /**
     * 아직 한 번도 적용되지 않은 정책(모든 내용 행의 적용 시작일 > 오늘) 완전 삭제(#310). 삭제 사실은 기록에 남긴다.
     * 이미 적용된 적이 있으면 409(종료로 끝낸다). 기본 정책은 처음 적용 시작일 기준으로 {@link #end}와 같은 점검.
     */
    @Transactional
    public void delete(AuthUser user, long policyId) {
        String enterCd = user.enterCd();
        policyRows(enterCd, policyId);
        periods.lockAttendancePolicyBoundary(enterCd);
        store.lock(enterCd, policyId);
        List<VersionRow> rows = policyRows(enterCd, policyId);
        VersionRow first = rows.get(0);
        if (!first.effectiveFrom().isAfter(LocalDate.now(clock))) {
            throw AttendanceException.conflict("이미 적용된 적이 있는 정책은 지울 수 없어요. 종료일을 정해 끝내 주세요");
        }
        if (first.defaultPolicy()) {
            defaultEndBlock(enterCd, policyId, first.effectiveFrom()).ifPresent(m -> {
                throw AttendanceException.conflict(m);
            });
        }
        store.insertLog(enterCd, policyId, "DELETE", rows.get(rows.size() - 1).name(), first.defaultPolicy(), null,
                null, user.loginId(), LocalDateTime.now(clock));
        store.delete(enterCd, policyId);
    }

    /** 기본 정책을 date 부터 빼면 안 되는 이유. 다른 정책이 없거나, 남은 정책 어디에도 안 걸리는 재직 사원이 있음. */
    private Optional<String> defaultEndBlock(String enterCd, long policyId, LocalDate date) {
        boolean others = byPolicy(store.versions(enterCd)).values().stream().map(r -> r.get(0))
                .anyMatch(p -> p.policyId() != policyId
                        && (p.end() == null || p.end().effectiveTo().isAfter(date)));
        if (!others) {
            return Optional.of("정책이 하나뿐이라 기본 정책을 지울 수 없어요. 다른 정책을 먼저 만들어 주세요");
        }
        int n = uncoveredIds(enterCd, date, policyId).size();
        return n == 0 ? Optional.empty()
                : Optional.of(date + " 기준으로 남은 정책 어디에도 안 걸리는 재직 사원이 " + n
                        + "명 있어 기본 정책을 지울 수 없어요. 그 사원들이 걸리는 정책을 먼저 만들어 주세요");
    }

    /** 기존 정책의 변경: 새 적용 시작일 행. 같은 시작일 행이 이미 있으면 409. 종료된 정책도 409. */
    @Transactional
    public PolicyView change(AuthUser user, long policyId, PolicyRequest req) {
        String enterCd = user.enterCd();
        boolean isDefault = store.isDefault(enterCd, policyId)
                .orElseThrow(() -> AttendanceException.notFound("정책을 찾을 수 없어요"));
        periods.lockAttendancePolicyBoundary(enterCd);
        store.lock(enterCd, policyId);
        List<VersionRow> existing = byPolicy(store.versions(enterCd)).get(policyId);
        if (existing != null && existing.get(0).end() != null) {
            throw AttendanceException.conflict("종료된 정책은 바꿀 수 없어요");
        }
        VersionRow row = validate(enterCd, req, isDefault);
        if (isDefault) {
            requireAfterPreviousDefaultEnd(store.versions(enterCd), policyId, row);
        }
        requireUniquePriority(enterCd, policyId, row);
        if (store.hasVersion(enterCd, policyId, row.effectiveFrom())) {
            throw AttendanceException.conflict(row.effectiveFrom() + " 부터 적용하는 변경이 이미 있어요");
        }
        store.insertVersion(enterCd, withId(row, policyId, user.loginId()));
        return find(enterCd, policyId);
    }

    private PolicyView find(String enterCd, long policyId) {
        return list(enterCd).policies().stream().filter(p -> p.policyId() == policyId).findFirst()
                .orElseThrow(() -> AttendanceException.notFound("정책을 찾을 수 없어요"));
    }

    /** 마감된 근태 월 다음 달 1일. 마감 없으면 null(제한 없음). */
    LocalDate minEffectiveFrom(String enterCd) {
        return periods.latestLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH)
                .map(m -> m.plusMonths(1).atDay(1)).orElse(null);
    }

    private VersionRow validate(String enterCd, PolicyRequest req, boolean isDefault) {
        if (req == null) {
            throw AttendanceException.badRequest("요청 내용이 없어요");
        }
        String name = req.name() == null ? "" : req.name().trim();
        if (name.isEmpty() || name.length() > 100) {
            throw AttendanceException.badRequest("정책명은 1~100자로 적어 주세요");
        }
        if (req.effectiveFrom() == null) {
            throw AttendanceException.badRequest("적용 시작일을 골라 주세요");
        }
        LocalDate min = minEffectiveFrom(enterCd);
        if (min != null && req.effectiveFrom().isBefore(min)) {
            throw AttendanceException.badRequest("적용 시작일은 마감된 근태 월 이전으로 둘 수 없어요. "
                    + min + " 이후로 골라 주세요");
        }
        if (req.recordMode() == null) {
            throw AttendanceException.badRequest("실적 방식(간주·타각)을 골라 주세요");
        }
        boolean punch = req.recordMode() == RecordMode.PUNCH;
        // 간주 정책에 켜 둔 값은 저장하되 쓰이지 않는다(VersionView.mobileGpsPunch 가 타각 정책만 본다)
        boolean mobileGps = Boolean.TRUE.equals(req.mobileGps());
        // #73 사람 답변(2026-12-12): 반경 밖 허용 여부·정확도 기준은 정책마다 고른다(기본: 허용, 100m).
        boolean gpsOutsideAllowed = req.gpsOutsideAllowed() == null || req.gpsOutsideAllowed();
        int gpsAccuracyLimit = req.gpsAccuracyLimitM() == null ? DEFAULT_GPS_ACCURACY_LIMIT_M : req.gpsAccuracyLimitM();
        if (gpsAccuracyLimit < MIN_GPS_ACCURACY_LIMIT_M || gpsAccuracyLimit > MAX_GPS_ACCURACY_LIMIT_M) {
            throw AttendanceException.badRequest("정확도 기준은 " + MIN_GPS_ACCURACY_LIMIT_M + "~"
                    + MAX_GPS_ACCURACY_LIMIT_M + "m 로 적어 주세요");
        }
        boolean lateAuto = Boolean.TRUE.equals(req.lateAuto());
        boolean earlyAuto = Boolean.TRUE.equals(req.earlyLeaveAuto());
        if (punch && req.missingPunch() == null) {
            throw AttendanceException.badRequest("타각 정책은 미타각 처리를 골라 주세요");
        }
        if (!punch && (req.missingPunch() != null || lateAuto || earlyAuto)) {
            throw AttendanceException.badRequest("간주 정책에는 미타각 처리·지각·조퇴 자동 판정을 쓸 수 없어요");
        }
        // #313 저장소 주인 결정(2026-12-11): 타각 즉시 집계는 타각 정책만(간주 정책은 출퇴근 기록으로 집계하지 않음)
        boolean aggregateOnPunch = Boolean.TRUE.equals(req.aggregateOnPunch());
        if (!punch && aggregateOnPunch) {
            throw AttendanceException.badRequest("간주 정책에는 타각 시 바로 개인 집계를 쓸 수 없어요");
        }
        int lateGrace = grace(lateAuto, req.lateGraceMinutes(), "지각");
        int earlyGrace = grace(earlyAuto, req.earlyLeaveGraceMinutes(), "조퇴");
        boolean active = req.active() == null || req.active();
        Integer priority = null;
        String targetJson = null;
        if (isDefault) {
            if (req.priority() != null || req.target() != null) {
                throw AttendanceException.badRequest("기본 정책에는 우선순위·적용 대상을 두지 않아요");
            }
            if (!active) {
                throw AttendanceException.badRequest("기본 정책은 끌 수 없어요");
            }
        } else {
            if (req.priority() == null || req.priority() < 1 || req.priority() > MAX_PRIORITY) {
                throw AttendanceException.badRequest("우선순위는 1~" + MAX_PRIORITY + " 사이로 적어 주세요");
            }
            priority = req.priority();
            if (req.target() != null) {
                try {
                    targetJson = targets.toJson(enterCd, req.target());
                } catch (TargetRuleException e) {
                    throw AttendanceException.badRequest(e.getMessage());
                }
            }
        }
        String reason = reason(req.changeReason());
        return new VersionRow(0, isDefault, req.effectiveFrom(), name, priority, targetJson, req.recordMode().name(),
                punch ? req.missingPunch().name() : null, lateAuto, lateGrace, earlyAuto, earlyGrace,
                mobileGps, active, reason, null, null, null, gpsOutsideAllowed, gpsAccuracyLimit, aggregateOnPunch);
    }

    private static String reason(String raw) {
        String reason = raw == null || raw.isBlank() ? null : raw.trim();
        if (reason != null && reason.length() > 300) {
            throw AttendanceException.badRequest("변경 사유는 300자까지 적을 수 있어요");
        }
        return reason;
    }

    private static int grace(boolean auto, Integer minutes, String label) {
        if (!auto) {
            return 0;
        }
        int m = minutes == null ? 0 : minutes;
        if (m < 0 || m > MAX_GRACE_MINUTES) {
            throw AttendanceException.badRequest(label + " 허용 분은 0~" + MAX_GRACE_MINUTES + "분으로 적어 주세요");
        }
        return m;
    }

    private VersionRow withId(VersionRow r, long policyId, String by) {
        return new VersionRow(policyId, r.defaultPolicy(), r.effectiveFrom(), r.name(), r.priority(), r.targetRule(),
                r.recordMode(), r.missingPunch(), r.lateAuto(), r.lateGraceMinutes(), r.earlyLeaveAuto(),
                r.earlyLeaveGraceMinutes(), r.mobileGps(), r.active(), r.changeReason(), by, LocalDateTime.now(clock),
                null, r.gpsOutsideAllowed(), r.gpsAccuracyLimitM(), r.aggregateOnPunch());
    }

    // ------------------------------------------------------------------ 내부

    /** 정책 하나의 내용 행(적용 시작일 순). 없거나 다른 법인 정책이면 404. */
    private List<VersionRow> policyRows(String enterCd, long policyId) {
        List<VersionRow> rows = byPolicy(store.versions(enterCd)).get(policyId);
        if (rows == null || rows.isEmpty()) {
            throw AttendanceException.notFound("정책을 찾을 수 없어요");
        }
        return rows;
    }

    /**
     * 기준일에 어느 정책도 받지 못하는 재직 사원 ID(exclude 정책은 없는 것으로 본다). 그날 적용되는 기본 정책이
     * 남아 있으면 모두 받으므로 빈 목록.
     */
    private List<Long> uncoveredIds(String enterCd, LocalDate d, Long exclude) {
        List<VersionRow> candidates = new ArrayList<>();
        for (List<VersionRow> rows : byPolicy(store.versions(enterCd)).values()) {
            if (exclude != null && rows.get(0).policyId() == exclude) {
                continue;
            }
            VersionRow at = at(rows, d);
            if (at == null || !at.active()) {
                continue;
            }
            if (at.defaultPolicy()) {
                return List.of();
            }
            candidates.add(at);
        }
        Set<Long> rest = new LinkedHashSet<>(targets.targets(enterCd, ALL_ACTIVE_EMPLOYEES, d));
        for (VersionRow v : candidates) {
            if (rest.isEmpty()) {
                break;
            }
            TargetRule rule = v.targetRule() == null ? ALL_ACTIVE_EMPLOYEES : targets.fromJson(v.targetRule());
            targets.targets(enterCd, rule, d).forEach(rest::remove);
        }
        return new ArrayList<>(rest);
    }

    /** 사번 순 앞 {@value #SHADOW_LIMIT}명(사번·이름·기준일 소속)과 총 인원. */
    private Uncovered uncoveredView(String enterCd, LocalDate d, List<Long> ids) {
        if (ids.isEmpty()) {
            return new Uncovered(d, 0, List.of());
        }
        List<Employee> found = employees.findByEnterCdAndEmpIdIn(enterCd, ids).stream()
                .sorted(Comparator.comparing(Employee::getEmpNo, Comparator.nullsLast(Comparator.naturalOrder())))
                .limit(SHADOW_LIMIT).toList();
        Map<Long, String> deptNames = depts.findEffectiveOn(enterCd, d).stream()
                .collect(Collectors.toMap(OrgDeptHist::getDeptId, OrgDeptHist::getDeptName, (a, b) -> a));
        Map<Long, AssignmentView> assignments = appointments.assignmentsOn(enterCd, d);
        List<UncoveredPerson> people = found.stream().map(e -> new UncoveredPerson(e.getEmpId(), e.getEmpNo(),
                e.getName(), Optional.ofNullable(assignments.get(e.getEmpId())).map(AssignmentView::deptId)
                        .map(deptNames::get).orElse(null))).toList();
        return new Uncovered(d, ids.size(), people);
    }

    private static Map<Long, List<VersionRow>> byPolicy(List<VersionRow> rows) {
        Map<Long, List<VersionRow>> out = new LinkedHashMap<>();
        for (VersionRow r : rows) {
            out.computeIfAbsent(r.policyId(), k -> new ArrayList<>()).add(r);
        }
        out.values().forEach(l -> l.sort(Comparator.comparing(VersionRow::effectiveFrom)));
        return out;
    }

    /**
     * 적용 시작일 순 행 중 기준일에 적용되는 행(시작일 <= 기준일인 가장 늦은 행). 없거나 정책 종료일 이후면 null
     * (#310: 종료일부터 적용 안 함, 그 전 날짜는 그대로 적용).
     */
    static VersionRow at(List<VersionRow> sorted, LocalDate date) {
        VersionRow found = null;
        for (VersionRow r : sorted) {
            if (r.end() != null && !date.isBefore(r.end().effectiveTo())) {
                return null;
            }
            if (!r.effectiveFrom().isAfter(date)) {
                found = r;
            }
        }
        return found;
    }

    private VersionView view(VersionRow r) {
        return new VersionView(r.effectiveFrom(), r.name(), r.priority(),
                r.targetRule() == null ? null : targets.fromJson(r.targetRule()), RecordMode.valueOf(r.recordMode()),
                r.missingPunch() == null ? null : MissingPunch.valueOf(r.missingPunch()), r.lateAuto(),
                r.lateGraceMinutes(), r.earlyLeaveAuto(), r.earlyLeaveGraceMinutes(), r.mobileGps(), r.active(),
                r.changeReason(), r.createdBy(), r.createdAt(), r.gpsOutsideAllowed(), r.gpsAccuracyLimitM(),
                r.aggregateOnPunch());
    }
}
