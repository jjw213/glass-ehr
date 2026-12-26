package com.glassehr.appointment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentDtos.AppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeId;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDept;
import com.glassehr.org.OrgDeptRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 인사발령 등록·수정·확정·삭제 규칙. 저장소는 메모리 가짜. 법정 수치 계산은 없다. */
class AppointmentServiceTest {

    /** 오늘(서울) = 2026-11-13. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-13T01:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDate HIRE = LocalDate.of(2024, 1, 2);
    private static final LocalDate D = LocalDate.of(2026, 12, 1);
    private static final long DEPT_A = 10;
    private static final long DEPT_B = 20;
    private static final long DEPT_CLOSING = 30;
    private static final long DEPT_FUTURE = 40;

    private final Map<Long, HrAppointment> store = new HashMap<>();
    private final Map<CommonCodeId, CommonCode> codeStore = new HashMap<>();
    private final Map<Long, OrgDept> deptStore = new HashMap<>();
    private final Map<Long, Employee> emps = new HashMap<>();
    private long nextId = 1;
    private long nextNo = 1;

    private HrAppointmentRepository appointments;
    private EmployeeRepository employees;
    private AppointmentNoGenerator apptNos;
    private AppointmentService service;

    private Employee emp(long id, LocalDate retire) {
        Employee e = mock(Employee.class);
        when(e.getEnterCd()).thenReturn("C001");
        when(e.getEmpId()).thenReturn(id);
        when(e.getHireDate()).thenReturn(HIRE);
        when(e.getRetireDate()).thenReturn(retire);
        when(e.getCurrentDeptId()).thenReturn(DEPT_A);
        when(e.getJobGradeCode()).thenReturn("STAFF");
        when(e.getJobTitleCode()).thenReturn("MEMBER");
        emps.put(id, e);
        return e;
    }

    private ApptTypeTestCodes fake;

    private void code(String group, String code, boolean active) {
        fake.code(group, code, active);
    }

    private void dept(long id, LocalDate from, LocalDate to) {
        OrgDept d = mock(OrgDept.class);
        when(d.getDeptCode()).thenReturn("D" + id);
        when(d.getValidFrom()).thenReturn(from);
        when(d.getValidTo()).thenReturn(to);
        deptStore.put(id, d);
    }

    @BeforeEach
    void setUp() {
        appointments = mock(HrAppointmentRepository.class);
        when(appointments.findById(anyLong())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.<Long>getArgument(0))));
        when(appointments.findForUpdate(any(), anyLong())).thenAnswer(inv -> Optional.ofNullable(store.get(inv.<Long>getArgument(1))));
        when(appointments.findEmpIdByApptId(any(), anyLong())).thenAnswer(inv ->
                Optional.ofNullable(store.get(inv.<Long>getArgument(1))).map(HrAppointment::getEmpId));
        when(appointments.saveAndFlush(any())).thenAnswer(inv -> {
            HrAppointment a = inv.getArgument(0);
            if (a.getApptId() == null) {
                ReflectionTestUtils.setField(a, "apptId", nextId++);
            }
            store.put(a.getApptId(), a);
            return a;
        });
        doAnswer(inv -> store.remove(inv.<HrAppointment>getArgument(0).getApptId())).when(appointments).delete(any());
        Comparator<HrAppointment> byDate = Comparator.comparing(HrAppointment::getEffectiveDate)
                .thenComparing(HrAppointment::getApptId);
        when(appointments.findByEnterCdAndEmpIdOrderByEffectiveDateAscApptIdAsc(any(), anyLong())).thenAnswer(inv -> {
            long id = inv.getArgument(1);
            List<HrAppointment> all = new ArrayList<>(store.values());
            all.sort(byDate);
            return all.stream().filter(a -> a.getEmpId() == id).toList();
        });
        when(appointments.findByEnterCdOrderByEffectiveDateAscApptIdAsc(any())).thenAnswer(inv -> {
            List<HrAppointment> all = new ArrayList<>(store.values());
            all.sort(byDate);
            return all;
        });

        employees = mock(EmployeeRepository.class);
        when(employees.findByEnterCdAndEmpId(any(), anyLong())).thenAnswer(inv -> Optional.ofNullable(emps.get(inv.<Long>getArgument(1))));
        when(employees.findForUpdate(any(), anyLong())).thenAnswer(inv -> Optional.ofNullable(emps.get(inv.<Long>getArgument(1))));

        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        // 발령유형 시드 7개(처리방식 포함)는 가짜가 넣는다(#142)
        fake = new ApptTypeTestCodes(codes, codeStore);
        // 직급 정렬 순서: STAFF < MANAGER (MANAGER → STAFF 는 하향)
        fake.code(CodeGroups.JOB_GRADE, "STAFF", 10);
        fake.code(CodeGroups.JOB_GRADE, "MANAGER", 20);
        code(CodeGroups.JOB_GRADE, "OLD_GRADE", false);
        code(CodeGroups.JOB_TITLE, "MEMBER", true);
        code(CodeGroups.JOB_TITLE, "TEAM_LEADER", true);

        OrgDeptRepository depts = mock(OrgDeptRepository.class);
        // 부서는 모두 법인 C001 것이다. 다른 법인으로 찾으면 없다(#122).
        when(depts.findByEnterCdAndDeptId(any(), anyLong())).thenAnswer(inv -> "C001".equals(inv.getArgument(0))
                ? Optional.ofNullable(deptStore.get(inv.<Long>getArgument(1))) : Optional.empty());
        dept(DEPT_A, LocalDate.of(2000, 1, 1), null);
        dept(DEPT_B, LocalDate.of(2000, 1, 1), null);
        dept(DEPT_CLOSING, LocalDate.of(2000, 1, 1), LocalDate.of(2027, 1, 1));
        dept(DEPT_FUTURE, LocalDate.of(2027, 1, 1), null);

        apptNos = mock(AppointmentNoGenerator.class);
        when(apptNos.next(anyInt())).thenAnswer(inv ->
                AppointmentNoGenerator.format(inv.<Integer>getArgument(0), nextNo++));

        // 취소 발령 연결은 AppointmentApplyCancelTest 에서 다룬다. 여기서는 비어 있음
        service = new AppointmentService(appointments, mock(HrAppointmentCancelRepository.class), employees, codes,
                depts, apptNos, mock(com.glassehr.org.OrgWriteLock.class), fake.rules(codes),
                ApptTypeTestCodes.settings(1), CLOCK);
        emp(1, null);
    }

    private static AppointmentRequest req(String type, LocalDate date, Long dept, String grade, String title) {
        return new AppointmentRequest(type, date, dept, grade, title, "조직 개편에 따른 발령", null, null);
    }

    private static AppointmentRequest leave(LocalDate date, LocalDate start, LocalDate end) {
        return new AppointmentRequest("LEAVE", date, null, null, null, "육아휴직 신청(남녀고용평등법 제19조)", start, end,
                null, "PARENTAL_LEAVE");
    }

    @Test
    void 휴직_발령은_휴직_유형이_필요하고_다른_발령에는_넣을_수_없다() {
        // #115 근로기준법 제60조 제6항: 휴직 유형으로 연차 출근율의 출근 간주·소정근로일 제외를 가른다
        assertStatus(() -> service.create("C001", 1, new AppointmentRequest("LEAVE", D, null, null, null, "사유", D,
                D.plusMonths(1))), HttpStatus.BAD_REQUEST, "휴직 유형을 선택해 주세요");
        assertStatus(() -> service.create("C001", 1, new AppointmentRequest("LEAVE", D, null, null, null, "사유", D,
                D.plusMonths(1), null, "NO_SUCH")), HttpStatus.BAD_REQUEST, "없는 휴직 유형 코드예요");
        assertStatus(() -> service.create("C001", 1, new AppointmentRequest("TRANSFER", D, DEPT_B, null, null, "사유",
                null, null, null, "WORK_INJURY")), HttpStatus.BAD_REQUEST, "휴직 유형은 휴직 발령에만 입력해요");
        assertThat(service.create("C001", 1, new AppointmentRequest("LEAVE", D, null, null, null, "산재 요양", D,
                D.plusMonths(1), null, "WORK_INJURY")).leaveTypeCode()).isEqualTo("WORK_INJURY");
    }

    private static void assertStatus(Runnable r, HttpStatus status, String messagePart) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(AppointmentException.class, ex -> {
            assertThat(ex.status()).isEqualTo(status);
            assertThat(ex.getMessage()).contains(messagePart);
        });
    }

    // ---------------------------------------------------------------- 신규 입사자 입사 발령(#446)

    private static final LocalDate NEW_HIRE = LocalDate.of(2026, 12, 1);

    private static com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest newHireEmp(LocalDate hireDate) {
        return new com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest("S01", "예시입사자", "M",
                LocalDate.of(2000, 2, 29), "가상시 예시구 샘플로 3", null, "영업 지원", null, hireDate, null, null, null,
                "REGULAR", 2400, "HQ", null, null, null, null, null, null, null);
    }

    /** 사원 서비스 가짜: 만들면 입사일 NEW_HIRE, 소속 없는 사원 2를 넣고, 지우면 뺀다. */
    private com.glassehr.employee.EmployeeService hires() {
        com.glassehr.employee.EmployeeService hires = mock(com.glassehr.employee.EmployeeService.class);
        when(hires.createForHireAppointment(any(), any(), any())).thenAnswer(inv -> {
            Employee e = mock(Employee.class);
            when(e.getEnterCd()).thenReturn(inv.<String>getArgument(0));
            when(e.getEmpId()).thenReturn(2L);
            when(e.getHireDate()).thenReturn(inv.<com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest>getArgument(1)
                    .hireDate());
            when(e.getEmpStatus()).thenReturn("ACTIVE");
            emps.put(2L, e);
            com.glassehr.employee.EmployeeDtos.EmployeeView v = mock(com.glassehr.employee.EmployeeDtos.EmployeeView.class);
            when(v.empId()).thenReturn(2L);
            return v;
        });
        doAnswer(inv -> emps.remove(inv.<Long>getArgument(1))).when(hires).deleteHireCandidate(any(), anyLong());
        service.setHires(hires);
        return hires;
    }

