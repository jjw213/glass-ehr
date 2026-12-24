package com.glassehr.target;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.appointment.EmpStatus;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.BizSiteRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDept;
import com.glassehr.org.OrgDeptHist;
import com.glassehr.org.OrgDeptHistRepository;
import com.glassehr.org.OrgDeptRepository;
import com.glassehr.target.TargetRule.Group;
import com.glassehr.target.TargetRule.Op;
import com.glassehr.target.TargetRule.Rule;
import java.time.LocalDate;
import java.time.Period;
import java.time.temporal.ChronoUnit;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 대상자 조건 검증·평가(docs/common-parts-design.md 1.4·1.5).
 * <ul>
 *   <li>{@link #validate} — 저장 전 검증. 알 수 없는 형식·빈 값·법인에 없는 코드·부서·사원이면 {@link TargetRuleException}(400).</li>
 *   <li>{@link #targets}·{@link #matches} — 기준일 평가. 기준일 시점 사원 속성을 한 번에 읽어 메모리에서 평가한다(사원마다 쿼리 안 함).</li>
 * </ul>
 * 기준일 소속·직급·직책·재직상태는 발령 이력({@link AppointmentService#assignmentsOn})에서 읽는다(DECISIONS #59).
 * 기준일에 입사 전인 사원은 어떤 조건·포함 목록으로도 대상이 아니다.
 * 이 조건은 법정 대상자를 줄이는 데 쓰지 않는다(1.6) — 법정 근속(연차·퇴직금)은 각 모듈의 조문 근거 계산을 쓴다.
 */
@Service
@Transactional(readOnly = true)
public class TargetEvaluator {

    /** 저장된 JSON 읽기: 모르는 키도 거부한다(저장 형식은 서버가 만든 것만). */
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .findAndAddModules()
            .build();

    /** 그룹·규칙·포함/제외 수 상한. 화면에서 만드는 조건 크기를 넘는 요청을 막는다. */
    static final int MAX_GROUPS = 20;
    static final int MAX_RULES = 20;
    static final int MAX_VALUES = 500;
    static final int MAX_EMP_LIST = 1000;

    private final AppointmentService appointments;
    private final EmployeeRepository employees;
    private final OrgDeptRepository depts;
    private final OrgDeptHistRepository deptHists;
    private final CommonCodeRepository codes;
    private final BizSiteRepository sites;

    public TargetEvaluator(AppointmentService appointments, EmployeeRepository employees, OrgDeptRepository depts,
            OrgDeptHistRepository deptHists, CommonCodeRepository codes, BizSiteRepository sites) {
        this.appointments = appointments;
        this.employees = employees;
        this.depts = depts;
        this.deptHists = deptHists;
        this.codes = codes;
        this.sites = sites;
    }

    // ---------------------------------------------------------------- 저장 형식

    /** 검증한 뒤 저장용 JSON 으로 바꾼다(쓰는 쪽 테이블의 {@code target_rule CLOB}). */
    public String toJson(String enterCd, TargetRule rule) {
        validate(enterCd, rule);
        try {
            return JSON.writeValueAsString(rule);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("대상자 조건 JSON 변환 실패", e);
        }
    }

    /** 저장된 JSON 을 읽는다. 형식이 깨졌으면 {@link TargetRuleException}. 법인 데이터 존재 검사는 하지 않는다. */
    public TargetRule fromJson(String json) {
        TargetRule rule;
        try {
            rule = JSON.readValue(json, TargetRule.class);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new TargetRuleException("대상자 조건 형식이 올바르지 않아요");
        }
        validateShape(rule);
        return rule;
    }

    // ---------------------------------------------------------------- 검증

    /** 형식 검증 + 법인에 있는 코드·부서·사원인지 검증(1.4). */
    public void validate(String enterCd, TargetRule rule) {
        validateShape(rule);
        Set<Long> empIds = new HashSet<>(rule.include());
        empIds.addAll(rule.exclude());
        if (!empIds.isEmpty() && employees.findByEnterCdAndEmpIdIn(enterCd, empIds).size() != empIds.size()) {
            // 다른 법인 사원도 "없는 사원"으로 같이 거부한다(404 와 같은 취급, 존재 여부를 알리지 않음).
            throw new TargetRuleException("포함·제외 목록에 없는 사원이 있어요");
        }
        for (Group g : rule.groups()) {
            for (Rule r : g.rules()) {
                validateValues(enterCd, r);
            }
        }
    }

    static void validateShape(TargetRule rule) {
        if (rule == null) {
            throw new TargetRuleException("대상자 조건이 없어요");
        }
        if (rule.version() == null || rule.version() != TargetRule.VERSION) {
            throw new TargetRuleException("지원하지 않는 대상자 조건 버전이에요(version=" + TargetRule.VERSION + ")");
        }
        if (rule.groups().size() > MAX_GROUPS) {
            throw new TargetRuleException("조건 묶음은 " + MAX_GROUPS + "개까지 만들 수 있어요");
        }
        if (rule.include().size() > MAX_EMP_LIST || rule.exclude().size() > MAX_EMP_LIST) {
            throw new TargetRuleException("포함·제외 사원은 각각 " + MAX_EMP_LIST + "명까지예요");
        }
        // include·exclude·groups·values 의 null 원소는 TargetRule 생성자(List.copyOf)가 막는다(JSON 이면 형식 오류 400).
        for (Group g : rule.groups()) {
            if (g.rules().isEmpty()) {
                throw new TargetRuleException("규칙이 없는 조건 묶음이 있어요");
            }
            if (g.rules().size() > MAX_RULES) {
                throw new TargetRuleException("한 묶음의 규칙은 " + MAX_RULES + "개까지예요");
            }
            for (Rule r : g.rules()) {
                validateRule(r);
            }
            long gte = g.rules().stream().filter(r -> r.field().isTenure() && r.op() == Op.GTE).count();
            long lt = g.rules().stream().filter(r -> r.field().isTenure() && r.op() == Op.LT).count();
            if (gte > 1 || lt > 1) {
                throw new TargetRuleException("한 묶음에 재직기간 이상·미만은 각각 하나만 쓸 수 있어요");
            }
        }
    }

    private static void validateRule(Rule r) {
        if (r == null || r.field() == null || r.op() == null) {
            throw new TargetRuleException("규칙의 항목(field)과 연산(op)을 정해 주세요");
        }
        if (r.includeChildren() != null && r.field() != TargetField.DEPT) {
            throw new TargetRuleException("하위 부서 포함은 조직 조건에서만 쓸 수 있어요");
        }
        if (r.field().isTenure()) {
            if (r.op() != Op.GTE && r.op() != Op.LT) {
                throw new TargetRuleException("재직기간은 이상(GTE)·미만(LT)만 쓸 수 있어요");
            }
            if (r.value() == null || r.value() < 0 || r.unit() == null) {
                throw new TargetRuleException("재직기간은 0 이상의 값과 단위(DAY·MONTH·YEAR)를 정해 주세요");
            }
            if (r.values() != null) {
                throw new TargetRuleException("재직기간에는 values 를 쓰지 않아요");
            }
            return;
        }
        if (r.op() != Op.IN && r.op() != Op.NOT_IN) {
            throw new TargetRuleException(r.field() + " 조건은 포함(IN)·제외(NOT_IN)만 쓸 수 있어요");
        }
        if (r.value() != null || r.unit() != null) {
            throw new TargetRuleException(r.field() + " 조건에는 value·unit 을 쓰지 않아요");
        }
        if (r.values() == null || r.values().isEmpty()) {
            throw new TargetRuleException(r.field() + " 조건의 값을 하나 이상 골라 주세요");
        }
        if (r.values().size() > MAX_VALUES) {
            throw new TargetRuleException(r.field() + " 조건 값은 " + MAX_VALUES + "개까지예요");
        }
        if (r.values().stream().anyMatch(String::isBlank)) {
            throw new TargetRuleException(r.field() + " 조건에 빈 값이 있어요");
        }
    }

    private void validateValues(String enterCd, Rule r) {
        Set<String> values = r.values() == null ? Set.of() : new LinkedHashSet<>(r.values());
        switch (r.field()) {
            case TENURE -> {
                // 값 검사는 형식 검증에서 끝났다.
            }
            case EMP_STATUS -> {
                Set<String> known = Arrays.stream(EmpStatus.values()).map(Enum::name).collect(Collectors.toSet());
                for (String v : values) {
                    if (!known.contains(v)) {
                        throw new TargetRuleException("없는 재직 상태예요: " + v);
                    }
                }
            }
            case DEPT -> {
                Set<String> found = depts.findByEnterCdAndDeptCodeIn(enterCd, values).stream()
                        .map(OrgDept::getDeptCode).collect(Collectors.toSet());
                for (String v : values) {
                    if (!found.contains(v)) {
                        throw new TargetRuleException("없는 부서예요: " + v);
                    }
                }
            }
            case SITE -> {
                for (String v : values) {
                    if (!sites.existsByEnterCdAndSiteCode(enterCd, v)) {
                        throw new TargetRuleException("없는 사업장이에요: " + v);
                    }
                }
            }
            default -> {
                for (String v : values) {
                    if (!codes.existsByEnterCdAndGroupCodeAndCode(enterCd, r.field().codeGroup(), v)) {
                        throw new TargetRuleException("없는 코드예요: " + r.field().codeGroup() + "." + v);
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- 평가

    /** 기준일 {@code date}의 대상 사원 ID(오름차순). 조건 형식만 검사한다(저장 때 법인 데이터 검사를 끝냈다고 본다). */
    public List<Long> targets(String enterCd, TargetRule rule, LocalDate date) {
        return evaluate(enterCd, rule, date).stream().map(Subject::empId).sorted().toList();
    }

    /** 사원 한 명이 기준일에 대상인지. */
    public boolean matches(String enterCd, long empId, TargetRule rule, LocalDate date) {
        validateShape(rule);
        Objects.requireNonNull(date, "date");
        if (rule.exclude().contains(empId)) {
            return false;
        }
        Employee employee = employees.findByEnterCdAndEmpId(enterCd, empId).orElse(null);
        if (employee == null || date.isBefore(employee.getHireDate())) {
            return false;
        }
        return rule.include().contains(empId)
                || matchesGroups(rule, employee, appointments.assignmentOn(enterCd, empId, date),
                        date, resolveDepts(enterCd, rule, date));
    }

    /** 평가 결과(미리보기용 속성 포함). 사번 순. */
    List<Subject> evaluate(String enterCd, TargetRule rule, LocalDate date) {
        validateShape(rule);
        Objects.requireNonNull(date, "date");
        Map<Long, AssignmentView> states = appointments.assignmentsOn(enterCd, date);
        Map<Long, Employee> emps = employees.findByEnterCdOrderByEmpNoAsc(enterCd).stream()
                .filter(e -> states.containsKey(e.getEmpId()))
                .collect(Collectors.toMap(Employee::getEmpId, Function.identity(), (a, b) -> a,
                        java.util.LinkedHashMap::new));
        Map<Rule, Set<Long>> deptSets = resolveDepts(enterCd, rule, date);

        Set<Long> include = new HashSet<>(rule.include());
        Set<Long> exclude = new HashSet<>(rule.exclude());
        List<Subject> out = new ArrayList<>();
        for (Employee e : emps.values()) {
            AssignmentView s = states.get(e.getEmpId());
            boolean hit = include.contains(e.getEmpId()) || matchesGroups(rule, e, s, date, deptSets);
            if (hit && !exclude.contains(e.getEmpId())) {
                out.add(new Subject(e.getEmpId(), e.getEmpNo(), e.getName(), s.deptId()));
            }
        }
        return out;
    }

    private static boolean matchesGroups(TargetRule rule, Employee e, AssignmentView s, LocalDate date,
            Map<Rule, Set<Long>> deptSets) {
        if (rule.groups().isEmpty()) {
            // 1.2: 그룹이 없으면 법인 전체 재직자(휴직 포함, 퇴직 제외).
            return s.empStatus() != EmpStatus.RETIRED;
        }
        for (Group g : rule.groups()) {
            // 재직 상태 규칙이 없는 묶음은 재직자만 본다(퇴직자를 넣으려면 EMP_STATUS 로 명시).
            boolean statusRule = g.rules().stream().anyMatch(r -> r.field() == TargetField.EMP_STATUS);
            if (!statusRule && s.empStatus() == EmpStatus.RETIRED) {
                continue;
            }
            if (g.rules().stream().allMatch(r -> matchesRule(r, e, s, date, deptSets))) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesRule(Rule r, Employee e, AssignmentView s, LocalDate date,
            Map<Rule, Set<Long>> deptSets) {
        if (r.field().isTenure()) {
            long tenure = tenure(e.getHireDate(), date, r.unit());
            return r.op() == Op.GTE ? tenure >= r.value() : tenure < r.value();
        }
        boolean in;
        if (r.field() == TargetField.DEPT) {
            Set<Long> ids = deptSets.getOrDefault(r, Set.of());
            in = s.deptId() != null && ids.contains(s.deptId());
        } else {
            String v = switch (r.field()) {
                case JOB_FAMILY -> e.getJobFamilyCode();
                case EMPLOYMENT_TYPE -> e.getEmploymentTypeCode();
                case JOB_GRADE -> s.jobGradeCode();
                case JOB_TITLE -> s.jobTitleCode();
                case WORK_LOCATION -> e.getWorkLocationCode();
                case SITE -> e.getSiteCode();
                case EMP_STATUS -> s.empStatus() == null ? null : s.empStatus().name();
                default -> throw new IllegalStateException("평가하지 않는 항목: " + r.field());
            };
            in = v != null && r.values().contains(v);
        }
        return r.op() == Op.IN ? in : !in;
    }

    /**
     * 재직기간: 입사일부터 기준일까지(1.3). 입사일 = 기준일이면 0일 경과.
     * 월·년은 {@link Period} 기준이라 입사일과 같은 날짜가 지나야 1개월(예: 1/31 입사 → 2/28 은 0개월).
     */
    static long tenure(LocalDate hireDate, LocalDate date, TargetRule.TenureUnit unit) {
        if (hireDate == null || date.isBefore(hireDate)) {
            return -1;
        }
        return switch (unit) {
            case DAY -> ChronoUnit.DAYS.between(hireDate, date);
            case MONTH -> Period.between(hireDate, date).toTotalMonths();
            case YEAR -> Period.between(hireDate, date).getYears();
        };
    }

    /**
     * DEPT 규칙마다 해당하는 부서 ID 집합. includeChildren 이면 기준일 조직({@code org_dept_hist}) 기준 하위 부서를 더한다.
     * 규칙 객체 identity 를 키로 쓴다(같은 값 규칙이 여러 번 나와도 결과가 같다).
     */
    private Map<Rule, Set<Long>> resolveDepts(String enterCd, TargetRule rule, LocalDate date) {
        List<Rule> deptRules = rule.groups().stream().flatMap(g -> g.rules().stream())
                .filter(r -> r.field() == TargetField.DEPT).toList();
        if (deptRules.isEmpty()) {
            return Map.of();
        }
        Set<String> allCodes = deptRules.stream().flatMap(r -> r.values().stream()).collect(Collectors.toSet());
        Map<String, Long> idByCode = depts.findByEnterCdAndDeptCodeIn(enterCd, allCodes).stream()
                .collect(Collectors.toMap(OrgDept::getDeptCode, OrgDept::getDeptId, (a, b) -> a));
        Map<Long, List<Long>> children = null;
        Map<Rule, Set<Long>> out = new IdentityHashMap<>();
        for (Rule r : deptRules) {
            Set<Long> ids = r.values().stream().map(idByCode::get).filter(Objects::nonNull)
                    .collect(Collectors.toCollection(HashSet::new));
            if (Boolean.TRUE.equals(r.includeChildren())) {
                if (children == null) {
                    children = childrenOn(enterCd, date);
                }
                ids = descendants(ids, children);
            }
            out.put(r, ids);
        }
        return out;
    }

    private Map<Long, List<Long>> childrenOn(String enterCd, LocalDate date) {
        Map<Long, List<Long>> children = new HashMap<>();
        for (OrgDeptHist h : deptHists.findEffectiveOn(enterCd, date)) {
            if (h.getParentDeptId() != null) {
                children.computeIfAbsent(h.getParentDeptId(), k -> new ArrayList<>()).add(h.getDeptId());
            }
        }
        return children;
    }

    private static Set<Long> descendants(Collection<Long> roots, Map<Long, List<Long>> children) {
        Set<Long> seen = new HashSet<>(roots);
        Deque<Long> queue = new ArrayDeque<>(roots);
        while (!queue.isEmpty()) {
            for (Long c : children.getOrDefault(queue.poll(), List.of())) {
                if (seen.add(c)) {
                    queue.add(c);
                }
            }
        }
        return seen;
    }

    /**
     * 미리보기(1.5): 법인 데이터까지 검증한 뒤 기준일 대상 수와 사원 목록 한 페이지(사번 순, 사번·이름·소속).
     * 명단은 {@code withItems}(전체 사원 조회 권한)일 때만 채우고, 아니면 인원만 준다.
     */
    public TargetPreview preview(String enterCd, TargetRule rule, LocalDate date, int page, int size,
            boolean withItems) {
        return preview(enterCd, rule, date, page, size, withItems, null);
    }

    /**
     * 미리보기. {@code q}(이름·사번 부분 일치, 대소문자 무시)를 주면 명단만 거르고 {@code count}는 전체 대상 수 그대로,
     * {@code matched}는 거른 수(#393 대상자 명단 검색·더 보기).
     */
    public TargetPreview preview(String enterCd, TargetRule rule, LocalDate date, int page, int size,
            boolean withItems, String q) {
        validate(enterCd, rule);
        List<Subject> all = evaluate(enterCd, rule, date);
        if (!withItems) {
            return new TargetPreview(date, all.size(), page, size, null);
        }
        String needle = q == null ? "" : q.trim().toLowerCase(java.util.Locale.ROOT);
        List<Subject> hits = needle.isEmpty() ? all : all.stream()
                .filter(s -> s.name().toLowerCase(java.util.Locale.ROOT).contains(needle)
                        || s.empNo().toLowerCase(java.util.Locale.ROOT).contains(needle))
                .toList();
        Map<Long, String> deptNames = deptHists.findEffectiveOn(enterCd, date).stream()
                .collect(Collectors.toMap(OrgDeptHist::getDeptId, OrgDeptHist::getDeptName, (a, b) -> a));
        List<TargetPreview.Item> items = hits.stream().skip((long) page * size).limit(size)
                .map(s -> new TargetPreview.Item(s.empId(), s.empNo(), s.name(), s.deptId(),
                        s.deptId() == null ? null : deptNames.get(s.deptId())))
                .toList();
        return new TargetPreview(date, all.size(), hits.size(), page, size, items);
    }

    /** 미리보기 응답. {@code items}는 권한이 없으면 null. {@code matched}는 검색어에 맞는 수(검색어가 없으면 count). */
    public record TargetPreview(LocalDate date, int count, int matched, int page, int size, List<Item> items) {
        public TargetPreview(LocalDate date, int count, int page, int size, List<Item> items) {
            this(date, count, count, page, size, items);
        }

        public record Item(long empId, String empNo, String name, Long deptId, String deptName) {
        }
    }

    /** 평가된 대상 한 명(미리보기 최소 항목: 사번·이름·소속). */
    record Subject(long empId, String empNo, String name, Long deptId) {
    }
}
