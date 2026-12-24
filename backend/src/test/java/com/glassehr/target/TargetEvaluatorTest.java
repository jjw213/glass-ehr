package com.glassehr.target;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import com.glassehr.target.TargetEvaluator.TargetPreview;
import com.glassehr.target.TargetRule.Group;
import com.glassehr.target.TargetRule.Op;
import com.glassehr.target.TargetRule.Rule;
import com.glassehr.target.TargetRule.TenureUnit;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 대상자 조건 엔진(docs/common-parts-design.md 1장). 사원·부서·코드는 모두 가짜 값.
 * <pre>
 * 조직(기준일): D100(100) ─ D110(110) ─ D111(111),  D200(200)
 * 1: 2020-01-01 입사, REGULAR, OFFICE, D110, 재직
 * 2: 2026-06-01 입사, CONTRACT, OFFICE, D111, 재직
 * 3: 2019-03-15 입사, REGULAR, PROD, D200, 휴직
 * 4: 2018-01-01 입사, REGULAR, OFFICE, D100, 퇴직
 * 5: 2027-01-01 입사 예정(기준일엔 소속 없음)
 * </pre>
 */
class TargetEvaluatorTest {

    private static final String E = "C001";
    private static final LocalDate D = LocalDate.of(2026, 12, 31);

    private AppointmentService appointments;
    private EmployeeRepository employees;
    private OrgDeptRepository depts;
    private CommonCodeRepository codes;
    private BizSiteRepository sites;
    private TargetEvaluator evaluator;
    private final List<Employee> all = new ArrayList<>();
    private final Map<Long, AssignmentView> states = new HashMap<>();

    @BeforeEach
    void setUp() {
        appointments = mock(AppointmentService.class);
        employees = mock(EmployeeRepository.class);
        depts = mock(OrgDeptRepository.class);
        OrgDeptHistRepository hists = mock(OrgDeptHistRepository.class);
        codes = mock(CommonCodeRepository.class);
        sites = mock(BizSiteRepository.class);

        emp(1, "2020-01-01", "REGULAR", "OFFICE", 110L, EmpStatus.ACTIVE);
        emp(2, "2026-06-01", "CONTRACT", "OFFICE", 111L, EmpStatus.ACTIVE);
        emp(3, "2019-03-15", "REGULAR", "PROD", 200L, EmpStatus.ON_LEAVE);
        emp(4, "2018-01-01", "REGULAR", "OFFICE", 100L, EmpStatus.RETIRED);
        emp(5, "2027-01-01", "REGULAR", "OFFICE", null, null);

        for (Employee employee : all) {
            long id = employee.getEmpId();
            when(employees.findByEnterCdAndEmpId(E, id)).thenReturn(java.util.Optional.of(employee));
            when(appointments.assignmentOn(E, id, D)).thenReturn(states.get(id));
        }
        when(appointments.assignmentsOn(E, D)).thenReturn(states);
        when(employees.findByEnterCdOrderByEmpNoAsc(E)).thenReturn(all);
        when(employees.findByEnterCdAndEmpIdIn(eq(E), anyCollection())).thenAnswer(inv -> {
            Collection<?> ids = inv.getArgument(1);
            return all.stream().filter(e -> ids.contains(e.getEmpId())).toList();
        });
        List<OrgDept> deptRows = List.of(dept(100, "D100"), dept(110, "D110"), dept(111, "D111"), dept(200, "D200"));
        when(depts.findByEnterCdAndDeptCodeIn(eq(E), anyCollection())).thenAnswer(inv -> {
            Collection<?> cs = inv.getArgument(1);
            return deptRows.stream().filter(d -> cs.contains(d.getDeptCode())).toList();
        });
        List<OrgDeptHist> histRows = List.of(hist(100, null, "본부"), hist(110, 100L, "인사팀"),
                hist(111, 110L, "인사파트"), hist(200, null, "공장"));
        when(hists.findEffectiveOn(E, D)).thenReturn(histRows);
        Set<String> known = Set.of("EMPLOYMENT_TYPE.REGULAR", "EMPLOYMENT_TYPE.CONTRACT", "JOB_FAMILY.OFFICE",
                "JOB_FAMILY.PROD");
        when(codes.existsByEnterCdAndGroupCodeAndCode(eq(E), anyString(), anyString()))
                .thenAnswer(inv -> known.contains(inv.getArgument(1) + "." + inv.getArgument(2)));
        when(sites.existsByEnterCdAndSiteCode(E, "S01")).thenReturn(true);

        evaluator = new TargetEvaluator(appointments, employees, depts, hists, codes, sites);
    }