    @Test
    void 신규_입사자_발령은_사원과_미확정_입사발령을_함께_만들고_확정하면_재직으로_반영한다() {
        hires();
        AppointmentView v = service.createNewHire("C001", new AppointmentDtos.NewHireRequest(newHireEmp(NEW_HIRE),
                req("HIRE", NEW_HIRE, DEPT_A, "STAFF", "MEMBER")), null);
        assertThat(v.empId()).isEqualTo(2L);
        assertThat(v.newHire()).isTrue();
        assertThat(v.confirmed()).isFalse();
        assertThat(v.before()).isEqualTo(new HrAppointment.Snapshot(null, null, null, null));
        assertThat(v.after()).isEqualTo(new HrAppointment.Snapshot(DEPT_A, "STAFF", "MEMBER", EmpStatus.ACTIVE));

        AppointmentView c = service.confirm("C001", v.apptId());
        assertThat(c.confirmed()).isTrue();
        assertThat(c.newHire()).isTrue();
        // 입사일(발령일)이 오늘 뒤라 사원 현재 값은 그날 매일 반영 작업이 바꾼다(기존 입사 발령과 같음)
        assertThat(service.assignmentOn("C001", 2, NEW_HIRE).deptId()).isEqualTo(DEPT_A);
        assertThat(service.assignmentOn("C001", 2, NEW_HIRE).empStatus()).isEqualTo(EmpStatus.ACTIVE);
        // 확정한 발령은 지울 수 없다 → 사원도 남는다
        assertStatus(() -> service.delete("C001", v.apptId()), HttpStatus.CONFLICT, "지울 수 없어요");
        assertThat(emps).containsKey(2L);
    }

