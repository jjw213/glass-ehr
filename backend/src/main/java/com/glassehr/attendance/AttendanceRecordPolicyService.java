package com.glassehr.attendance;

import com.glassehr.attendance.AttendanceRecordPolicyStore.VersionRow;
import com.glassehr.auth.AuthUser;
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
import java.util.List;
import java.util.Map;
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
        VersionRow v = pick(enterCd, empId, d, byPolicy(store.versions(enterCd)));
        if (v == null) {
            throw AttendanceException.conflict(d + " 에 적용되는 기본 정책이 없어요");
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

    // ------------------------------------------------------------------ 저장

    /** 기본이 아닌 새 정책. */
    @Transactional
    public PolicyView create(AuthUser user, PolicyRequest req) {
        String enterCd = user.enterCd();
        periods.lockAttendancePolicyBoundary(enterCd);
        VersionRow row = validate(enterCd, req, false);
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