    // ---------------------------------------------------------------- 평가

    @Test
    void 그룹이_없으면_기준일_재직자_전체다_입사_전_퇴직자_제외() {
        assertThat(evaluator.targets(E, rule(), D)).containsExactly(1L, 2L, 3L);
    }

    @Test
    void 고용형태와_재직기간_AND() {
        TargetRule r = rule(group(in(TargetField.EMPLOYMENT_TYPE, "REGULAR"), tenure(Op.GTE, 1, TenureUnit.YEAR)));
        assertThat(evaluator.targets(E, r, D)).containsExactly(1L, 3L);
    }

    @Test
    void 조직_하위_포함이면_하위_부서_사원까지_아니면_그_부서만() {
        assertThat(evaluator.targets(E, rule(group(dept(true, "D100"))), D)).containsExactly(1L, 2L);
        assertThat(evaluator.targets(E, rule(group(dept(false, "D110"))), D)).containsExactly(1L);
        assertThat(evaluator.targets(E, rule(group(dept(true, "D110"))), D)).containsExactly(1L, 2L);
    }

    @Test
    void 직군_조직하위_재직기간_미만_조합() {
        TargetRule r = rule(group(in(TargetField.JOB_FAMILY, "OFFICE"), dept(true, "D100"),
                tenure(Op.LT, 1, TenureUnit.YEAR)));
        assertThat(evaluator.targets(E, r, D)).containsExactly(2L);
    }

    @Test
    void 재직기간_이상_미만을_함께_쓰면_구간() {
        TargetRule r = rule(group(tenure(Op.GTE, 5, TenureUnit.YEAR), tenure(Op.LT, 7, TenureUnit.YEAR)));
        // 1: 6년, 3: 7년(2019-03-15 → 2026-12-31) → 1만
        assertThat(evaluator.targets(E, r, D)).containsExactly(1L);
    }

    @Test
    void 그룹끼리는_OR_NOT_IN은_제외() {
        TargetRule r = rule(group(in(TargetField.JOB_FAMILY, "PROD")),
                group(in(TargetField.EMPLOYMENT_TYPE, "CONTRACT")));
        assertThat(evaluator.targets(E, r, D)).containsExactly(2L, 3L);
        TargetRule notIn = rule(group(new Rule(TargetField.EMPLOYMENT_TYPE, Op.NOT_IN, List.of("REGULAR"), null,
                null, null)));
        assertThat(evaluator.targets(E, notIn, D)).containsExactly(2L);
    }

    @Test
    void 포함은_더하고_제외는_빼며_입사_전_사원은_포함해도_빠진다() {
        TargetRule r = new TargetRule(1, List.of(group(in(TargetField.EMPLOYMENT_TYPE, "REGULAR"))),
                List.of(2L, 5L), List.of(1L));
        assertThat(evaluator.targets(E, r, D)).containsExactly(2L, 3L);
        assertThat(evaluator.matches(E, 2L, r, D)).isTrue();
        assertThat(evaluator.matches(E, 1L, r, D)).isFalse();
    }

    @Test
    void 단건_평가는_법인_전체를_조회하지_않는다() {
        TargetRule rule = new TargetRule(1, List.of(group(in(TargetField.EMP_STATUS, "ON_LEAVE"))),
                List.of(5L), List.of());
        assertThat(evaluator.matches(E, 3L, rule, D)).isTrue();
        assertThat(evaluator.matches(E, 5L, rule, D)).isFalse();
        assertThat(evaluator.matches(E, 99L, rule, D)).isFalse();
        verify(appointments).assignmentOn(E, 3L, D);
        verify(appointments, never()).assignmentOn(E, 5L, D);
        verify(appointments, never()).assignmentsOn(E, D);
        verify(employees, never()).findByEnterCdOrderByEmpNoAsc(E);
    }

    @Test
    void 퇴직자는_재직상태_조건으로만_넣는다() {
        assertThat(evaluator.targets(E, rule(group(in(TargetField.JOB_FAMILY, "OFFICE"))), D))
                .containsExactly(1L, 2L);
        assertThat(evaluator.targets(E, rule(group(in(TargetField.EMP_STATUS, "RETIRED"))), D)).containsExactly(4L);
        assertThat(evaluator.targets(E, rule(group(in(TargetField.EMP_STATUS, "ON_LEAVE"))), D)).containsExactly(3L);
    }