    @Test
    void 신규_입사자_발령은_입사_처리방식이고_입사일이_발령일과_같아야_한다() {
        com.glassehr.employee.EmployeeService hires = hires();
        assertStatus(() -> service.createNewHire("C001", new AppointmentDtos.NewHireRequest(newHireEmp(NEW_HIRE),
                req("TRANSFER", NEW_HIRE, DEPT_A, null, null)), null), HttpStatus.BAD_REQUEST, "입사 처리방식");
        assertStatus(() -> service.createNewHire("C001", new AppointmentDtos.NewHireRequest(newHireEmp(NEW_HIRE),
                req("HIRE", NEW_HIRE.plusDays(1), DEPT_A, "STAFF", null)), null), HttpStatus.BAD_REQUEST, "같아야");
        verify(hires, never()).createForHireAppointment(any(), any(), any());
        // 발령 칸 검사(직급 없음)가 실패하면 예외로 트랜잭션 전체(만든 사원 포함)가 되돌려진다
        assertStatus(() -> service.createNewHire("C001", new AppointmentDtos.NewHireRequest(newHireEmp(NEW_HIRE),
                req("HIRE", NEW_HIRE, DEPT_A, null, null)), null), HttpStatus.BAD_REQUEST, "직급");
        assertThat(store).isEmpty();
    }

    @Test
    void 확정_전_신규_입사_발령을_지우면_사원도_지우고_기존_사원_입사발령은_사원을_남긴다() {
        com.glassehr.employee.EmployeeService hires = hires();
        AppointmentView v = service.createNewHire("C001", new AppointmentDtos.NewHireRequest(newHireEmp(NEW_HIRE),
                req("HIRE", NEW_HIRE, DEPT_A, "STAFF", null)), null);
        service.delete("C001", v.apptId());
        verify(hires).deleteHireCandidate("C001", 2L);
        assertThat(emps).doesNotContainKey(2L);
        assertThat(store).isEmpty();

        // 이미 등록한 사원(1)에게 낸 입사 발령: 기존 방식 유지, 지워도 사원은 그대로
        AppointmentView old = service.create("C001", 1, req("HIRE", HIRE, DEPT_A, "STAFF", null));
        assertThat(old.newHire()).isFalse();
        service.delete("C001", old.apptId());
        verify(hires, never()).deleteHireCandidate("C001", 1L);
        assertThat(emps).containsKey(1L);
    }

    @Test
    void 다른_법인_신규_입사_발령은_지울_수_없다() {
        hires();
        AppointmentView v = service.createNewHire("C001", new AppointmentDtos.NewHireRequest(newHireEmp(NEW_HIRE),
                req("HIRE", NEW_HIRE, DEPT_A, "STAFF", null)), null);
        when(appointments.findEmpIdByApptId(any(), anyLong())).thenAnswer(inv -> "C001".equals(inv.getArgument(0))
                ? Optional.ofNullable(store.get(inv.<Long>getArgument(1))).map(HrAppointment::getEmpId) : Optional.empty());
        assertStatus(() -> service.delete("C002", v.apptId()), HttpStatus.NOT_FOUND, "");
        assertThat(emps).containsKey(2L);
    }

    // ---------------------------------------------------------------- 등록

    @Test
    void 전보_등록은_미확정이고_이전값을_사원값으로_채우고_바꾸지_않는_항목은_옮긴다() {
        AppointmentView v = service.create("C001", 1, req("TRANSFER", D, DEPT_B, null, null));
        assertThat(v.apptNo()).isEqualTo("AP-2026-000001");
        assertThat(v.confirmed()).isFalse();
        assertThat(v.confirmedAt()).isNull();
        assertThat(v.before()).isEqualTo(new HrAppointment.Snapshot(DEPT_A, "STAFF", "MEMBER", EmpStatus.ACTIVE));
        assertThat(v.after()).isEqualTo(new HrAppointment.Snapshot(DEPT_B, "STAFF", "MEMBER", EmpStatus.ACTIVE));
        assertThat(v.reason()).isEqualTo("조직 개편에 따른 발령");
        assertThat(v.createdAt()).isEqualTo(LocalDateTime.of(2026, 11, 13, 10, 0));
    }

    @Test
    void 쓰기는_사원_잠금을_먼저_잡는다() {
        AppointmentView v = service.create("C001", 1, req("TRANSFER", D, DEPT_B, null, null));
        clearInvocations(employees, appointments);
        InOrder order = inOrder(employees, appointments);
        service.confirm("C001", v.apptId());
        order.verify(employees).findForUpdate("C001", 1L);
        order.verify(appointments).findForUpdate("C001", v.apptId());
    }

    @Test
    void 사유가_공백이면_거부한다() {
        AppointmentRequest r = new AppointmentRequest("TRANSFER", D, DEPT_B, null, null, "   ", null, null);
        assertStatus(() -> service.create("C001", 1, r), HttpStatus.BAD_REQUEST, "근로기준법 제23조");
        verify(apptNos, never()).next(anyInt());
    }

