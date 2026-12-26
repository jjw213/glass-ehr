package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeId;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeDtos.EmployeeUpdateRequest;
import com.glassehr.employee.EmployeeDtos.EmployeeView;
import com.glassehr.employee.EmployeeDtos.RetirementRequest;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.org.OrgDept;
import com.glassehr.org.OrgDeptRepository;
import com.glassehr.org.OrgWriteLock;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 사원 등록·수정·퇴직 규칙. 저장소는 메모리 가짜. */
class EmployeeServiceTest {

    private static final LocalDate HIRE = LocalDate.of(2026, 3, 2);
    private static final RequestActor HR = new RequestActor("hr1", RequestActor.Role.HR, "127.0.0.1", "C001");

    private final Map<Long, Employee> store = new HashMap<>();
    private final Map<CommonCodeId, CommonCode> codeStore = new HashMap<>();
    private final Map<Long, OrgDept> deptStore = new HashMap<>();
    private long nextId = 1;

    private EmpNoGenerator empNos;
    private RrnService rrns;
    private RecordRetentionCalculator retention;
    private OrgWriteLock orgLock;
    private EmployeeRepository employees;
    private EmployeeService service;

    private void code(String group, String code, boolean active) {
        code(group, code, active, null);
    }

    /** sysType: 처리방식(#141). 고용형태 코드는 처리방식이 있다 */
    private void code(String group, String code, boolean active, String sysType) {
        CommonCode c = mock(CommonCode.class);
        when(c.isActive()).thenReturn(active);
        when(c.getGroupCode()).thenReturn(group);
        when(c.getCode()).thenReturn(code);
        when(c.getProcessType()).thenReturn(sysType);
        codeStore.put(new CommonCodeId("C001", group, code), c);
    }

    private void dept(long id, LocalDate from, LocalDate to) {
        OrgDept d = mock(OrgDept.class);
        when(d.getDeptId()).thenReturn(id);
        when(d.getDeptCode()).thenReturn("D" + id);
        when(d.getValidFrom()).thenReturn(from);
        when(d.getValidTo()).thenReturn(to);
        deptStore.put(id, d);
    }

