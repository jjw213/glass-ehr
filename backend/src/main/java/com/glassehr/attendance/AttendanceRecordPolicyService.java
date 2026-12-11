package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceRecordPolicyStore.VersionRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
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
 *       대상자 조건에 처음 걸리는 정책, 어디에도 안 걸리면 기본 정책.</li>
 * </ul>
 * 설정 저장·조회까지다. 일별 실적 판정 반영은 다음 이슈(일별 근무 실적 생성). 법령 수치 없음(회사 운영 설정).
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
    /** 겹침 명단에 보여 줄 최대 인원(정책마다). */
    static final int SHADOW_LIMIT = 50;
    /** 저장 전 미리보기의 새 정책 ID 자리(같은 우선순위면 가장 나중에 만든 정책으로 본다). */
    static final long NEW_POLICY_ID = Long.MAX_VALUE;

    private final AttendanceRecordPolicyStore store;
    private final TargetEvaluator targets;
    private final WorkPeriodGuard periods;
    private final EmployeeRepository employees;
    private final Clock clock;

    @Autowired
    public AttendanceRecordPolicyService(AttendanceRecordPolicyStore store, TargetEvaluator targets,
            WorkPeriodGuard periods, EmployeeRepository employees) {
        this(store, targets, periods, employees, Clock.system(PunchDtos.SEOUL));
    }

    AttendanceRecordPolicyService(AttendanceRecordPolicyStore store, TargetEvaluator targets, WorkPeriodGuard periods,
            EmployeeRepository employees, Clock clock) {
        this.store = store;
        this.targets = targets;
        this.periods = periods;
        this.employees = employees;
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
            String changeReason) {
    }

    public record VersionView(LocalDate effectiveFrom, String name, Integer priority, TargetRule target,
            RecordMode recordMode, MissingPunch missingPunch, boolean lateAuto, int lateGraceMinutes,
            boolean earlyLeaveAuto, int earlyLeaveGraceMinutes, boolean mobileGps, boolean active, String changeReason,
            String createdBy, LocalDateTime createdAt) {
    }

    /** current = 오늘 적용 중인 행(아직 시작 전이면 null), versions = 적용 시작일 순 전체 이력. */
    public record PolicyView(long policyId, boolean defaultPolicy, VersionView current, List<VersionView> versions) {
    }

    /** minEffectiveFrom = 지금 고를 수 있는 가장 이른 적용 시작일(마감된 근태 월 다음 달 1일, 마감 없으면 null). */
    public record PolicyList(LocalDate today, LocalDate minEffectiveFrom, List<PolicyView> policies) {
    }

    /** 사원의 기준일 적용 정책. defaultPolicy = 어느 정책에도 안 걸려 기본 정책을 씀. */
    public record Applied(long empId, LocalDate date, long policyId, boolean defaultPolicy, VersionView version) {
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

    /** 미리보기 요청. policyId = 바꾸려는 정책(새 정책이면 null), draft = 저장할 내용(없으면 지금 정책 그대로). */
    public record CoverageRequest(LocalDate date, Long policyId, PolicyRequest draft) {
    }

    // ------------------------------------------------------------------ 조회

    @Transactional(readOnly = true)
    public PolicyList list(String enterCd) {
        LocalDate today = LocalDate.now(clock);
        List<PolicyView> out = new ArrayList<>();
        for (List<VersionRow> rows : byPolicy(store.versions(enterCd)).values()) {
            VersionRow at = at(rows, today);
            out.add(new PolicyView(rows.get(0).policyId(), rows.get(0).defaultPolicy(), at == null ? null : view(at),
                    rows.stream().map(this::view).toList()));
        }
        // 화면 순서: 기본 정책 맨 끝, 나머지는 오늘(없으면 첫 행) 우선순위 순
        out.sort(Comparator.comparing(PolicyView::defaultPolicy)
                .thenComparing(p -> sortPriority(p), Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(PolicyView::policyId));
        return new PolicyList(today, minEffectiveFrom(enterCd), out);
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
        List<VersionRow> candidates = new ArrayList<>();
        VersionRow fallback = null;
        for (List<VersionRow> rows : byPolicy(store.versions(enterCd)).values()) {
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
                return new Applied(empId, d, v.policyId(), false, view(v));
            }
        }
        if (fallback == null) {
            throw AttendanceException.conflict(d + " 에 적용되는 기본 정책이 없어요");
        }
        return new Applied(empId, d, fallback.policyId(), true, view(fallback));
    }

    /**
     * 기준일 정책별 인원과 겹침. 판정 순서는 {@link #resolve}와 같다(우선순위 작은 값 먼저, 같으면 정책 ID, 처음 걸린 정책 하나).
     * draft 가 있으면 저장하지 않고 그 내용으로 바꿔 계산한다(저장 전 미리보기). 기준일이 없으면 draft 시작일과 오늘 중 늦은 날.
     */
    @Transactional(readOnly = true)
    public Coverage coverage(String enterCd, CoverageRequest req) {
        LocalDate today = LocalDate.now(clock);
        CoverageRequest r = req == null ? new CoverageRequest(null, null, null) : req;
        VersionRow draft = null;
        List<String> warnings = new ArrayList<>();
        if (r.draft() != null) {
            boolean isDefault = r.policyId() != null && store.isDefault(enterCd, r.policyId())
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
            rows.stream().filter(x -> x.effectiveFrom().isAfter(row.effectiveFrom())).forEach(check::add);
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
        long id = store.insertPolicy(enterCd, user.loginId());
        store.insertVersion(enterCd, withId(row, id, user.loginId()));
        return find(enterCd, id);
    }

    /** 기존 정책의 변경: 새 적용 시작일 행. 같은 시작일 행이 이미 있으면 409. */
    @Transactional
    public PolicyView change(AuthUser user, long policyId, PolicyRequest req) {
        String enterCd = user.enterCd();
        boolean isDefault = store.isDefault(enterCd, policyId)
                .orElseThrow(() -> AttendanceException.notFound("정책을 찾을 수 없어요"));
        periods.lockAttendancePolicyBoundary(enterCd);
        store.lock(enterCd, policyId);
        VersionRow row = validate(enterCd, req, isDefault);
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
        boolean lateAuto = Boolean.TRUE.equals(req.lateAuto());
        boolean earlyAuto = Boolean.TRUE.equals(req.earlyLeaveAuto());
        if (punch && req.missingPunch() == null) {
            throw AttendanceException.badRequest("타각 정책은 미타각 처리를 골라 주세요");
        }
        if (!punch && (req.missingPunch() != null || lateAuto || earlyAuto)) {
            throw AttendanceException.badRequest("간주 정책에는 미타각 처리·지각·조퇴 자동 판정을 쓸 수 없어요");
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
        String reason = req.changeReason() == null || req.changeReason().isBlank() ? null : req.changeReason().trim();
        if (reason != null && reason.length() > 300) {
            throw AttendanceException.badRequest("변경 사유는 300자까지 적을 수 있어요");
        }
        return new VersionRow(0, isDefault, req.effectiveFrom(), name, priority, targetJson, req.recordMode().name(),
                punch ? req.missingPunch().name() : null, lateAuto, lateGrace, earlyAuto, earlyGrace,
                Boolean.TRUE.equals(req.mobileGps()), active, reason, null, null);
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
                r.earlyLeaveGraceMinutes(), r.mobileGps(), r.active(), r.changeReason(), by, LocalDateTime.now(clock));
    }

    // ------------------------------------------------------------------ 내부

    private static Map<Long, List<VersionRow>> byPolicy(List<VersionRow> rows) {
        Map<Long, List<VersionRow>> out = new LinkedHashMap<>();
        for (VersionRow r : rows) {
            out.computeIfAbsent(r.policyId(), k -> new ArrayList<>()).add(r);
        }
        out.values().forEach(l -> l.sort(Comparator.comparing(VersionRow::effectiveFrom)));
        return out;
    }

    /** 적용 시작일 순 행 중 기준일에 적용되는 행(시작일 <= 기준일인 가장 늦은 행). 없으면 null. */
    static VersionRow at(List<VersionRow> sorted, LocalDate date) {
        VersionRow found = null;
        for (VersionRow r : sorted) {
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
                r.changeReason(), r.createdBy(), r.createdAt());
    }
}