    @Test
    void 없는_유형이나_사용중지_유형은_거부한다() {
        assertStatus(() -> service.create("C001", 1, req("DISPATCH", D, null, null, null)), HttpStatus.BAD_REQUEST, "없는 발령 유형");
        code(CodeGroups.APPOINTMENT_TYPE, "TRANSFER", false);
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", D, DEPT_B, null, null)), HttpStatus.BAD_REQUEST,
                "사용하지 않는 발령 유형");
    }

    @Test
    void 없는_사원은_404() {
        assertStatus(() -> service.create("C001", 99, req("TRANSFER", D, DEPT_B, null, null)), HttpStatus.NOT_FOUND, "사원");
    }

    @Test
    void 전보는_부서가_필요하고_지금_소속과_달라야_한다() {
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", D, null, null, null)), HttpStatus.BAD_REQUEST, "옮길 부서");
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", D, DEPT_A, null, null)), HttpStatus.BAD_REQUEST, "같아요");
    }

    @Test
    void 전보_부서는_발령일에_존속하고_폐지예정이_아니어야_한다() {
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", D, 999L, null, null)), HttpStatus.BAD_REQUEST, "부서가 없어요");
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", D, DEPT_FUTURE, null, null)), HttpStatus.BAD_REQUEST,
                "존속하지 않아요");
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", D, DEPT_CLOSING, null, null)), HttpStatus.BAD_REQUEST,
                "폐지");
    }

    @Test
    void 유형이_바꾸지_않는_항목을_다른_값으로_보내면_거부하고_같은_값은_허용한다() {
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", D, DEPT_B, "MANAGER", null)), HttpStatus.BAD_REQUEST,
                "전보 발령에서는 직급");
        assertStatus(() -> service.create("C001", 1, req("PROMOTION", D, DEPT_B, "MANAGER", null)), HttpStatus.BAD_REQUEST,
                "승진 발령에서는 소속");
        AppointmentView v = service.create("C001", 1, req("TRANSFER", D, DEPT_B, "STAFF", "MEMBER"));
        assertThat(v.after().deptId()).isEqualTo(DEPT_B);
    }

    @Test
    void 승진은_사용중인_다른_직급이어야_한다() {
        assertStatus(() -> service.create("C001", 1, req("PROMOTION", D, null, null, null)), HttpStatus.BAD_REQUEST, "직급을");
        assertStatus(() -> service.create("C001", 1, req("PROMOTION", D, null, "STAFF", null)), HttpStatus.BAD_REQUEST, "같아요");
        assertStatus(() -> service.create("C001", 1, req("PROMOTION", D, null, "NONE", null)), HttpStatus.BAD_REQUEST, "없는 직급");
        assertStatus(() -> service.create("C001", 1, req("PROMOTION", D, null, "OLD_GRADE", null)), HttpStatus.BAD_REQUEST,
                "사용하지 않는 직급");
        AppointmentView v = service.create("C001", 1, req("PROMOTION", D, null, "MANAGER", null));
        assertThat(v.after()).isEqualTo(new HrAppointment.Snapshot(DEPT_A, "MANAGER", "MEMBER", EmpStatus.ACTIVE));
    }

    @Test
    void 직책_발령은_변경과_해제를_받는다() {
        AppointmentView set = service.create("C001", 1, req("TITLE_CHANGE", D, null, null, "TEAM_LEADER"));
        assertThat(set.after().jobTitleCode()).isEqualTo("TEAM_LEADER");
        AppointmentView clear = service.create("C001", 1, req("TITLE_CHANGE", D, null, null, null));
        assertThat(clear.after().jobTitleCode()).isNull();
        assertStatus(() -> service.create("C001", 1, req("TITLE_CHANGE", D, null, null, "MEMBER")), HttpStatus.BAD_REQUEST,
                "같아요");
    }

    @Test
    void 입사_발령은_입사일에_부서와_직급이_필요하고_이전값이_없으며_한_번만_된다() {
        assertStatus(() -> service.create("C001", 1, req("HIRE", D, DEPT_A, "STAFF", null)), HttpStatus.BAD_REQUEST, "입사일");
        assertStatus(() -> service.create("C001", 1, req("HIRE", HIRE, null, "STAFF", null)), HttpStatus.BAD_REQUEST, "부서");
        assertStatus(() -> service.create("C001", 1, req("HIRE", HIRE, DEPT_A, null, null)), HttpStatus.BAD_REQUEST, "직급");
        AppointmentView v = service.create("C001", 1, req("HIRE", HIRE, DEPT_A, "STAFF", null));
        assertThat(v.before()).isEqualTo(new HrAppointment.Snapshot(null, null, null, null));
        assertThat(v.after()).isEqualTo(new HrAppointment.Snapshot(DEPT_A, "STAFF", null, EmpStatus.ACTIVE));
        assertStatus(() -> service.create("C001", 1, req("HIRE", HIRE, DEPT_A, "STAFF", null)), HttpStatus.CONFLICT, "이미 입사");
        // 자기 자신은 중복으로 보지 않는다
        assertThat(service.update("C001", v.apptId(), req("HIRE", HIRE, DEPT_B, "STAFF", null)).after().deptId()).isEqualTo(DEPT_B);
    }

    @Test
    void 발령일은_입사일_이후이고_퇴직일_뒤일_수_없다() {
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", HIRE.minusDays(1), DEPT_B, null, null)),
                HttpStatus.BAD_REQUEST, "입사일");
        emp(2, LocalDate.of(2026, 6, 30));
        assertStatus(() -> service.create("C001", 2, req("TRANSFER", LocalDate.of(2026, 7, 1), DEPT_B, null, null)),
                HttpStatus.BAD_REQUEST, "퇴직일");
        // 퇴직일 당일은 재직
        AppointmentView v = service.create("C001", 2, req("RETIREMENT", LocalDate.of(2026, 6, 30), null, null, null));
        assertThat(v.before().status()).isEqualTo(EmpStatus.ACTIVE);
        assertThat(v.after().status()).isEqualTo(EmpStatus.RETIRED);
    }

    // ---------------------------------------------------------------- 휴직·복직

    @Test
    void 휴직_발령은_시작_종료_예정일이_필요하다() {
        assertStatus(() -> service.create("C001", 1, leave(D, null, D.plusMonths(6))), HttpStatus.BAD_REQUEST, "종료 예정일을");
        assertStatus(() -> service.create("C001", 1, leave(D, D.minusDays(1), D.plusMonths(6))), HttpStatus.BAD_REQUEST,
                "발령일");
        assertStatus(() -> service.create("C001", 1, leave(D, D, D.minusDays(1))), HttpStatus.BAD_REQUEST, "휴직 시작일 이후");
        AppointmentView v = service.create("C001", 1, leave(D, D, D));
        assertThat(v.leaveStartDate()).isEqualTo(D);
        assertThat(v.leaveEndDate()).isEqualTo(D);
        assertThat(v.after().status()).isEqualTo(EmpStatus.ON_LEAVE);
    }

    @Test
    void 지원_작업_요약은_휴직_기간과_퇴직사유를_포함한다() {
        AppointmentView leave = service.create("C001", 1, leave(D, D, D.plusMonths(6)));
        HrAppointment leaveEntity = store.get(leave.apptId());

        @SuppressWarnings("unchecked")
        Map<String, Object> leaveFields = ReflectionTestUtils.invokeMethod(AppointmentService.class,
                "supportFields", leaveEntity);
        assertThat(leaveFields).containsEntry("휴직 시작일", D)
                .containsEntry("휴직 종료 예정일", D.plusMonths(6));

        fake.retireReason("VOLUNTARY", "VOLUNTARY");
        AppointmentView retirement = service.create("C001", 1, retire("VOLUNTARY", null));
        @SuppressWarnings("unchecked")
        Map<String, Object> retirementFields = ReflectionTestUtils.invokeMethod(AppointmentService.class,
                "supportFields", store.get(retirement.apptId()));
        assertThat(retirementFields).containsEntry("퇴직사유 코드", "VOLUNTARY");
    }

    @Test
    void 휴직이_아닌_발령에_휴직일을_넣으면_거부한다() {
        AppointmentRequest r = new AppointmentRequest("TRANSFER", D, DEPT_B, null, null, "사유", D, D.plusDays(1));
        assertStatus(() -> service.create("C001", 1, r), HttpStatus.BAD_REQUEST, "휴직 발령에만");
    }

    @Test
    void 복직은_확정된_휴직_뒤에만_되고_휴직_중_재휴직은_안_된다() {
        assertStatus(() -> service.create("C001", 1, req("RETURN", D, null, null, null)), HttpStatus.CONFLICT, "휴직 중인 사원만");
        AppointmentView l = service.create("C001", 1, leave(D, D, D.plusMonths(6)));
        // 미확정 휴직은 재직상태를 바꾸지 않는다
        assertStatus(() -> service.create("C001", 1, req("RETURN", D.plusMonths(6), null, null, null)), HttpStatus.CONFLICT,
                "휴직 중인 사원만");
        service.confirm("C001", l.apptId());
        // 휴직 발령일 전 날짜의 복직은 안 된다
        assertStatus(() -> service.create("C001", 1, req("RETURN", D.minusDays(1), null, null, null)), HttpStatus.CONFLICT,
                "지금 재직");
        assertStatus(() -> service.create("C001", 1, leave(D.plusDays(10), D.plusDays(10), D.plusMonths(7))),
                HttpStatus.CONFLICT, "재직 중인 사원만");
        AppointmentView r = service.create("C001", 1, req("RETURN", D.plusMonths(6).plusDays(1), null, null, null));
        assertThat(r.before().status()).isEqualTo(EmpStatus.ON_LEAVE);
        assertThat(r.after().status()).isEqualTo(EmpStatus.ACTIVE);
    }

    @Test
    void 확정된_퇴직_뒤로는_발령할_수_없다() {
        AppointmentView ret = service.create("C001", 1, req("RETIREMENT", D, null, null, null));
        service.confirm("C001", ret.apptId());
        assertStatus(() -> service.create("C001", 1, req("TRANSFER", D.plusDays(1), DEPT_B, null, null)), HttpStatus.CONFLICT,
                "퇴직한");
        assertStatus(() -> service.create("C001", 1, req("RETIREMENT", D.plusDays(1), null, null, null)), HttpStatus.CONFLICT,
                "퇴직한");
        // 퇴직일 전 날짜 발령은 된다
        assertThat(service.create("C001", 1, req("TRANSFER", D.minusDays(1), DEPT_B, null, null)).after().deptId())
                .isEqualTo(DEPT_B);
    }

    // ---------------------------------------------------------------- 유형별 사유 규칙(#142)

    /** 사유 없는 요청. */
    private static AppointmentRequest bare(String type, LocalDate date, Long dept, String grade, String title) {
        return new AppointmentRequest(type, date, dept, grade, title, null, null, null);
    }

    private static AppointmentRequest retire(String reasonCode, String reason) {
        return new AppointmentRequest("RETIREMENT", D, null, null, null, reason, null, null, reasonCode);
    }

    @Test
    void 승진_입사_복직은_사유_없이_등록_확정된다() {
        AppointmentView hire = service.create("C001", 1, bare("HIRE", HIRE, DEPT_A, "STAFF", "MEMBER"));
        assertThat(service.confirm("C001", hire.apptId()).reason()).isNull();

        AppointmentView up = service.create("C001", 1, bare("PROMOTION", D, null, "MANAGER", null));
        assertThat(service.confirm("C001", up.apptId()).after().jobGradeCode()).isEqualTo("MANAGER");

        service.confirm("C001", service.create("C001", 1, leave(D.plusDays(1), D.plusDays(1), D.plusMonths(6))).apptId());
        AppointmentView ret = service.create("C001", 1, bare("RETURN", D.plusMonths(6).plusDays(1), null, null, null));
        assertThat(service.confirm("C001", ret.apptId()).after().status()).isEqualTo(EmpStatus.ACTIVE);
    }

    @Test
    void 전보_휴직은_사유가_없으면_400이고_근거를_붙인다() {
        assertStatus(() -> service.create("C001", 1, bare("TRANSFER", D, DEPT_B, null, null)), HttpStatus.BAD_REQUEST,
                "발령 사유를 입력해 주세요(근로기준법 제23조 제1항)");
        AppointmentRequest l = new AppointmentRequest("LEAVE", D, null, null, null, " ", D, D.plusMonths(1));
        assertStatus(() -> service.create("C001", 1, l), HttpStatus.BAD_REQUEST, "발령 사유를 입력해 주세요");
        verify(apptNos, never()).next(anyInt());
    }

    @Test
    void 직급_하향과_직책_해제는_사유가_필요하고_상향과_직책_임명은_통과한다() {
        fake.code(CodeGroups.JOB_GRADE, "JUNIOR", 5);
        // STAFF(10) → JUNIOR(5): 하향
        assertStatus(() -> service.create("C001", 1, bare("PROMOTION", D, null, "JUNIOR", null)), HttpStatus.BAD_REQUEST,
                "발령 사유를 입력해 주세요");
        assertThat(service.create("C001", 1, req("PROMOTION", D, null, "JUNIOR", null)).after().jobGradeCode())
                .isEqualTo("JUNIOR");
        // STAFF(10) → MANAGER(20): 상향
        assertThat(service.create("C001", 1, bare("PROMOTION", D, null, "MANAGER", null)).reason()).isNull();
        // MEMBER → 없음: 해제
        assertStatus(() -> service.create("C001", 1, bare("TITLE_CHANGE", D, null, null, null)), HttpStatus.BAD_REQUEST,
                "발령 사유를 입력해 주세요");
        assertThat(service.create("C001", 1, bare("TITLE_CHANGE", D, null, null, "TEAM_LEADER")).after().jobTitleCode())
                .isEqualTo("TEAM_LEADER");
    }

    @Test
    void 해고_퇴직은_사유가_필요하고_자진_퇴사는_통과한다() {
        fake.retireReason("DISMISSAL_DISCIPLINE", "DISMISSAL");
        fake.retireReason("VOLUNTARY", "VOLUNTARY");
        assertStatus(() -> service.create("C001", 1, retire("DISMISSAL_DISCIPLINE", null)), HttpStatus.BAD_REQUEST,
                "발령 사유를 입력해 주세요(근로기준법 제23조 제1항, 제27조)");
        // 퇴직사유를 모르면 해고를 빠뜨리지 않게 필수로 본다
        assertStatus(() -> service.create("C001", 1, retire(null, null)), HttpStatus.BAD_REQUEST, "발령 사유를 입력해 주세요");
        AppointmentView v = service.create("C001", 1, retire("VOLUNTARY", null));
        assertThat(v.retireReasonCode()).isEqualTo("VOLUNTARY");
        assertThat(v.after().status()).isEqualTo(EmpStatus.RETIRED);
        assertThat(service.create("C001", 1, retire("DISMISSAL_DISCIPLINE", "취업규칙 제50조 위반")).reason())
                .isEqualTo("취업규칙 제50조 위반");
        // 퇴직사유는 퇴직 발령에만
        assertStatus(() -> service.create("C001", 1, new AppointmentRequest("TRANSFER", D, DEPT_B, null, null, "r", null,
                null, "VOLUNTARY")), HttpStatus.BAD_REQUEST, "퇴직 발령에만");
    }

    @Test
    void 관리자가_추가한_강등_포상_코드를_바로_쓴다() {
        fake.adminApptType("DEMOTION", "강등", "GRADE_CHANGE");
        fake.rule("DEMOTION", com.glassehr.code.CodeSysTypes.ReasonRule.REQUIRED, "근로기준법 제23조 제1항");
        fake.adminApptType("REWARD", "포상", "RECORD_ONLY");
        fake.code(CodeGroups.JOB_GRADE, "JUNIOR", 5);

        assertStatus(() -> service.create("C001", 1, bare("DEMOTION", D, null, "JUNIOR", null)), HttpStatus.BAD_REQUEST,
                "발령 사유를 입력해 주세요(근로기준법 제23조 제1항)");
        assertStatus(() -> service.create("C001", 1, req("DEMOTION", D, DEPT_B, "JUNIOR", null)), HttpStatus.BAD_REQUEST,
                "강등 발령에서는 소속");
        AppointmentView demo = service.confirm("C001", service.create("C001", 1,
                req("DEMOTION", D, null, "JUNIOR", null)).apptId());
        assertThat(demo.apptTypeCode()).isEqualTo("DEMOTION");
        assertThat(demo.after().jobGradeCode()).isEqualTo("JUNIOR");

        // 기록만: 사유 선택, 인사정보는 그대로
        AppointmentView reward = service.confirm("C001", service.create("C001", 1,
                bare("REWARD", D.plusDays(1), null, null, null)).apptId());
        assertThat(reward.after()).isEqualTo(reward.before());
        assertStatus(() -> service.create("C001", 1, req("REWARD", D.plusDays(2), DEPT_B, null, null)),
                HttpStatus.BAD_REQUEST, "포상 발령에서는 소속");
    }

    @Test
    void 규칙_행이_없으면_처리방식_기본값_선택으로_바꾸면_사유_없이_된다() {
        fake.rule("TRANSFER", com.glassehr.code.CodeSysTypes.ReasonRule.OPTIONAL, null);
        assertThat(service.create("C001", 1, bare("TRANSFER", D, DEPT_B, null, null)).reason()).isNull();
        fake.rule("RETURN", com.glassehr.code.CodeSysTypes.ReasonRule.REQUIRED, null);
        service.confirm("C001", service.create("C001", 1, leave(D.plusDays(1), D.plusDays(1), D.plusMonths(1))).apptId());
        // 근거 문구가 없으면 괄호를 붙이지 않는다
        assertThatThrownBy(() -> service.create("C001", 1, bare("RETURN", D.plusMonths(2), null, null, null)))
                .hasMessage("발령 사유를 입력해 주세요");
    }

    // ---------------------------------------------------------------- 수정·확정·삭제

    @Test
    void 미확정_발령은_고칠_수_있고_발령번호는_그대로다() {
        AppointmentView v = service.create("C001", 1, req("TRANSFER", D, DEPT_B, null, null));
        AppointmentView u = service.update("C001", v.apptId(), req("PROMOTION", D.plusDays(1), null, "MANAGER", null));
        assertThat(u.apptNo()).isEqualTo(v.apptNo());
        assertThat(u.apptTypeCode()).isEqualTo("PROMOTION");
        assertThat(u.after()).isEqualTo(new HrAppointment.Snapshot(DEPT_A, "MANAGER", "MEMBER", EmpStatus.ACTIVE));
    }

    @Test
    void 확정하면_확정일시를_남기고_다시_고치거나_지우거나_확정할_수_없다() {
        AppointmentView v = service.create("C001", 1, req("TRANSFER", D, DEPT_B, null, null));
        AppointmentView c = service.confirm("C001", v.apptId());
        assertThat(c.confirmed()).isTrue();
        assertThat(c.confirmedAt()).isEqualTo(LocalDateTime.of(2026, 11, 13, 10, 0));
        assertStatus(() -> service.update("C001", v.apptId(), req("TRANSFER", D, DEPT_B, null, null)), HttpStatus.CONFLICT,
                "고칠 수 없어요");
        assertStatus(() -> service.delete("C001", v.apptId()), HttpStatus.CONFLICT, "지울 수 없어요");
        assertStatus(() -> service.confirm("C001", v.apptId()), HttpStatus.CONFLICT, "확정된 발령");
        assertThat(store).containsKey(v.apptId());
    }

    @Test
    void 확정할_때_이전값을_다시_채우고_규칙을_다시_검사한다() {
        AppointmentView v = service.create("C001", 1, req("PROMOTION", D, null, "MANAGER", null));
        Employee e = emps.get(1L);
        when(e.getCurrentDeptId()).thenReturn(DEPT_B);
        AppointmentView c = service.confirm("C001", v.apptId());
        assertThat(c.before().deptId()).isEqualTo(DEPT_B);
        assertThat(c.after()).isEqualTo(new HrAppointment.Snapshot(DEPT_B, "MANAGER", "MEMBER", EmpStatus.ACTIVE));

        // #59: 이전 값은 사원 행이 아니라 발령일 기준 확정 이력에서 온다. 등록 뒤 같은 날 다른 전보가 먼저 확정되면
        // 확정할 때 이전 소속이 바뀌어 규칙(지금 소속과 달라야 함)을 다시 검사한다
        AppointmentView t = service.create("C001", 1, req("TRANSFER", D, DEPT_A, null, null));
        assertThat(t.before().deptId()).isEqualTo(DEPT_B);
        service.confirm("C001", service.create("C001", 1, req("TRANSFER", D, DEPT_A, null, null)).apptId());
        assertStatus(() -> service.confirm("C001", t.apptId()), HttpStatus.BAD_REQUEST, "같아요");
        assertThat(store.get(t.apptId()).isConfirmed()).isFalse();
    }

    @Test
    void 미확정_발령은_지울_수_있다() {
        AppointmentView v = service.create("C001", 1, req("TRANSFER", D, DEPT_B, null, null));
        service.delete("C001", v.apptId());
        assertThat(store).doesNotContainKey(v.apptId());
        assertStatus(() -> service.get("C001", v.apptId()), HttpStatus.NOT_FOUND, "발령이 없어요");
        assertStatus(() -> service.delete("C001", v.apptId()), HttpStatus.NOT_FOUND, "발령이 없어요");
    }

    // ---------------------------------------------------------------- 조회

    @Test
    void 목록은_확정여부_유형_기간으로_거른다() {
        emp(2, null);
        AppointmentView a = service.create("C001", 1, req("TRANSFER", D, DEPT_B, null, null));
        AppointmentView b = service.create("C001", 2, req("PROMOTION", D.plusDays(5), null, "MANAGER", null));
        service.confirm("C001", b.apptId());
        assertThat(service.search("C001", null, null, null, null, null)).extracting(AppointmentView::apptId)
                .containsExactly(a.apptId(), b.apptId());
        assertThat(service.search("C001", true, null, null, null, null)).extracting(AppointmentView::apptId)
                .containsExactly(b.apptId());
        assertThat(service.search("C001", null, "TRANSFER", null, null, null)).extracting(AppointmentView::apptId)
                .containsExactly(a.apptId());
        assertThat(service.search("C001", null, null, D.plusDays(1), D.plusDays(5), null)).extracting(AppointmentView::apptId)
                .containsExactly(b.apptId());
        assertThat(service.search("C001", null, null, D, D, null)).extracting(AppointmentView::apptId)
                .containsExactly(a.apptId());
        assertThat(service.listByEmployee("C001", 2)).extracting(AppointmentView::apptId).containsExactly(b.apptId());
        assertStatus(() -> service.search("C001", null, null, D, D.minusDays(1), null), HttpStatus.BAD_REQUEST, "종료일");
    }

    @Test
    void 부서_조건은_이전_또는_이후_소속이_그_부서인_발령이다() {
        emp(2, null);
        AppointmentView a = service.create("C001", 1, req("TRANSFER", D, DEPT_B, null, null));
        AppointmentView b = service.create("C001", 2, req("PROMOTION", D.plusDays(5), null, "MANAGER", null));
        // a: A→B 전보, b: A 소속 그대로 승진
        assertThat(service.search("C001", null, null, null, null, DEPT_B)).extracting(AppointmentView::apptId)
                .containsExactly(a.apptId());
        assertThat(service.search("C001", null, null, null, null, DEPT_A)).extracting(AppointmentView::apptId)
                .containsExactly(a.apptId(), b.apptId());
        assertThat(service.search("C001", null, null, null, null, DEPT_FUTURE)).isEmpty();
        assertStatus(() -> service.listByEmployee("C001", 99), HttpStatus.NOT_FOUND, "사원");
    }
    // ---------------------------------------------------------------- 퇴직 발령 → 퇴직일(2026-12-26)

    private AppointmentService serviceWithRetireMode(int mode) {
        com.glassehr.tenant.EnterSettingService settings = ApptTypeTestCodes.settings(1);
        when(settings.valueToday(any(), org.mockito.ArgumentMatchers.eq(com.glassehr.tenant.EnterSettingKey.HR_RETIRE_APPT_DATE_MODE)))
                .thenReturn(mode);
        CommonCodeRepository codes = (CommonCodeRepository) ReflectionTestUtils.getField(service, "codes");
        OrgDeptRepository depts = (OrgDeptRepository) ReflectionTestUtils.getField(service, "depts");
        return new AppointmentService(appointments, mock(HrAppointmentCancelRepository.class), employees, codes, depts,
                apptNos, mock(com.glassehr.org.OrgWriteLock.class), fake.rules(codes), settings, CLOCK);
    }

    @Test
    void 퇴직_발령_확정은_법인_설정_기준으로_근로자_명부_퇴직일을_채운다() {
        fake.retireReason("VOLUNTARY", "VOLUNTARY");
        for (int mode : new int[] {0, 1}) {
            AppointmentService s = serviceWithRetireMode(mode);
            com.glassehr.employee.EmployeeService hires = mock(com.glassehr.employee.EmployeeService.class);
            s.setHires(hires);
            long empId = 10 + mode;
            emp(empId, null);
            AppointmentView v = s.create("C001", empId, retire("VOLUNTARY", null));
            s.confirm("C001", v.apptId());
            // 0 = 발령일이 퇴직일(마지막 근무일), 1 = 발령일부터 퇴직이라 퇴직일은 전날
            org.mockito.Mockito.verify(hires).retireByAppointment("C001", empId, mode == 0 ? D : D.minusDays(1), "VOLUNTARY",
                    v.apptId());
        }
    }

    @Test
    void 퇴직_발령_뒤에_같은_날_전보를_확정해도_다음_날은_퇴직이다() {
        // 발령일이 퇴직일이면 퇴직은 다음 날 반영되므로, 같은 날 나중에 확정한 전보가 퇴직 상태를 덮어쓰지 않는다
        emp(30, D);
        service.confirm("C001", service.create("C001", 30, req("RETIREMENT", D, null, null, null)).apptId());
        service.confirm("C001", service.create("C001", 30, req("TRANSFER", D, DEPT_B, null, null)).apptId());
        assertThat(service.assignmentOn("C001", 30, D).deptId()).isEqualTo(DEPT_B);
        assertThat(service.assignmentOn("C001", 30, D).empStatus()).isEqualTo(EmpStatus.ACTIVE);
        assertThat(service.assignmentOn("C001", 30, D.plusDays(1)).empStatus()).isEqualTo(EmpStatus.RETIRED);
        // 퇴직 상태만 다음 날로 늦출 뿐, 같은 날 나중에 확정한 전보의 소속은 퇴직 뒤에도 유지한다(명부 마지막 소속)
        assertThat(service.assignmentOn("C001", 30, D.plusDays(1)).deptId()).isEqualTo(DEPT_B);
    }

    @Test
    void 퇴직_발령_뒤에_같은_날_확정한_휴직은_퇴직일까지만_휴직이다() {
        emp(31, D);
        AppointmentView ret = service.create("C001", 31, req("RETIREMENT", D, null, null, null));
        service.confirm("C001", ret.apptId());
        service.confirm("C001", service.create("C001", 31, leave(D, D, D.plusMonths(6))).apptId());
        assertThat(service.assignmentOn("C001", 31, D.plusDays(1)).empStatus()).isEqualTo(EmpStatus.RETIRED);
        var periods = service.leavePeriods("C001", 31, D, D.plusMonths(6));
        assertThat(periods).hasSize(1);
        assertThat(periods.get(0).endDate()).isEqualTo(D);
        assertThat(periods.get(0).endedByApptId()).isEqualTo(ret.apptId());

        // 퇴직일 다음 날 시작하는 휴직은 기간이 없다
        emp(32, D);
        service.confirm("C001", service.create("C001", 32, req("RETIREMENT", D, null, null, null)).apptId());
        service.confirm("C001", service.create("C001", 32, leave(D, D.plusDays(1), D.plusMonths(6))).apptId());
        assertThat(service.leavePeriods("C001", 32, D, D.plusMonths(6))).isEmpty();
    }

    @Test
    void 퇴직일이_발령일과_같으면_다음_날부터_퇴직이고_전날이면_발령일부터_퇴직이다() {
        // 근로자 명부 퇴직일(당일까지 재직)과 발령 이력의 재직상태가 하루도 어긋나지 않는다
        emp(20, D);
        service.confirm("C001", service.create("C001", 20, req("RETIREMENT", D, null, null, null)).apptId());
        assertThat(service.assignmentOn("C001", 20, D).empStatus()).isEqualTo(EmpStatus.ACTIVE);
        assertThat(service.assignmentOn("C001", 20, D.plusDays(1)).empStatus()).isEqualTo(EmpStatus.RETIRED);

        // '발령일부터 퇴직' 기준으로 퇴직 처리가 먼저 된 사원(퇴직일 = 발령일 전날)도 발령을 낼 수 있다
        emp(21, D.minusDays(1));
        service.confirm("C001", service.create("C001", 21, req("RETIREMENT", D, null, null, null)).apptId());
        assertThat(service.assignmentOn("C001", 21, D.minusDays(1)).empStatus()).isEqualTo(EmpStatus.ACTIVE);
        assertThat(service.assignmentOn("C001", 21, D).empStatus()).isEqualTo(EmpStatus.RETIRED);
        // 그보다 뒤 날짜는 여전히 막는다
        emp(22, D.minusDays(2));
        assertStatus(() -> service.create("C001", 22, req("RETIREMENT", D, null, null, null)), HttpStatus.BAD_REQUEST, "퇴직일");
    }

    @Test
    void 퇴직일을_못_채운_예전_퇴직_발령은_매일_반영에서_채운다() {
        fake.retireReason("VOLUNTARY", "VOLUNTARY");
        long apptId = service.create("C001", 1, retire("VOLUNTARY", null)).apptId();
        service.confirm("C001", apptId);
        com.glassehr.employee.EmployeeService hires = mock(com.glassehr.employee.EmployeeService.class);
        service.setHires(hires);
        service.syncEmployee("C001", 1);
        org.mockito.Mockito.verify(hires).retireByAppointment("C001", 1L, D, "VOLUNTARY", apptId);
    }
}