    @BeforeEach
    void setUp() {
        EmployeeRepository employees = mock(EmployeeRepository.class);
        // 법인 조건(#123): 그 법인 사원만 찾는다
        when(employees.findByEnterCdAndEmpId(any(), anyLong())).thenAnswer(inv -> Optional
                .ofNullable(store.get(inv.<Long>getArgument(1))).filter(e -> e.getEnterCd().equals(inv.getArgument(0))));
        when(employees.findForUpdate(any(), anyLong())).thenAnswer(inv -> Optional
                .ofNullable(store.get(inv.<Long>getArgument(1))).filter(e -> e.getEnterCd().equals(inv.getArgument(0))));
        this.employees = employees;
        when(employees.saveAndFlush(any())).thenAnswer(inv -> {
            Employee e = inv.getArgument(0);
            if (e.getEmpId() == null) {
                ReflectionTestUtils.setField(e, "empId", nextId++);
            }
            store.put(e.getEmpId(), e);
            return e;
        });
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        when(codes.findByEnterCdAndGroupCodeAndCode(any(), any(), any())).thenAnswer(inv -> Optional.ofNullable(codeStore.get(
                new CommonCodeId(inv.<String>getArgument(0), inv.<String>getArgument(1), inv.<String>getArgument(2)))));
        OrgDeptRepository depts = mock(OrgDeptRepository.class);
        // 부서는 모두 법인 C001 것이다. 다른 법인으로 찾으면 없다(#122).
        when(depts.findByEnterCdAndDeptId(any(), anyLong())).thenAnswer(inv -> "C001".equals(inv.getArgument(0))
                ? Optional.ofNullable(deptStore.get(inv.<Long>getArgument(1))) : Optional.empty());

        empNos = mock(EmpNoGenerator.class);
        when(empNos.next(any(), any(), any())).thenReturn("S01-2026-001");
        rrns = mock(RrnService.class);
        when(rrns.masked(any(), anyLong())).thenReturn(Optional.empty());
        when(rrns.save(any(), anyLong(), any(), any())).thenReturn("000000-*******");
        retention = mock(RecordRetentionCalculator.class);

        code(CodeGroups.EMPLOYMENT_TYPE, "REGULAR", true, "REGULAR");
        code(CodeGroups.EMPLOYMENT_TYPE, "FIXED_TERM", true, "FIXED_TERM");
        code(CodeGroups.EMPLOYMENT_TYPE, "OLD_TYPE", false, "REGULAR");
        // 관리자가 추가한 코드(#141): 코드값은 달라도 처리방식이 기간제면 기간제로 검사한다
        code(CodeGroups.EMPLOYMENT_TYPE, "INTERN_CONTRACT", true, "FIXED_TERM_PART_TIME");
        code(CodeGroups.JOB_FAMILY, "ENGINEERING", true);
        code(CodeGroups.WORK_LOCATION, "HQ", true);
        code(CodeGroups.JOB_GRADE, "STAFF", true);
        code(CodeGroups.JOB_TITLE, "MEMBER", true);
        code(CodeGroups.RETIREMENT_REASON, "VOLUNTARY", true);
        dept(10L, LocalDate.of(2020, 1, 1), null);
        dept(11L, LocalDate.of(2020, 1, 1), HIRE); // 입사일에 폐지됨
        dept(12L, LocalDate.of(2020, 1, 1), HIRE.plusMonths(9)); // 입사일 뒤에 폐지 예정
        dept(13L, HIRE.plusDays(1), null); // 입사일 다음 날 신설
        orgLock = mock(OrgWriteLock.class);

        service = new EmployeeService(employees, empNos, codes, depts, rrns, retention, orgLock,
                Clock.fixed(Instant.parse("2026-11-12T01:00:00Z"), ZoneId.of("Asia/Seoul")));
    }

    private static EmployeeCreateRequest create(String type, LocalDate cStart, LocalDate cEnd, Long deptId, Rrn rrn) {
        return new EmployeeCreateRequest("S01", " 예시사원 ", "F", LocalDate.of(1999, 1, 1), "가상시 예시구 샘플로 1",
                null, "백엔드 개발", "ENGINEERING", HIRE, null, cStart, cEnd, type, 2400, "HQ", null, null,
                deptId, "STAFF", "MEMBER", rrn);
    }

    private static EmployeeCreateRequest regular() {
        return create("REGULAR", null, null, 10L, null);
    }

    private static EmployeeUpdateRequest update(String name, String type) {
        return new EmployeeUpdateRequest(name, "F", LocalDate.of(1999, 1, 1), "가상시 예시구 샘플로 2", "(예시) 경력",
                "프론트엔드 개발", "ENGINEERING", null, null, null, type, 1200, "HQ", null, "메모");
    }