    @Test
    void 재직기간_경계_당일은_0일_월은_같은_날짜가_지나야_1개월() {
        LocalDate hire = LocalDate.of(2024, 1, 31);
        assertThat(TargetEvaluator.tenure(hire, hire, TenureUnit.DAY)).isZero();
        assertThat(TargetEvaluator.tenure(hire, LocalDate.of(2024, 2, 29), TenureUnit.MONTH)).isZero();
        assertThat(TargetEvaluator.tenure(hire, LocalDate.of(2024, 3, 1), TenureUnit.MONTH)).isEqualTo(1);
        assertThat(TargetEvaluator.tenure(hire, LocalDate.of(2025, 1, 30), TenureUnit.YEAR)).isZero();
        assertThat(TargetEvaluator.tenure(hire, LocalDate.of(2025, 1, 31), TenureUnit.YEAR)).isEqualTo(1);
        assertThat(TargetEvaluator.tenure(LocalDate.of(2024, 2, 29), LocalDate.of(2025, 2, 28), TenureUnit.YEAR))
                .isZero();
    }

    // ---------------------------------------------------------------- 검증

    @Test
    void 잘못된_조건은_거부한다() {
        assertRejected(new TargetRule(2, List.of(), List.of(), List.of()), "버전");
        assertRejected(new TargetRule(null, List.of(), List.of(), List.of()), "버전");
        assertRejected(rule(new Group(List.of())), "규칙이 없는");
        assertRejected(rule(group(new Rule(TargetField.JOB_FAMILY, Op.IN, List.of(), null, null, null))), "하나 이상");
        assertRejected(rule(group(new Rule(TargetField.JOB_FAMILY, Op.GTE, List.of("OFFICE"), null, null, null))),
                "IN");
        assertRejected(rule(group(new Rule(TargetField.TENURE, Op.IN, List.of("1"), null, null, null))), "GTE");
        assertRejected(rule(group(new Rule(TargetField.TENURE, Op.GTE, null, 1, null, null))), "단위");
        assertRejected(rule(group(tenure(Op.GTE, -1, TenureUnit.DAY))), "0 이상");
        assertRejected(rule(group(tenure(Op.GTE, 1, TenureUnit.DAY), tenure(Op.GTE, 2, TenureUnit.DAY))), "하나만");
        assertRejected(rule(group(new Rule(TargetField.JOB_FAMILY, Op.IN, List.of("OFFICE"), null, null, true))),
                "하위 부서");
        assertRejected(rule(group(new Rule(null, Op.IN, List.of("X"), null, null, null))), "field");
        assertRejected(null, "없어요");
    }

    @Test
    void 법인에_없는_코드_부서_사원_재직상태는_거부한다() {
        assertRejected(rule(group(in(TargetField.EMPLOYMENT_TYPE, "NOPE"))), "없는 코드");
        assertRejected(rule(group(dept(true, "D999"))), "없는 부서");
        assertRejected(rule(group(in(TargetField.SITE, "S99"))), "없는 사업장");
        assertRejected(rule(group(in(TargetField.EMP_STATUS, "FIRED"))), "없는 재직 상태");
        // 다른 법인 사원(이 법인 목록에 없음)
        assertRejected(new TargetRule(1, List.of(), List.of(9999L), List.of()), "없는 사원");
        assertRejected(new TargetRule(1, List.of(), List.of(), List.of(9999L)), "없는 사원");
    }

    @Test
    void 저장_JSON은_검증_후_만들고_다시_읽으면_같다() {
        TargetRule r = new TargetRule(1, List.of(group(in(TargetField.EMPLOYMENT_TYPE, "REGULAR"),
                tenure(Op.GTE, 1, TenureUnit.YEAR)), group(dept(true, "D100"), in(TargetField.SITE, "S01"))),
                List.of(1L), List.of(3L));
        String json = evaluator.toJson(E, r);
        assertThat(evaluator.fromJson(json)).isEqualTo(r);
        assertThatThrownBy(() -> evaluator.toJson(E, rule(group(in(TargetField.JOB_FAMILY, "NOPE")))))
                .isInstanceOf(TargetRuleException.class);
    }

