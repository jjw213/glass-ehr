package com.glassehr.attendance;

import com.glassehr.attendance.WorkPatternDtos.AssignRequest;
import com.glassehr.attendance.WorkPatternDtos.AssignmentView;
import com.glassehr.attendance.WorkPatternDtos.WorkPatternRequest;
import com.glassehr.attendance.WorkPatternDtos.WorkPatternView;
import com.glassehr.employee.Employee;
import com.glassehr.code.CodeDtos.UsagePage;
import com.glassehr.code.CodeDtos.UsageSummary;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.setting.SettingReferences;
import com.glassehr.setting.SettingUsageService;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근무유형 관리와 사원별 배정 이력(#25, docs/work-pattern-design.md).
 *
 * <ul>
 *   <li>근무유형 저장 시: 서울 기준 오늘 적용되는 legal_rate 값으로 1일·1주 한도(근로기준법 제50조), 휴게(제54조),
 *       주휴일(제55조 제1항)을 검사한다. 위반이 있으면 저장하지 않는다(422).</li>
 *   <li>배정 시: 배정 적용 시작일에 적용되는 legal_rate 값으로 같은 검사를 다시 한다(과거·미래 날짜 배정 대비).</li>
 *   <li>배정에 쓰인 근무유형은 시각·휴게·요일 구분을 바꿀 수 없다. 이름·사용 여부·비고만 바꾼다.</li>
 *   <li>배정 이력은 추가로만 쌓는다. 새 배정은 마지막 배정 시작일 뒤여야 하고, 마지막 배정을 새 시작일로 닫는다.</li>
 * </ul>
 */
@Service
public class WorkPatternService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final WorkPatternRepository patterns;
    private final EmpWorkPatternRepository assignments;
    private final EmployeeRepository employees;
    private final WorkPatternLegalLimits limits;
    private final WorkerTypeService workerTypes;
    private final SettingUsageService usages;
    private final Clock clock;

    @Autowired
    public WorkPatternService(WorkPatternRepository patterns, EmpWorkPatternRepository assignments,
            EmployeeRepository employees, WorkPatternLegalLimits limits, WorkerTypeService workerTypes,
            SettingUsageService usages) {
        this(patterns, assignments, employees, limits, workerTypes, usages, Clock.system(SEOUL));
    }

    WorkPatternService(WorkPatternRepository patterns, EmpWorkPatternRepository assignments,
            EmployeeRepository employees, WorkPatternLegalLimits limits, WorkerTypeService workerTypes,
            SettingUsageService usages, Clock clock) {
        this.patterns = patterns;
        this.assignments = assignments;
        this.employees = employees;
        this.limits = limits;
        this.workerTypes = workerTypes;
        this.usages = usages;
        this.clock = clock;
    }

    public LocalDate today() {
        return LocalDate.now(clock.withZone(SEOUL));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(SEOUL));
    }

    @Transactional(readOnly = true)
    public List<WorkPatternView> list(String enterCd) {
        return patterns.findByEnterCdOrderByPatternCodeAsc(enterCd).stream()
                .map(p -> WorkPatternView.of(p, assignments.existsByEnterCdAndPatternId(enterCd, p.getPatternId())))
                .toList();
    }

    /** 저장하지 않고 검사만 한다(화면 미리보기). 기준일은 오늘. */
    @Transactional(readOnly = true)
    public WorkPatternRules.Result check(WorkPatternRules.Spec spec) {
        return evaluate(spec, today());
    }

    @Transactional
    /** enterCd: 세션의 현재 법인. 근무유형 코드는 법인 안에서만 유일하다(#125). */
    public WorkPatternView create(String enterCd, WorkPatternRequest req) {
        if (patterns.existsByEnterCdAndPatternCode(enterCd, req.patternCode())) {
            throw AttendanceException.conflict("이미 있는 근무유형 코드예요: " + req.patternCode());
        }
        WorkPatternRules.Result r = requireValid(req.spec(), today());
        // 적용 근로자 유형: 1주 소정근로시간으로 계산(근로기준법 제2조 제1항 제9호, 제18조 제3항, #158)
        WorkerType type = req.usesFullTimeBaseline() ? WorkerType.FULL_TIME
                : workerTypes.classifyPattern(enterCd, null, r.weeklyContractMinutes(), today());
        WorkPattern p = new WorkPattern(enterCd, req.patternCode(), req.patternName().strip(), req.spec(), r, type,
                req.usesFullTimeBaseline(), req.active() == null || req.active(), blankToNull(req.note()), now());
        p.changeWeekStartDow(req.weekStartDow());
        WorkPattern saved = patterns.save(p);
        if (saved.isFullTimeBaseline()) {
            reclassifyPatterns(enterCd);
        }
        return WorkPatternView.of(saved, false);
    }

    /** 다른 법인 근무유형은 404(존재 여부를 드러내지 않는다, #125). */
    @Transactional
    public WorkPatternView update(String enterCd, long patternId, WorkPatternRequest req) {
        WorkPattern p = patterns.findForUpdate(enterCd, patternId)
                .orElseThrow(() -> AttendanceException.notFound("근무유형이 없어요: " + patternId));
        if (!p.getPatternCode().equals(req.patternCode())) {
            throw AttendanceException.badRequest("근무유형 코드는 바꿀 수 없어요");
        }
        boolean assigned = assignments.existsByEnterCdAndPatternId(enterCd, patternId);
        boolean fullTimeBaseline = req.fullTimeBaseline() == null
                ? p.isFullTimeBaseline() : req.usesFullTimeBaseline();
        boolean specChanged = !p.spec().equals(req.spec());
        if (specChanged) {
            if (assigned) {
                throw AttendanceException.conflict(
                        "사원에게 배정된 근무유형은 시각·휴게·요일을 바꿀 수 없어요. 새 근무유형을 만들어 다시 배정해 주세요");
            }
            WorkPatternRules.Result r = requireValid(req.spec(), today());
            p.applySpec(req.spec(), r);
        }
        if (!java.util.Objects.equals(p.getWeekStartDow(), req.weekStartDow())) {
            // 근무유형의 시작 요일에는 적용시작일 이력이 없다. 배정된 유형을 바꾸면 지난 주 경계까지 바뀌므로(#355)
            // 새 근무유형을 만들어 적용 시작일로 다시 배정하게 한다 — 그 주는 바뀌기 전 경계를 끝까지 쓴다(WeekBoundary).
            if (assigned) {
                throw AttendanceException.conflict(
                        "사원에게 배정된 근무유형은 1주 시작 요일을 바꿀 수 없어요. 새 근무유형을 만들어 다시 배정해 주세요");
            }
            p.changeWeekStartDow(req.weekStartDow());
        }
        boolean baselineChanged = p.isFullTimeBaseline() != fullTimeBaseline;
        if (specChanged || baselineChanged) {
            p.changeWorkerType(fullTimeBaseline ? WorkerType.FULL_TIME
                    : workerTypes.classifyPattern(enterCd, patternId, p.getWeeklyContractMinutes(), today()));
        }
        p.changeFullTimeBaseline(fullTimeBaseline);
        if (baselineChanged) {
            reclassifyPatterns(enterCd);
        }
        p.rename(req.patternName().strip(), req.active() == null || req.active(), blankToNull(req.note()), now());
        return WorkPatternView.of(p, assigned);
    }

    /**
     * 근무유형 삭제(docs/common-parts-design.md 7.1, #223). 어디서도 참조하지 않을 때만 지우고, 배정·집계·
     * 단축 신청·근무 정책이 참조하면 409 + 사용처 건수. 사용 안 함으로 바꾸면 새 배정에서만 빠진다.
     */
    @Transactional
    public void delete(String enterCd, long patternId) {
        WorkPattern p = patterns.findForUpdate(enterCd, patternId)
                .orElseThrow(() -> AttendanceException.notFound("근무유형이 없어요: " + patternId));
        usages.inUseMessage(enterCd, SettingReferences.WORK_PATTERN, patternId).ifPresent(m -> {
            throw AttendanceException.conflict(m);
        });
        boolean baselineDeleted = p.isFullTimeBaseline();
        patterns.delete(p);
        if (baselineDeleted) {
            // 삭제된 기준이 WorkerTypeService의 기준 조회에서 제외된 뒤 나머지 유형을 다시 판정한다.
            patterns.flush();
            reclassifyPatterns(enterCd);
        }
    }

    /** 사용처 요약(테이블별 건수). 다른 법인 근무유형은 404. */
    @Transactional(readOnly = true)
    public UsageSummary usages(String enterCd, long patternId, boolean rowsVisible) {
        requirePattern(enterCd, patternId);
        return usages.summary(enterCd, SettingReferences.WORK_PATTERN, patternId, rowsVisible);
    }

    /** 사용처 행 목록. 호출하는 쪽이 사원 조회 권한(EMP_READ_ALL)을 확인한다. */
    @Transactional(readOnly = true)
    public UsagePage usageRows(String enterCd, long patternId, String table, int page) {
        requirePattern(enterCd, patternId);
        try {
            return usages.rows(enterCd, SettingReferences.WORK_PATTERN, patternId, table, page)
                    .orElseThrow(() -> AttendanceException.badRequest("근무유형을 참조하지 않는 테이블이에요: " + table));
        } catch (IllegalArgumentException e) {
            throw AttendanceException.badRequest(e.getMessage());
        }
    }

    private void requirePattern(String enterCd, long patternId) {
        patterns.findByEnterCdAndPatternId(enterCd, patternId)
                .orElseThrow(() -> AttendanceException.notFound("근무유형이 없어요: " + patternId));
    }

    /** 통상근로자 비교 기준이 바뀌면 같은 법인의 저장된 판정도 현재 기준으로 맞춘다. */
    private void reclassifyPatterns(String enterCd) {
        for (WorkPattern pattern : patterns.findByEnterCdOrderByPatternCodeAsc(enterCd)) {
            pattern.changeWorkerType(pattern.isFullTimeBaseline() ? WorkerType.FULL_TIME
                    : workerTypes.classifyPattern(enterCd, pattern.getPatternId(),
                            pattern.getWeeklyContractMinutes(), today()));
        }
    }

    @Transactional(readOnly = true)
    public List<AssignmentView> history(String enterCd, long empId) {
        if (employees.findByEnterCdAndEmpId(enterCd, empId).isEmpty()) {
            throw AttendanceException.notFound("사원이 없어요: " + empId);
        }
        return views(assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(enterCd, empId));
    }

    /** 기준일에 적용되는 배정. 없으면 빈 값. */
    @Transactional(readOnly = true)
    public Optional<AssignmentView> effective(String enterCd, long empId, LocalDate date) {
        return history(enterCd, empId).stream()
                .filter(a -> !a.validFrom().isAfter(date) && (a.validTo() == null || date.isBefore(a.validTo())))
                .findFirst();
    }

    @Transactional
    /** 사원·근무유형 모두 enterCd 법인의 것만 인정한다. 다른 법인 ID 는 404(#125). */
    public AssignmentView assign(String enterCd, long empId, AssignRequest req, String actorId) {
        Objects.requireNonNull(req.validFrom(), "validFrom");
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + empId));
        LocalDate from = req.validFrom();
        if (from.isBefore(e.getHireDate())) {
            throw AttendanceException.badRequest("적용 시작일이 입사일(" + e.getHireDate() + ")보다 빨라요");
        }
        // 퇴직일 당일까지는 재직으로 본다(EmployeeRepository 와 같은 기준).
        if (e.getRetireDate() != null && from.isAfter(e.getRetireDate())) {
            throw AttendanceException.badRequest("적용 시작일이 퇴직일(" + e.getRetireDate() + ") 뒤예요");
        }
        WorkPattern p = patterns.findForUpdate(enterCd, req.patternId())
                .orElseThrow(() -> AttendanceException.notFound("근무유형이 없어요: " + req.patternId()));
        if (!p.isActive()) {
            throw AttendanceException.badRequest("사용 중지된 근무유형은 배정할 수 없어요: " + p.getPatternCode());
        }
        requireValid(p.spec(), from);

        List<EmpWorkPattern> rows = assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(enterCd, empId);
        if (!rows.isEmpty()) {
            EmpWorkPattern last = rows.get(rows.size() - 1);
            if (!from.isAfter(last.getValidFrom())) {
                throw AttendanceException.badRequest("적용 시작일은 마지막 배정 시작일(" + last.getValidFrom()
                        + ") 뒤여야 해요. 이력은 추가로만 쌓아요");
            }
            if (last.getValidTo() == null || last.getValidTo().isAfter(from)) {
                last.closeAt(from);
            }
        }
        EmpWorkPattern saved = assignments.save(new EmpWorkPattern(enterCd, empId, p.getPatternId(), from,
                blankToNull(req.reason()), actorId, now()));
        return view(saved, p);
    }

    /**
     * 같은 날 시작하는 후속 배정을 위해 가장 최근의 예정 배정을 바꾼다.
     * 가족휴직 서비스가 직전 단축 종료 시 만든 복원 배정만 그 ID를 지정해 호출한다.
     */
    @Transactional
    public AssignmentView replaceLatest(String enterCd, long empId, long assignId, AssignRequest req) {
        Objects.requireNonNull(req.validFrom(), "validFrom");
        employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요: " + empId));
        WorkPattern p = patterns.findForUpdate(enterCd, req.patternId())
                .orElseThrow(() -> AttendanceException.notFound("근무유형이 없어요: " + req.patternId()));
        if (!p.isActive()) {
            throw AttendanceException.badRequest("사용 중지된 근무유형은 배정할 수 없어요: " + p.getPatternCode());
        }
        requireValid(p.spec(), req.validFrom());
        List<EmpWorkPattern> rows = assignments.findByEnterCdAndEmpIdOrderByValidFromAsc(enterCd, empId);
        if (rows.isEmpty()) {
            throw AttendanceException.notFound("바꿀 근무유형 배정이 없어요: " + assignId);
        }
        EmpWorkPattern latest = rows.get(rows.size() - 1);
        if (!Objects.equals(latest.getAssignId(), assignId) || !latest.getValidFrom().equals(req.validFrom())) {
            throw AttendanceException.badRequest("가장 최근 배정만 같은 적용 시작일에 바꿀 수 있어요");
        }
        latest.replacePattern(p.getPatternId());
        return view(latest, p);
    }

    private WorkPatternRules.Result evaluate(WorkPatternRules.Spec spec, LocalDate asOf) {
        List<WorkPatternRules.Violation> structure = WorkPatternRules.checkStructure(spec);
        if (!structure.isEmpty()) {
            // 형식 오류는 기준값 없이도 알려 준다.
            return new WorkPatternRules.Result(0, 0, structure);
        }
        return WorkPatternRules.check(spec, limits.asOf(asOf));
    }

    private WorkPatternRules.Result requireValid(WorkPatternRules.Spec spec, LocalDate asOf) {
        WorkPatternRules.Result r = evaluate(spec, asOf);
        if (!r.ok()) {
            throw AttendanceException.rejected(r.violations());
        }
        return r;
    }

    private List<AssignmentView> views(List<EmpWorkPattern> rows) {
        Map<Long, WorkPattern> cache = new HashMap<>();
        return rows.stream().map(a -> view(a, cache.computeIfAbsent(a.getPatternId(),
                id -> patterns.findByEnterCdAndPatternId(a.getEnterCd(), id).orElseThrow()))).toList();
    }

    private static AssignmentView view(EmpWorkPattern a, WorkPattern p) {
        return new AssignmentView(a.getAssignId() == null ? 0 : a.getAssignId(), a.getEmpId(), p.getPatternId(),
                p.getPatternCode(), p.getPatternName(), a.getValidFrom(), a.getValidTo(), a.getAssignReason());
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