    private static void assertStatus(Runnable r, HttpStatus status) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(EmployeeException.class,
                e -> assertThat(e.status()).isEqualTo(status));
    }

    @Test
    void 등록하면_사번과_첫_소속_직급_직책이_저장된다() {
        EmployeeView v = service.create("C001",regular(), HR);
        assertThat(v.empNo()).isEqualTo("S01-2026-001");
        assertThat(v.name()).isEqualTo("예시사원");
        assertThat(v.currentDeptId()).isEqualTo(10L);
        assertThat(v.jobGradeCode()).isEqualTo("STAFF");
        assertThat(v.jobTitleCode()).isEqualTo("MEMBER");
        assertThat(v.retireDate()).isNull();
        assertThat(v.recordRetentionUntil()).isNull();
        assertThat(v.rrnMasked()).isNull();
        verify(empNos).next("C001", "S01", HIRE);
        verify(rrns, never()).save(any(), anyLong(), any(), any());
    }

    @Test
    void 주민등록번호를_함께_보내면_암호화_저장하고_마스킹_값만_돌려준다() {
        Rrn rrn = Rrn.parse("000000-0000001");
        EmployeeView v = service.create("C001",create("REGULAR", null, null, 10L, rrn), HR);
        verify(rrns).save("C001", v.empId(), rrn, HR);
        assertThat(v.rrnMasked()).isEqualTo("000000-*******");
        assertThat(v.toString()).doesNotContain("0000001");
    }

    @Test
    void 신규_입사자_발령용_사원은_사번은_같은_규칙으로_받고_소속_직급_직책은_비워_둔다() {
        // #446: 소속·직급·직책은 입사 발령 확정 때 반영한다
        EmployeeView v = service.createForHireAppointment("C001", new EmployeeCreateRequest("S01", "예시입사자", "M",
                LocalDate.of(2000, 2, 29), "가상시 예시구 샘플로 3", null, "영업 지원", null, HIRE, null, null, null,
                "REGULAR", 2400, "HQ", null, null, null, null, null, null, "new.hire@example.com"), HR);
        assertThat(v.empNo()).isEqualTo("S01-2026-001");
        assertThat(v.hireDate()).isEqualTo(HIRE);
        assertThat(v.currentDeptId()).isNull();
        assertThat(v.jobGradeCode()).isNull();
        assertThat(v.jobTitleCode()).isNull();
        assertThat(v.workEmail()).isEqualTo("new.hire@example.com");
        verify(empNos).next("C001", "S01", HIRE);
        verify(orgLock, never()).acquire();
    }

    @Test
    void 신규_입사자_발령용_사원은_주민등록번호와_소속_칸을_받지_않는다() {
        assertStatus(() -> service.createForHireAppointment("C001",
                create("REGULAR", null, null, null, Rrn.parse("000000-0000001")), HR), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.createForHireAppointment("C001", regular(), HR), HttpStatus.BAD_REQUEST);
        verify(empNos, never()).next(any(), any(), any());
    }

    @Test
    void 입사예정_사원_삭제는_다른_데이터가_붙어_있으면_409() {
        EmployeeView v = service.create("C001", regular(), HR);
        when(employees.findByEnterCdAndEmpId(any(), anyLong())).thenAnswer(inv -> Optional
                .ofNullable(store.get(inv.<Long>getArgument(1))).filter(e -> e.getEnterCd().equals(inv.getArgument(0))));
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataIntegrityViolationException("fk"))
                .when(employees).flush();
        assertThatThrownBy(() -> service.deleteHireCandidate("C001", v.empId()))
                .isInstanceOfSatisfying(EmployeeException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("S01-2026-001").contains("다른 데이터");
                });
        // 다른 법인 사원은 없는 것과 같다
        assertStatus(() -> service.deleteHireCandidate("C002", v.empId()), HttpStatus.NOT_FOUND);
    }

    @Test
    void 코드와_부서와_날짜를_검사한다() {
        assertStatus(() -> service.create("C001",create("NONE", null, null, 10L, null), HR), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.create("C001",create("OLD_TYPE", null, null, 10L, null), HR), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.create("C001",create("REGULAR", null, null, 99L, null), HR), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.create("C001",create("REGULAR", null, null, 11L, null), HR), HttpStatus.BAD_REQUEST);
        // 기간제는 계약기간 필수, 종료일만 있으면 거부, 종료일이 시작일보다 앞이면 거부
        assertStatus(() -> service.create("C001",create("FIXED_TERM", null, null, 10L, null), HR), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.create("C001",create("INTERN_CONTRACT", null, null, 10L, null), HR), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.create("C001",create("REGULAR", null, HIRE, 10L, null), HR), HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.create("C001",create("FIXED_TERM", HIRE, HIRE.minusDays(1), 10L, null), HR),
                HttpStatus.BAD_REQUEST);
        assertThat(store).isEmpty();
        verify(empNos, never()).next(any(), any(), any());

        assertThat(service.create("C001",create("FIXED_TERM", HIRE, HIRE.plusYears(1), 10L, null), HR).contractEndDate())
                .isEqualTo(HIRE.plusYears(1));
    }

    @Test
    void 폐지가_예정된_부서나_입사일에_없는_부서에는_입사_등록할_수_없다() {
        // 입사 등록은 기한 없는 배정이라, 폐지일이 입사일 뒤여도 폐지일 이후 재직자가 남으므로 거부한다
        assertThatThrownBy(() -> service.create("C001",create("REGULAR", null, null, 12L, null), HR))
                .isInstanceOfSatisfying(EmployeeException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("폐지");
                });
        assertStatus(() -> service.create("C001",create("REGULAR", null, null, 13L, null), HR), HttpStatus.BAD_REQUEST);
        assertThat(store).isEmpty();
        verify(empNos, never()).next(any(), any(), any());
    }

    @Test
    void 부서를_지정한_입사_등록은_조직_쓰기_잠금을_잡는다() {
        service.create("C001",regular(), HR);
        verify(orgLock).acquire();
    }

    @Test
    void 수정과_퇴직은_사원_행을_잠가_읽는다() {
        long id = service.create("C001",regular(), HR).empId();
        when(retention.retentionUntil(any())).thenReturn(LocalDate.of(2031, 10, 31));
        service.update("C001", id, update("새이름", "REGULAR"));
        service.retire("C001", id, new RetirementRequest(LocalDate.of(2026, 10, 31), "VOLUNTARY", null));
        verify(employees, org.mockito.Mockito.times(2)).findForUpdate("C001", id);
    }

    @Test
    void 다른_법인_사원은_조회_수정_퇴직_모두_404() {
        long id = service.create("C001", regular(), HR).empId();
        when(retention.retentionUntil(any())).thenReturn(LocalDate.of(2031, 10, 31));
        assertStatus(() -> service.get("C002", id), HttpStatus.NOT_FOUND);
        assertStatus(() -> service.update("C002", id, update("x", "REGULAR")), HttpStatus.NOT_FOUND);
        assertStatus(() -> service.retire("C002", id, new RetirementRequest(LocalDate.of(2026, 10, 31), "VOLUNTARY",
                null)), HttpStatus.NOT_FOUND);
        assertThat(service.list("C002", true)).isEmpty();
        assertThat(store.get(id).getName()).isEqualTo("예시사원");
        assertThat(store.get(id).isRetired()).isFalse();
    }

    @Test
    void 수정은_기본정보만_바꾸고_소속_직급_직책_사번_입사일은_그대로() {
        long id = service.create("C001",regular(), HR).empId();
        EmployeeView v = service.update("C001", id, update("새이름", "REGULAR"));
        assertThat(v.name()).isEqualTo("새이름");
        assertThat(v.jobDescription()).isEqualTo("프론트엔드 개발");
        assertThat(v.weeklyContractMinutes()).isEqualTo(1200);
        assertThat(v.currentDeptId()).isEqualTo(10L);
        assertThat(v.jobGradeCode()).isEqualTo("STAFF");
        assertThat(v.jobTitleCode()).isEqualTo("MEMBER");
        assertThat(v.empNo()).isEqualTo("S01-2026-001");
        assertThat(v.hireDate()).isEqualTo(HIRE);
    }

    @Test
    void 지원_전환_수정_요약에는_저장되는_모든_기본정보가_포함된다() {
        long id = service.create("C001", regular(), HR).empId();
        Map<String, Object> fields = ReflectionTestUtils.invokeMethod(EmployeeService.class, "supportFields", store.get(id));

        assertThat(fields).containsOnlyKeys("이름", "성별", "생년월일", "주소", "경력", "담당업무", "직군", "갱신일",
                "계약시작일", "계약종료일", "고용형태", "주 소정근로시간(분)", "근무지", "고용 메모", "기타 메모",
                // 회사 이메일(#205)도 수정 API로 저장되는 기본정보다
                "회사 이메일");
    }

    @Test
    void 소속_직급_직책을_직접_바꾸는_경로가_없다() {
        Set<String> forbidden = Set.of("currentdeptid", "deptid", "jobgradecode", "jobtitlecode", "empno", "hiredate",
                "sitecode", "retiredate", "recordretentionuntil");
        Set<String> updatable = Arrays.stream(EmployeeUpdateRequest.class.getRecordComponents())
                .map(RecordComponent::getName).map(String::toLowerCase).collect(Collectors.toSet());
        assertThat(updatable).doesNotContainAnyElementsOf(forbidden);
        assertThat(Arrays.stream(Employee.BasicInfo.class.getRecordComponents()).map(c -> c.getName().toLowerCase()))
                .doesNotContainAnyElementsOf(forbidden);
        // 엔티티에 소속·직급·직책 setter/변경 메서드가 없다
        for (Method m : Employee.class.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) && m.getParameterCount() > 0) {
                // changeWorkEmail(#205): 회사 이메일만 바꾼다(소속·직급·직책과 무관)
                // cancelRetirement(2026-12-26): 퇴직 발령 취소로 퇴직일·사유·보존기한만 비운다(소속·직급·직책과 무관)
                assertThat(m.getName()).as(m.toString())
                        .isIn("updateBasicInfo", "retire", "apply", "changeWorkEmail", "cancelRetirement");
            }
        }
    }

    @Test
    void 수정할_사원이_없으면_404() {
        assertStatus(() -> service.update("C001", 99L, update("x", "REGULAR")), HttpStatus.NOT_FOUND);
    }

    @Test
    void 퇴직_처리는_사유와_보존기한을_함께_저장한다() {
        long id = service.create("C001",regular(), HR).empId();
        LocalDate retire = LocalDate.of(2026, 10, 31);
        LocalDate until = LocalDate.of(2031, 10, 31); // 계산기 가짜 반환값(법령 값 아님)
        when(retention.retentionUntil(retire)).thenReturn(until);

        EmployeeView v = service.retire("C001", id, new RetirementRequest(retire, "VOLUNTARY", " 개인 사정 "));
        assertThat(v.retireDate()).isEqualTo(retire);
        assertThat(v.retireReasonCode()).isEqualTo("VOLUNTARY");
        assertThat(v.retireReasonDetail()).isEqualTo("개인 사정");
        assertThat(v.recordRetentionUntil()).isEqualTo(until);

        assertStatus(() -> service.retire("C001", id, new RetirementRequest(retire, "VOLUNTARY", null)), HttpStatus.CONFLICT);
    }

    @Test
    void 퇴직_발령으로_퇴직일을_채우고_취소하면_되돌린다() {
        // 2026-12-26: 퇴직 발령 확정이 근로자 명부 퇴직일·사유·보존기한을 채운다(조직도·인사정보가 퇴직일로 재직을 본다)
        long id = service.create("C001", regular(), HR).empId();
        LocalDate retire = LocalDate.of(2026, 12, 31);
        when(retention.retentionUntil(retire)).thenReturn(LocalDate.of(2031, 12, 31));
        assertStatus(() -> service.retireByAppointment("C001", id, retire, null, 7L), HttpStatus.BAD_REQUEST);

        service.retireByAppointment("C001", id, retire, "VOLUNTARY", 7L);
        assertThat(service.get("C001", id).retireDate()).isEqualTo(retire);
        // 같은 퇴직일이면 그대로(퇴직 처리 화면에서 먼저 넣은 경우), 다르면 409
        service.retireByAppointment("C001", id, retire, "VOLUNTARY", 8L);
        assertStatus(() -> service.retireByAppointment("C001", id, retire.minusDays(1), "VOLUNTARY", 8L), HttpStatus.CONFLICT);

        // 기록을 채운 발령이 아니면 되돌리지 않고, 그 발령이면 퇴직일·사유·보존기한을 모두 비운다
        service.undoRetirementByAppointment("C001", id, 8L);
        assertThat(service.get("C001", id).retireDate()).isEqualTo(retire);
        service.undoRetirementByAppointment("C001", id, 7L);
        EmployeeView v = service.get("C001", id);
        assertThat(v.retireDate()).isNull();
        assertThat(v.retireReasonCode()).isNull();
        assertThat(v.recordRetentionUntil()).isNull();
    }

    @Test
    void 퇴직_API로_먼저_넣은_기록은_같은_날짜_퇴직_발령을_취소해도_남는다() {
        long id = service.create("C001", regular(), HR).empId();
        LocalDate retire = LocalDate.of(2026, 12, 31);
        when(retention.retentionUntil(retire)).thenReturn(LocalDate.of(2031, 12, 31));
        service.retire("C001", id, new RetirementRequest(retire, "VOLUNTARY", "개인 사정"));
        service.retireByAppointment("C001", id, retire, "VOLUNTARY", 7L);
        service.undoRetirementByAppointment("C001", id, 7L);
        EmployeeView v = service.get("C001", id);
        assertThat(v.retireDate()).isEqualTo(retire);
        assertThat(v.retireReasonCode()).isEqualTo("VOLUNTARY");
        assertThat(v.recordRetentionUntil()).isEqualTo(LocalDate.of(2031, 12, 31));
        // 발령이 채우지 않은 기록에는 퇴직 처리 등록도 예전처럼 409
        assertStatus(() -> service.retireForCase("C001", id, new RetirementRequest(retire, "VOLUNTARY", null)),
                HttpStatus.CONFLICT);
    }

    @Test
    void 퇴직_발령이_채운_기록에는_퇴직_처리를_더할_수_있다() {
        long id = service.create("C001", regular(), HR).empId();
        LocalDate retire = LocalDate.of(2026, 12, 31);
        when(retention.retentionUntil(retire)).thenReturn(LocalDate.of(2031, 12, 31));
        service.retireByAppointment("C001", id, retire, "VOLUNTARY", 7L);
        // 퇴직일이나 사유가 발령과 다르면 409
        assertStatus(() -> service.retireForCase("C001", id, new RetirementRequest(retire.minusDays(1), "VOLUNTARY", null)),
                HttpStatus.CONFLICT);
        assertStatus(() -> service.retireForCase("C001", id, new RetirementRequest(retire, "DISMISSAL", null)),
                HttpStatus.CONFLICT);
        EmployeeView v = service.retireForCase("C001", id, new RetirementRequest(retire, "VOLUNTARY", "개인 사정"));
        assertThat(v.retireDate()).isEqualTo(retire);
        assertThat(v.recordRetentionUntil()).isEqualTo(LocalDate.of(2031, 12, 31));
        assertThat(service.get("C001", id).retireReasonDetail()).isEqualTo("개인 사정");
    }

    @Test
    void 퇴직일_사유코드를_검사한다() {
        long id = service.create("C001",regular(), HR).empId();
        assertStatus(() -> service.retire("C001", id, new RetirementRequest(HIRE.minusDays(1), "VOLUNTARY", null)),
                HttpStatus.BAD_REQUEST);
        assertStatus(() -> service.retire("C001", id, new RetirementRequest(HIRE, "NOPE", null)), HttpStatus.BAD_REQUEST);
        assertThat(store.get(id).isRetired()).isFalse();
    }

    @Test
    void 보존기간_기준값이_없으면_퇴직_처리를_거부한다() {
        long id = service.create("C001",regular(), HR).empId();
        LegalRateException missing = mock(LegalRateException.class);
        when(missing.itemCode()).thenReturn("EMPLOYEE_RECORD_RETENTION_YEARS");
        when(retention.retentionUntil(any())).thenThrow(missing);
        assertStatus(() -> service.retire("C001", id, new RetirementRequest(HIRE.plusDays(10), "VOLUNTARY", null)),
                HttpStatus.CONFLICT);
        assertThat(store.get(id).isRetired()).isFalse();
    }
}