    @Test
    void 저장_JSON의_모르는_항목_키_버전은_거부한다() {
        assertThatThrownBy(() -> evaluator.fromJson(
                "{\"version\":1,\"groups\":[{\"rules\":[{\"field\":\"GENDER\",\"op\":\"IN\",\"values\":[\"F\"]}]}]}"))
                .isInstanceOf(TargetRuleException.class);
        assertThatThrownBy(() -> evaluator.fromJson("{\"version\":1,\"extra\":true}"))
                .isInstanceOf(TargetRuleException.class);
        assertThatThrownBy(() -> evaluator.fromJson("{\"version\":1,\"groups\":[{\"rules\":[{\"field\":\"JOB_FAMILY\","
                + "\"op\":\"LIKE\",\"values\":[\"A\"]}]}]}")).isInstanceOf(TargetRuleException.class);
        assertThatThrownBy(() -> evaluator.fromJson("not json")).isInstanceOf(TargetRuleException.class);
        assertThatThrownBy(() -> evaluator.fromJson("{\"version\":9}")).isInstanceOf(TargetRuleException.class);
    }

    // ---------------------------------------------------------------- 미리보기

    @Test
    void 미리보기는_명단_권한이_있을_때만_명단을_준다() {
        TargetPreview withItems = evaluator.preview(E, rule(group(dept(true, "D100"))), D, 0, 1, true);
        assertThat(withItems.count()).isEqualTo(2);
        assertThat(withItems.items()).hasSize(1);
        assertThat(withItems.items().get(0).empNo()).isEqualTo("E0001");
        assertThat(withItems.items().get(0).deptName()).isEqualTo("인사팀");
        assertThat(evaluator.preview(E, rule(group(dept(true, "D100"))), D, 1, 1, true).items().get(0).empId())
                .isEqualTo(2L);

        TargetPreview countOnly = evaluator.preview(E, rule(group(dept(true, "D100"))), D, 0, 50, false);
        assertThat(countOnly.count()).isEqualTo(2);
        assertThat(countOnly.items()).isNull();
    }

    @Test
    void 미리보기_명단은_이름_사번으로_거르고_전체_수는_그대로() {
        TargetPreview hit = evaluator.preview(E, rule(group(dept(true, "D100"))), D, 0, 50, true, " e0002 ");
        assertThat(hit.count()).isEqualTo(2);
        assertThat(hit.matched()).isEqualTo(1);
        assertThat(hit.items()).extracting(TargetPreview.Item::empId).containsExactly(2L);
        TargetPreview none = evaluator.preview(E, rule(group(dept(true, "D100"))), D, 0, 50, true, "없는이름");
        assertThat(none.matched()).isZero();
        assertThat(none.items()).isEmpty();
    }

    @Test
    void 미리보기도_다른_법인_사원은_거부한다() {
        assertThatThrownBy(() -> evaluator.preview(E, new TargetRule(1, List.of(), List.of(9999L), List.of()), D, 0,
                50, true)).isInstanceOf(TargetRuleException.class);
    }

    // ---------------------------------------------------------------- 도우미

    private void assertRejected(TargetRule r, String messagePart) {
        assertThatThrownBy(() -> evaluator.validate(E, r)).isInstanceOf(TargetRuleException.class)
                .hasMessageContaining(messagePart);
    }

    private static TargetRule rule(Group... groups) {
        return new TargetRule(1, List.of(groups), List.of(), List.of());
    }

    private static Group group(Rule... rules) {
        return new Group(List.of(rules));
    }

    private static Rule in(TargetField f, String... values) {
        return new Rule(f, Op.IN, List.of(values), null, null, null);
    }

    private static Rule dept(boolean children, String... codes) {
        return new Rule(TargetField.DEPT, Op.IN, List.of(codes), null, null, children);
    }

    private static Rule tenure(Op op, int value, TenureUnit unit) {
        return new Rule(TargetField.TENURE, op, null, value, unit, null);
    }

    private void emp(long id, String hire, String type, String family, Long deptId, EmpStatus status) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(String.format("E%04d", id));
        when(e.getName()).thenReturn("가짜사원" + id);
        when(e.getHireDate()).thenReturn(LocalDate.parse(hire));
        when(e.getEmploymentTypeCode()).thenReturn(type);
        when(e.getJobFamilyCode()).thenReturn(family);
        when(e.getSiteCode()).thenReturn("S01");
        all.add(e);
        if (status != null) {
            states.put(id, new AssignmentView(id, D, deptId, "G1", null, status));
        }
    }

    private static OrgDept dept(long id, String code) {
        OrgDept d = mock(OrgDept.class);
        when(d.getDeptId()).thenReturn(id);
        when(d.getDeptCode()).thenReturn(code);
        return d;
    }

    private static OrgDeptHist hist(long id, Long parent, String name) {
        OrgDeptHist h = mock(OrgDeptHist.class);
        when(h.getDeptId()).thenReturn(id);
        when(h.getParentDeptId()).thenReturn(parent);
        when(h.getDeptName()).thenReturn(name);
        return h;
    }
}
