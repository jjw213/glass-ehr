package com.glassehr.hrstats;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.EmpStatus;
import com.glassehr.appointment.HrAppointment;
import com.glassehr.appointment.HrAppointmentCancel;
import com.glassehr.appointment.HrAppointmentCancelRepository;
import com.glassehr.appointment.HrAppointmentRepository;
import com.glassehr.appointment.AppointmentNoGenerator;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.AppointmentTypeRuleRepository;
import com.glassehr.code.AppointmentTypeRules;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.BizSite;
import com.glassehr.employee.BizSiteRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.hrstats.HrStatsDtos.CountRow;
import com.glassehr.hrstats.HrStatsDtos.DeptCount;
import com.glassehr.hrstats.HrStatsDtos.HeadcountFilter;
import com.glassehr.hrstats.HrStatsDtos.HeadcountView;
import com.glassehr.hrstats.HrStatsDtos.MonthRow;
import com.glassehr.hrstats.HrStatsDtos.TrendsView;
import com.glassehr.org.OrgDeptRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgWriteLock;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * 기본 인원현황(#293). 사원·발령·부서·사업장은 모두 가짜 값(2024~2025년).
 * 기준일 소속·재직상태는 실제 {@link AppointmentService}(확정 발령 이력, DECISIONS #59)로 계산한다 —
 * 저장소는 메모리 가짜. 법정 수치를 계산하는 기능이 아니라 정답 fixture도 legal_rate도 쓰지 않는다.
 */
class HrStatsServiceTest {

    private static final String ENTER = "C001";
    private static final LocalDate HIRE = LocalDate.of(2024, 1, 1);
    private static final long DEPT_ROOT = 10;
    private static final long DEPT_SUB = 11;
    private static final long DEPT_OTHER = 20;

    private final Map<Long, HrAppointment> apptStore = new HashMap<>();
    private final Map<Long, Employee> empStore = new HashMap<>();
    private long nextApptId = 1;

    private HrAppointmentRepository appointments;
    private final HrAppointmentCancelRepository cancels = mock(HrAppointmentCancelRepository.class);
    private EmployeeRepository employees;
    private CommonCodeRepository codes;
    private OrgDeptService org;
    private BizSiteRepository sites;
    private HrStatsService service;

    @BeforeEach
    void setUp() {
        appointments = mock(HrAppointmentRepository.class);
        when(appointments.findByEnterCdOrderByEffectiveDateAscApptIdAsc(anyString())).thenAnswer(inv -> {
            List<HrAppointment> all = new ArrayList<>(apptStore.values());
            all.sort(Comparator.comparing(HrAppointment::getEffectiveDate).thenComparing(HrAppointment::getApptId));
            return all;
        });

        employees = mock(EmployeeRepository.class);
        when(employees.findByEnterCdOrderByEmpNoAsc(anyString())).thenAnswer(inv -> empStore.values().stream()
                .sorted(Comparator.comparing(Employee::getEmpNo)).toList());

        codes = mock(CommonCodeRepository.class);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(any(), any())).thenAnswer(inv -> {
            String group = inv.getArgument(1);
            if (CodeGroups.APPOINTMENT_TYPE.equals(group)) {
                // 발령유형 시드 처리방식(#142): 코드값 = 처리방식
                return List.of(code(CodeGroups.APPOINTMENT_TYPE, "HIRE", "HIRE"),
                        code(CodeGroups.APPOINTMENT_TYPE, "TRANSFER", "TRANSFER"),
                        code(CodeGroups.APPOINTMENT_TYPE, "LEAVE", "LEAVE"),
                        code(CodeGroups.APPOINTMENT_TYPE, "RETURN", "RETURN"),
                        code(CodeGroups.APPOINTMENT_TYPE, "RETIREMENT", "RETIREMENT"));
            }
            if (CodeGroups.RETIREMENT_REASON.equals(group)) {
                return List.of(code(CodeGroups.RETIREMENT_REASON, "VOLUNTARY", null),
                        code(CodeGroups.RETIREMENT_REASON, "CONTRACT_EXPIRED", null));
            }
            return List.of();
        });

        OrgDeptRepository depts = mock(OrgDeptRepository.class);
        AppointmentNoGenerator apptNos = mock(AppointmentNoGenerator.class);
        AppointmentService appointmentService = new AppointmentService(appointments,
                cancels, employees, codes, depts, apptNos,
                mock(OrgWriteLock.class), new AppointmentTypeRules(mock(AppointmentTypeRuleRepository.class), codes),
                mock(EnterSettingService.class));

        org = mock(OrgDeptService.class);
        when(org.tree(anyString(), any())).thenAnswer(inv -> tree());

        sites = mock(BizSiteRepository.class);
        when(sites.findByEnterCdAndActiveTrueOrderBySiteCode(anyString())).thenAnswer(inv -> List.of(
                site("S1", "본사"), site("S2", "공장")));

        service = new HrStatsService(appointmentService, employees, org, sites, codes);
    }

    // ---------------------------------------------------------------- 가짜 만들기

    /** 보호된 생성자를 쓰는 대신 하위 클래스로 만든다. */
    private static class TestAppointment extends HrAppointment {
    }

    private HrAppointment appt(long empId, String type, LocalDate date, Long beforeDept, Long afterDept,
            EmpStatus afterStatus) {
        HrAppointment a = new TestAppointment();
        long id = nextApptId++;
        ReflectionTestUtils.setField(a, "apptId", id);
        ReflectionTestUtils.setField(a, "apptNo", "AP-" + id);
        ReflectionTestUtils.setField(a, "apptTypeCode", type);
        ReflectionTestUtils.setField(a, "enterCd", ENTER);
        ReflectionTestUtils.setField(a, "empId", empId);
        ReflectionTestUtils.setField(a, "effectiveDate", date);
        ReflectionTestUtils.setField(a, "beforeDeptId", beforeDept);
        ReflectionTestUtils.setField(a, "afterDeptId", afterDept);
        ReflectionTestUtils.setField(a, "afterEmpStatus", afterStatus);
        ReflectionTestUtils.setField(a, "reason", "테스트 발령");
        ReflectionTestUtils.setField(a, "confirmed", true);
        ReflectionTestUtils.setField(a, "confirmedAt", date.atTime(9, 0));
        ReflectionTestUtils.setField(a, "createdAt", date.atTime(8, 0));
        ReflectionTestUtils.setField(a, "updatedAt", date.atTime(9, 0));
        apptStore.put(id, a);
        return a;
    }

    private Employee emp(long id, String empNo, LocalDate hire, LocalDate retire, Long dept, String site,
            String gender, String employmentType, String retireReason) {
        Employee e = mock(Employee.class);
        when(e.getEnterCd()).thenReturn(ENTER);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(empNo);
        when(e.getHireDate()).thenReturn(hire);
        when(e.getRetireDate()).thenReturn(retire);
        when(e.getCurrentDeptId()).thenReturn(dept);
        when(e.getJobGradeCode()).thenReturn("STAFF");
        when(e.getJobTitleCode()).thenReturn("MEMBER");
        when(e.getSiteCode()).thenReturn(site);
        when(e.getGender()).thenReturn(gender);
        when(e.getEmploymentTypeCode()).thenReturn(employmentType);
        when(e.getRetireReasonCode()).thenReturn(retireReason);
        empStore.put(id, e);
        return e;
    }

    private static CommonCode code(String group, String code, String processType) {
        CommonCode c = mock(CommonCode.class);
        when(c.getEnterCd()).thenReturn(ENTER);
        when(c.getGroupCode()).thenReturn(group);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(code + "이름");
        when(c.getProcessType()).thenReturn(processType == null ? group + "_TYPE" : processType);
        when(c.getSortOrder()).thenReturn(10);
        return c;
    }

    private static BizSite site(String code, String name) {
        BizSite s = mock(BizSite.class);
        when(s.getSiteCode()).thenReturn(code);
        when(s.getSiteName()).thenReturn(name);
        return s;
    }

    /** 10(본부, 하위 11) · 20 트리. */
    private static OrgTree tree() {
        LocalDate from = LocalDate.of(2000, 1, 1);
        DeptNode sub = new DeptNode(DEPT_SUB, "D11", "1팀", DEPT_ROOT, null, 10, from, null, List.of());
        DeptNode root = new DeptNode(DEPT_ROOT, "D10", "본부", null, 50L, 10, from, null, List.of(sub));
        DeptNode other = new DeptNode(DEPT_OTHER, "D20", "2팀", null, null, 20, from, null, List.of());
        return new OrgTree(LocalDate.of(2099, 1, 1), List.of(root, other));
    }

    private static AuthUser hrUser() {
        return new AuthUser("T1", ENTER, ENTER, "hr1", 1L, Set.of(AuthUser.ROLE_HR),
                EnumSet.of(Permission.EMP_READ_ALL), Set.of(), "127.0.0.1");
    }

    private static AuthUser headUser() {
        return new AuthUser("T1", ENTER, ENTER, "head1", 4L, Set.of(AuthUser.ROLE_DEPT_HEAD),
                EnumSet.of(Permission.EMP_READ_DEPT), Set.of(DEPT_SUB), "127.0.0.1");
    }

    private static HeadcountFilter noFilter() {
        return new HeadcountFilter(null, true, null, null, null, null, null);
    }

    private static HeadcountFilter deptFilter(Long deptId, boolean includeSub) {
        return new HeadcountFilter(deptId, includeSub, null, null, null, null, null);
    }

    // ---------------------------------------------------------------- 테스트

    @Test
    void 과거_하위부서도_현재_관리범위로_제한한다() {
        AuthUser head = new AuthUser("T1", ENTER, ENTER, "head2", 1L, Set.of(AuthUser.ROLE_DEPT_HEAD),
                EnumSet.of(Permission.EMP_READ_DEPT), Set.of(DEPT_ROOT), "127.0.0.1");
        emp(1, "E001", HIRE, null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        emp(2, "E002", HIRE, null, DEPT_SUB, "S1", "F", "REGULAR", null);
        YearMonth month = YearMonth.of(2025, 2);
        HeadcountFilter filter = deptFilter(DEPT_ROOT, true);
        assertThat(service.headcount(head, month.atEndOfMonth(), filter).byDept())
                .containsExactly(new DeptCount(DEPT_ROOT, "본부", 1));
        assertThat(service.headcount(hrUser(), month.atEndOfMonth(), filter).total()).isEqualTo(2);
        assertThat(service.exportHeadcount(head, month.atEndOfMonth(), filter).csv()).doesNotContain("1팀");
        assertThat(service.exportTrends(head, month, month, DEPT_ROOT, true).csv()).contains("2025-02,1,0,0,0");
    }

    @Test
    void 조직개편_전후_각_월말의_하위부서와_현재_관리권한을_적용한다() {
        YearMonth feb = YearMonth.of(2025, 2);
        YearMonth mar = feb.plusMonths(1);
        DeptNode root = new DeptNode(DEPT_ROOT, "D10", "본부", null, 50L, 10, HIRE, null, List.of());
        DeptNode sub = new DeptNode(DEPT_SUB, "D11", "1팀", DEPT_OTHER, null, 10, mar.atDay(1), null, List.of());
        DeptNode other = new DeptNode(DEPT_OTHER, "D20", "2팀", null, null, 20, HIRE, null, List.of(sub));
        when(org.tree(ENTER, mar.atEndOfMonth())).thenReturn(new OrgTree(mar.atEndOfMonth(), List.of(root, other)));
        emp(1, "E001", HIRE, null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        emp(2, "E002", feb.atDay(1), null, DEPT_SUB, "S1", "F", "REGULAR", null);
        emp(3, "E003", HIRE, feb.atDay(15), DEPT_SUB, "S1", "M", "REGULAR", "VOLUNTARY");

        TrendsView view = service.trends(hrUser(), feb, mar, DEPT_ROOT, true);
        assertThat(view.months()).containsExactly(new MonthRow("2025-02", 2, 1, 1, 0),
                new MonthRow("2025-03", 1, 0, 0, 0));
        assertThat(view.months().getFirst()).isEqualTo(
                service.trends(hrUser(), feb, feb, DEPT_ROOT, true).months().getFirst());
        assertThat(view.averageHeadcount()).isEqualTo(1.5);
        assertThat(view.turnoverRatePercent()).isEqualTo(66.7);
        assertThat(service.exportTrends(hrUser(), feb, mar, DEPT_ROOT, true).csv()).contains("2025-02,2,1,1,0");

        AuthUser head = new AuthUser("T1", ENTER, ENTER, "head2", 1L, Set.of(AuthUser.ROLE_DEPT_HEAD),
                EnumSet.of(Permission.EMP_READ_DEPT), Set.of(DEPT_ROOT), "127.0.0.1");
        assertThat(service.trends(head, feb, mar, DEPT_ROOT, true).months().getFirst())
                .isEqualTo(new MonthRow("2025-02", 1, 0, 0, 0));
    }

    @Test
    void 같은_달에_전보하면_입사는_입사일_부서에_월말_인원은_전보한_부서에_집계한다() {
        YearMonth feb = YearMonth.of(2025, 2);
        emp(1, "E001", feb.atDay(1), null, DEPT_OTHER, "S1", "M", "REGULAR", null);
        appt(1, "HIRE", feb.atDay(1), null, DEPT_ROOT, EmpStatus.ACTIVE);
        appt(1, "TRANSFER", feb.atDay(20), DEPT_ROOT, DEPT_OTHER, EmpStatus.ACTIVE);

        assertThat(service.trends(hrUser(), feb, feb, DEPT_ROOT, false).months())
                .containsExactly(new MonthRow("2025-02", 0, 1, 0, 1));
        assertThat(service.trends(hrUser(), feb, feb, DEPT_OTHER, false).months())
                .containsExactly(new MonthRow("2025-02", 1, 0, 0, 0));
        assertThat(service.exportTrends(hrUser(), feb, feb, DEPT_ROOT, false).csv()).contains("2025-02,0,1,0,1");
    }

    @Test
    void 조직도가_비어도_다른_법인_부서는_404() {
        YearMonth month = YearMonth.of(2099, 3);
        when(org.tree(anyString(), any())).thenReturn(new OrgTree(month.atEndOfMonth(), List.of()));
        assertThatThrownBy(() -> service.headcount(hrUser(), month.atDay(1), deptFilter(999L, true)))
                .isInstanceOfSatisfying(HrStatsException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.trends(hrUser(), month, month, 999L, true))
                .isInstanceOfSatisfying(HrStatsException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 전보_후_별도_퇴직하면_퇴직일_다음날부터_기준일과_월말_인원에서_제외한다() {
        YearMonth feb = YearMonth.of(2025, 2);
        LocalDate retire = feb.atDay(15);
        emp(1, "E001", HIRE, retire, DEPT_OTHER, "S1", "M", "REGULAR", "VOLUNTARY");
        appt(1, "TRANSFER", feb.minusMonths(1).atDay(10), DEPT_ROOT, DEPT_OTHER, EmpStatus.ACTIVE);

        assertThat(service.headcount(hrUser(), retire, noFilter()).total()).isEqualTo(1);
        assertThat(service.headcount(hrUser(), retire.plusDays(1), noFilter()).total()).isZero();
        assertThat(service.trends(hrUser(), feb.minusMonths(1), feb, null, true).months())
                .containsExactly(new MonthRow("2025-01", 1, 0, 0, 0), new MonthRow("2025-02", 0, 0, 1, -1));
    }

    @Test
    void 확정_미취소_퇴직발령은_사원_퇴직일과_중복없이_발령월에_센다() {
        YearMonth feb = YearMonth.of(2025, 2);
        emp(1, "E001", HIRE, null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        emp(2, "E002", HIRE, feb.plusMonths(1).atDay(1), DEPT_ROOT, "S1", "F", "REGULAR", "VOLUNTARY");
        emp(3, "E003", HIRE, null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        emp(4, "E004", HIRE, null, DEPT_ROOT, "S1", "F", "REGULAR", null);
        HrAppointment first = appt(1, "RETIREMENT", feb.atDay(1), DEPT_ROOT, DEPT_ROOT, EmpStatus.RETIRED);
        ReflectionTestUtils.setField(first, "retireReasonCode", "CONTRACT_EXPIRED");
        appt(2, "RETIREMENT", feb.atEndOfMonth(), DEPT_ROOT, DEPT_ROOT, EmpStatus.RETIRED);
        HrAppointment draft = appt(3, "RETIREMENT", feb.atDay(2), DEPT_ROOT, DEPT_ROOT, EmpStatus.RETIRED);
        ReflectionTestUtils.setField(draft, "confirmed", false);
        HrAppointment original = appt(4, "RETIREMENT", feb.atDay(3), DEPT_ROOT, DEPT_ROOT, EmpStatus.RETIRED);
        HrAppointment cancel = appt(4, "RETIREMENT", feb.atDay(4), DEPT_ROOT, DEPT_ROOT, EmpStatus.ACTIVE);
        HrAppointmentCancel link = mock(HrAppointmentCancel.class);
        when(link.getOriginalApptId()).thenReturn(original.getApptId());
        when(link.getCancelApptId()).thenReturn(cancel.getApptId());
        when(cancels.findByEnterCd(ENTER)).thenReturn(List.of(link));

        TrendsView v = service.trends(hrUser(), feb, feb.plusMonths(1), null, true);
        assertThat(v.months()).containsExactly(new MonthRow("2025-02", 2, 0, 2, -2),
                new MonthRow("2025-03", 2, 0, 0, 0));
        assertThat(v.retireReasons()).containsExactly(new CountRow("CONTRACT_EXPIRED", "CONTRACT_EXPIRED이름", 1),
                new CountRow("VOLUNTARY", "VOLUNTARY이름", 1));
        assertThat(v.turnoverRatePercent()).isEqualTo(100);
    }

    @Test
    void 과거_기준일_집계는_전보와_퇴직을_반영한다() {
        emp(1, "E001", HIRE, null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        emp(2, "E002", HIRE, LocalDate.of(2025, 3, 1), DEPT_ROOT, "S1", "F", "FIXED_TERM", "VOLUNTARY");
        emp(3, "E003", LocalDate.of(2024, 6, 1), null, DEPT_ROOT, "S2", "M", "REGULAR", null);
        emp(4, "E004", HIRE, null, DEPT_SUB, "S1", "F", "PART_TIME", null);
        // 사원1이 2025-06-01 본부→2팀 전보(확정), 사원3이 4월 휴직·7월 복직
        appt(1, "TRANSFER", LocalDate.of(2025, 6, 1), DEPT_ROOT, DEPT_OTHER, EmpStatus.ACTIVE);
        appt(3, "LEAVE", LocalDate.of(2025, 4, 1), DEPT_ROOT, DEPT_ROOT, EmpStatus.ON_LEAVE);
        appt(3, "RETURN", LocalDate.of(2025, 7, 1), DEPT_ROOT, DEPT_ROOT, EmpStatus.ACTIVE);

        // 2025-05-31: 사원2는 3월 퇴직이라 빠지고, 사원3은 휴직(총원에 포함, 따로 표시)
        HeadcountView may = service.headcount(hrUser(), LocalDate.of(2025, 5, 31), noFilter());
        assertThat(may.total()).isEqualTo(3);
        assertThat(may.onLeaveCount()).isEqualTo(1);
        Map<Long, Long> byDept = new TreeMap<>();
        may.byDept().forEach(d -> byDept.put(d.deptId(), d.count()));
        assertThat(byDept).containsEntry(DEPT_ROOT, 2L).containsEntry(DEPT_SUB, 1L);

        // 2025-07-15: 사원1은 2팀 소속, 사원3은 복직
        HeadcountView jul = service.headcount(hrUser(), LocalDate.of(2025, 7, 15), deptFilter(DEPT_ROOT, false));
        assertThat(jul.total()).isEqualTo(1); // 본부 직속은 사원3 하나
        assertThat(jul.total()).isNotEqualTo(
                service.headcount(hrUser(), LocalDate.of(2025, 7, 15), deptFilter(DEPT_ROOT, true)).total());

        // 성별·고용형태 필터(과거 기준일에도 사원 행 값으로 걸러 낸다)
        HeadcountView female = service.headcount(hrUser(), LocalDate.of(2025, 7, 15),
                new HeadcountFilter(null, true, null, null, "F", null, null));
        assertThat(female.total()).isEqualTo(1);
        assertThat(female.byGender().getFirst().code()).isEqualTo("F");
        assertThat(female.byEmploymentType()).extracting(CountRow::code).contains("PART_TIME");

        // 없는 성별 코드는 400
        assertThatThrownBy(() -> service.headcount(hrUser(), LocalDate.of(2025, 7, 15),
                new HeadcountFilter(null, true, null, null, "X", null, null)))
                .isInstanceOfSatisfying(HrStatsException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 부서장은_맡은_부서_하위만_보고_범위_밖은_403_없는_부서는_404() {
        emp(3, "E003", HIRE, null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        emp(4, "E004", HIRE, null, DEPT_SUB, "S1", "F", "REGULAR", null);

        // 부서장(1팀 맡음): 부서를 안 고르면 맡은 부서(1팀)만
        assertThat(service.headcount(headUser(), LocalDate.of(2025, 5, 31), noFilter()).total()).isEqualTo(1);
        assertThat(service.headcount(headUser(), LocalDate.of(2025, 5, 31), deptFilter(DEPT_SUB, true)).total())
                .isEqualTo(1);
        // 1팀은 10의 하위이지만, 10을 고르려도 맡은 부서가 아니라 범위 밖 → 403
        assertThatThrownBy(() -> service.headcount(headUser(), LocalDate.of(2025, 5, 31), deptFilter(DEPT_ROOT, true)))
                .isInstanceOfSatisfying(HrStatsException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.FORBIDDEN));
        // 그 법인에 없는 부서(다른 고객사 부서 ID 와 같은 경우) → 404
        assertThatThrownBy(() -> service.headcount(headUser(), LocalDate.of(2025, 5, 31), deptFilter(999L, true)))
                .isInstanceOfSatisfying(HrStatsException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.NOT_FOUND));
        // 조회 권한 없는 사용자 → 403
        AuthUser nobody = new AuthUser("T1", ENTER, ENTER, "u1", null, Set.of(AuthUser.ROLE_EMPLOYEE),
                EnumSet.of(Permission.EMP_READ_SELF), Set.of(), "127.0.0.1");
        assertThatThrownBy(() -> service.headcount(nobody, LocalDate.of(2025, 5, 31), noFilter()))
                .isInstanceOfSatisfying(HrStatsException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.FORBIDDEN));

        // 추이도 같은 범위: 부서장은 맡은 부서만
        TrendsView t = service.trends(headUser(), YearMonth.of(2025, 1), YearMonth.of(2025, 3), null, true);
        assertThat(t.months()).allSatisfy(m -> assertThat(m.headcount()).isEqualTo(1));
    }

    @Test
    void 월별_입사퇴사순증과_퇴직사유별_이직률() {
        emp(1, "E001", HIRE, null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        emp(2, "E002", HIRE, LocalDate.of(2025, 2, 15), DEPT_ROOT, "S1", "F", "FIXED_TERM", "VOLUNTARY");
        emp(4, "E004", HIRE, null, DEPT_SUB, "S1", "F", "REGULAR", null);
        emp(5, "E005", LocalDate.of(2025, 3, 1), null, DEPT_ROOT, "S2", "M", "REGULAR", null);

        TrendsView v = service.trends(hrUser(), YearMonth.of(2025, 1), YearMonth.of(2025, 3), null, true);
        assertThat(v.months()).containsExactly(
                new MonthRow("2025-01", 3, 0, 0, 0),
                new MonthRow("2025-02", 2, 0, 1, -1),
                new MonthRow("2025-03", 3, 1, 0, 1));
        assertThat(v.periodRetirements()).isEqualTo(1);
        // 평균 인원 = (3+2+3)/3 = 2.7(소수 첫째 자리), 이직률 = 1 ÷ 2.6667 × 100 = 37.5
        assertThat(v.averageHeadcount()).isEqualTo(2.7);
        assertThat(v.turnoverRatePercent()).isEqualTo(37.5);
        assertThat(v.retireReasons()).containsExactly(
                new CountRow("VOLUNTARY", "VOLUNTARY이름", 1));

        // 시작 월이 끝 월보다 뒤면 400, 24개월보다 길면 400
        assertThatThrownBy(() -> service.trends(hrUser(), YearMonth.of(2025, 3), YearMonth.of(2025, 1), null, true))
                .isInstanceOfSatisfying(HrStatsException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.trends(hrUser(), YearMonth.of(2024, 1), YearMonth.of(2026, 1), null, true))
                .isInstanceOfSatisfying(HrStatsException.class,
                        ex -> assertThat(ex.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(service.trends(hrUser(), YearMonth.of(2024, 1), YearMonth.of(2025, 12), null, true).months())
                .hasSize(HrStatsService.MAX_TREND_MONTHS);
    }

    @Test
    void 내려받기는_집계_CSV_이다() {
        emp(1, "E001", HIRE, null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        String headcountCsv = service.exportHeadcount(hrUser(), LocalDate.of(2025, 5, 31), noFilter()).csv();
        assertThat(headcountCsv).startsWith("﻿").contains("기준일,2025-05-31").contains("본부").contains("직책별 인원");
        String trendsCsv = service.exportTrends(hrUser(), YearMonth.of(2025, 1), YearMonth.of(2025, 3), null, true)
                .csv();
        assertThat(trendsCsv).contains("2025-01,1,0,0,0").contains("이직률(%)");
    }

    @Test
    void 입사일_전_기준일은_세지_않는다() {
        emp(5, "E005", LocalDate.of(2025, 3, 1), null, DEPT_ROOT, "S1", "M", "REGULAR", null);
        // 2025-02 말: 아직 입사일 전이라 0명, 입사일 전 발령 이력이 없는 사원은 빠진다
        TrendsView v = service.trends(hrUser(), YearMonth.of(2025, 2), YearMonth.of(2025, 3), null, true);
        assertThat(v.months().getFirst().headcount()).isZero();
        assertThat(v.months().get(1).headcount()).isEqualTo(1);
        assertThat(v.months().get(1).hires()).isEqualTo(1);
        HeadcountView h = service.headcount(hrUser(), LocalDate.of(2025, 2, 28), noFilter());
        assertThat(h.total()).isZero();
    }
}