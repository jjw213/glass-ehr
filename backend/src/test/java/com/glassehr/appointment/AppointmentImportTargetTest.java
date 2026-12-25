package com.glassehr.appointment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentDtos.AppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.code.AppointmentTypeRules;
import com.glassehr.code.AppointmentTypeRules.ApptCode;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CodeSysTypes.AppointmentType;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.NotConfirmableException;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.dataimport.ImportCsv;
import com.glassehr.dataimport.ImportTarget.Applied;
import com.glassehr.dataimport.ImportTarget.UndoItem;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeImportTarget;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.org.OrgWriteLock;
import jakarta.validation.Validation;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 과거 발령 이력 가져오기(#207)의 정상·오류 사례. 사번·날짜는 모두 명백한 가짜 값이다.
 */
class AppointmentImportTargetTest {

    private static final String HEADER = new String(ImportCsv.template(AppointmentImportTarget.COLUMNS),
            StandardCharsets.UTF_8).replace("﻿", "").lines().findFirst().orElseThrow();
    private static final RequestActor ACTOR = new RequestActor("hr1", RequestActor.Role.HR, "127.0.0.1", "C001");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);

    private AppointmentService appointments;
    private EmployeeRepository employees;
    private JdbcTemplate jdbc;
    private OrgWriteLock orgLock;
    private EmployeeImportTarget employeeImports;
    private AppointmentImportTarget target;
    private DataImportService svc;

    @BeforeEach
    void setUp() {
        appointments = mock(AppointmentService.class);
        employees = mock(EmployeeRepository.class);
        jdbc = mock(JdbcTemplate.class);
        orgLock = mock(OrgWriteLock.class);
        CommonCodeRepository codes = mock(CommonCodeRepository.class);
        AppointmentTypeRules apptTypes = mock(AppointmentTypeRules.class);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(anyString(), anyString())).thenReturn(List.of());
        CommonCode hire = code("HIRE", "입사", true);
        CommonCode grade = code("PROMO", "승진", true);
        CommonCode transfer = code("MOVE", "전보", true);
        CommonCode leave = code("LEAVE", "휴직", true);
        CommonCode returning = code("RETURN", "복직", true);
        CommonCode old = code("OLDX", "옛발령", false);
        List<CommonCode> types = List.of(hire, grade, transfer, leave, returning, old);
        List<CommonCode> grades = List.of(code("STAFF", "사원", true), code("SENIOR", "대리", true));
        List<CommonCode> leaveTypes = List.of(code("WORK_INJURY", "업무상 재해 휴업", true));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.APPOINTMENT_TYPE))
                .thenReturn(types);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.JOB_GRADE))
                .thenReturn(grades);
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.LEAVE_OF_ABSENCE_TYPE))
                .thenReturn(leaveTypes);
        when(apptTypes.find("C001", "HIRE")).thenReturn(Optional.of(new ApptCode(hire, AppointmentType.HIRE, null)));
        when(apptTypes.find("C001", "PROMO"))
                .thenReturn(Optional.of(new ApptCode(grade, AppointmentType.GRADE_CHANGE, null)));
        when(apptTypes.find("C001", "MOVE"))
                .thenReturn(Optional.of(new ApptCode(transfer, AppointmentType.TRANSFER, null)));
        when(apptTypes.find("C001", "LEAVE"))
                .thenReturn(Optional.of(new ApptCode(leave, AppointmentType.LEAVE, null)));
        when(apptTypes.find("C001", "RETURN"))
                .thenReturn(Optional.of(new ApptCode(returning, AppointmentType.RETURN, null)));
        when(apptTypes.find("C001", "OLDX"))
                .thenReturn(Optional.of(new ApptCode(old, AppointmentType.RECORD_ONLY, null)));
        when(employees.findByEnterCdAndEmpNo(anyString(), anyString())).thenReturn(Optional.empty());
        // 발령 이력이 없는 사원: 입사 2020-03-02, 지금 10번 부서 대리, 재직
        Employee e1 = employee(1L, "X0001", LocalDate.of(2020, 3, 2), 10L, "SENIOR", "ACTIVE");
        when(employees.findByEnterCdAndEmpNo("C001", "X0001")).thenReturn(Optional.of(e1));
        when(appointments.listByEmployee("C001", 1L)).thenReturn(List.of());
        // 이미 확정 발령(2022-01-01)이 있는 사원
        Employee e2 = employee(2L, "X0002", LocalDate.of(2019, 1, 2), 20L, "STAFF", "ACTIVE");
        when(employees.findByEnterCdAndEmpNo("C001", "X0002")).thenReturn(Optional.of(e2));
        AppointmentView confirmed = mock(AppointmentView.class);
        when(confirmed.confirmed()).thenReturn(true);
        when(confirmed.effectiveDate()).thenReturn(LocalDate.of(2022, 1, 1));
        when(appointments.listByEmployee("C001", 2L)).thenReturn(List.of(confirmed));
        when(appointments.assignmentOn("C001", 2L, LocalDate.of(2022, 1, 1)))
                .thenReturn(new AssignmentView(2L, LocalDate.of(2022, 1, 1), 20L, "STAFF", null, EmpStatus.ACTIVE));
        List<CommonCode> employmentTypes = List.of(code("REGULAR", "정규직", true));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc("C001", CodeGroups.EMPLOYMENT_TYPE))
                .thenReturn(employmentTypes);
        employeeImports = mock(EmployeeImportTarget.class);
        target = new AppointmentImportTarget(appointments, employees, apptTypes, codes,
                Validation.buildDefaultValidatorFactory().getValidator(), orgLock, jdbc, employeeImports,
                Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(), ZoneId.of("Asia/Seoul")));
        svc = new DataImportService(mock(ImportBatchStore.class));
    }

    private static CommonCode code(String code, String name, boolean active) {
        CommonCode c = mock(CommonCode.class);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(name);
        when(c.isActive()).thenReturn(active);
        return c;
    }

    private static Employee employee(long id, String no, LocalDate hire, Long dept, String grade, String status) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(no);
        when(e.getHireDate()).thenReturn(hire);
        when(e.getCurrentDeptId()).thenReturn(dept);
        when(e.getJobGradeCode()).thenReturn(grade);
        when(e.getJobTitleCode()).thenReturn(null);
        when(e.getEmpStatus()).thenReturn(status);
        return e;
    }

    /** 양식 열 순서: 사번,발령유형,발령일,발령후부서ID,발령후직급,발령후직책,사유,휴직시작일,휴직종료예정일,휴직유형,퇴직사유 */
    private static String row(String empNo, String type, String date, String dept, String grade, String reason) {
        return String.join(",", empNo, type, date, dept, grade, "", reason, "", "", "", "");
    }

    /**
     * 신규 입사자 행(#447). 뒤 신규 입사자 칸 순서: 사업장코드,성명,성별(M/F),생년월일,주소,종사업무,고용형태코드,근무지코드,
     * 계약시작일,계약종료일,1주소정근로시간(분). 이름·주소는 명백한 가짜 값.
     */
    private static String newHireRow(String empNo, String type, String date, String name, String gender,
            String birth) {
        return String.join(",", empNo, type, date, "10", "STAFF", "", "", "", "", "", "",
                "S01", name, gender, birth, "가상시 예시구 샘플로 1", "개발", "REGULAR", "", "", "", "");
    }

    private static String leaveRow(String empNo, String date, String start, String end, String leaveType) {
        return String.join(",", empNo, "LEAVE", date, "", "", "", "휴직", start, end, leaveType, "");
    }

    private static byte[] file(String... rows) {
        return ("﻿" + HEADER + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private static AppointmentView view(long id, String no) {
        AppointmentView v = mock(AppointmentView.class);
        when(v.apptId()).thenReturn(id);
        when(v.apptNo()).thenReturn(no);
        return v;
    }

    private List<String> errors(Preview p, int index) {
        return p.rows().get(index).errors();
    }

    @Test
    void 입사부터_현재_정보까지_이어지는_발령은_파일_순서대로_등록하고_확정한다() {
        AppointmentView a = view(101L, "A-101");
        AppointmentView b = view(102L, "A-102");
        when(appointments.create(eq("C001"), eq(1L), any())).thenReturn(a, b);
        when(appointments.confirm("C001", 101L)).thenReturn(a);
        when(appointments.confirm("C001", 102L)).thenReturn(b);
        byte[] f = file(row("X0001", "입사", "2020-03-02", "10", "사원", ""),
                row("X0001", "PROMO", "2023-01-01", "", "대리", "정기 승진"));

        Preview p = svc.preview(target, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();

        Confirmed c = svc.confirm(target, "C001", f, "appt.csv", ACTOR);
        assertThat(c.created()).isEqualTo(2);
        assertThat(c.labels()).containsExactly("X0001 A-101", "X0001 A-102");
        InOrder order = inOrder(orgLock, appointments);
        order.verify(orgLock).acquire();
        order.verify(appointments).create(eq("C001"), eq(1L), eq(new AppointmentRequest("HIRE",
                LocalDate.of(2020, 3, 2), 10L, "STAFF", null, null, null, null, null)));
        order.verify(appointments).confirm("C001", 101L);
        order.verify(appointments).create(eq("C001"), eq(1L), any());
        order.verify(appointments).confirm("C001", 102L);
    }

    @Test
    void 휴직_유형을_코드나_이름으로_해석해_과거_휴직_발령에_전달한다() {
        AppointmentView leave = view(201L, "A-201");
        AppointmentView returning = view(202L, "A-202");
        when(appointments.create(eq("C001"), eq(2L), any())).thenReturn(leave, returning);
        when(appointments.confirm("C001", 201L)).thenReturn(leave);
        when(appointments.confirm("C001", 202L)).thenReturn(returning);
        byte[] f = file(
                leaveRow("X0002", "2023-01-01", "2023-01-02", "2023-06-30", "업무상 재해 휴업"),
                row("X0002", "RETURN", "2023-07-01", "", "", "복직"));

        Preview p = svc.preview(target, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
        svc.confirm(target, "C001", f, "appt.csv", ACTOR);

        verify(appointments).create("C001", 2L, new AppointmentRequest("LEAVE", LocalDate.of(2023, 1, 1),
                null, null, null, "휴직", LocalDate.of(2023, 1, 2), LocalDate.of(2023, 6, 30), null,
                "WORK_INJURY"));
    }

    @Test
    void 마지막_발령_결과가_사원_현재_정보와_다르면_마지막_행을_막는다() {
        // 입사 때 사원(STAFF)으로 끝나지만 사원은 지금 대리(SENIOR)다.
        byte[] f = file(row("X0001", "HIRE", "2020-03-02", "10", "STAFF", ""));
        Preview p = svc.preview(target, "C001", f);
        assertThat(p.confirmable()).isFalse();
        assertThat(errors(p, 0)).singleElement().asString().contains("사원 현재 정보와 달라요").contains("직급")
                .doesNotContain("소속");
        assertThatThrownBy(() -> svc.confirm(target, "C001", f, "appt.csv", ACTOR))
                .isInstanceOf(NotConfirmableException.class);
        verify(appointments, never()).create(anyString(), anyLong(), any());
    }

    @Test
    void 신규_입사자와_기존_사원이_섞인_파일은_신규_사원_수를_따로_보이고_한_번에_확정한다() {
        AppointmentView a = view(101L, "A-101");
        when(appointments.create(eq("C001"), eq(1L), any())).thenReturn(a);
        when(appointments.confirm("C001", 101L)).thenReturn(a);
        AppointmentView hired = view(201L, "A-201");
        when(hired.empId()).thenReturn(50L);
        when(appointments.createNewHire(eq("C001"), any(), eq(ACTOR))).thenReturn(hired);
        when(appointments.confirm("C001", 201L)).thenReturn(hired);
        Employee created = employee(50L, "S01-2026-007", LocalDate.of(2026, 12, 1), 10L, "STAFF", "ACTIVE");
        org.mockito.Mockito.doReturn(Optional.of(created)).when(employees).findByEnterCdAndEmpId("C001", 50L);
        byte[] f = file(row("X0001", "HIRE", "2020-03-02", "10", "SENIOR", ""),
                newHireRow("", "입사", "2026-12-01", "가상신입", "F", "1999-02-03"));

        Preview p = svc.preview(target, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
        assertThat(p.summary()).containsExactly("신규 사원 1명 생성");
        assertThat(p.rows().get(1).values()).containsEntry("성명", "가상신입");

        Confirmed c = svc.confirm(target, "C001", f, "appt.csv", ACTOR);
        assertThat(c.labels()).containsExactly("X0001 A-101", "S01-2026-007 A-201");
        org.mockito.ArgumentCaptor<AppointmentDtos.NewHireRequest> req =
                org.mockito.ArgumentCaptor.forClass(AppointmentDtos.NewHireRequest.class);
        verify(appointments).createNewHire(eq("C001"), req.capture(), eq(ACTOR));
        assertThat(req.getValue().employee().hireDate()).isEqualTo(LocalDate.of(2026, 12, 1));
        assertThat(req.getValue().employee().name()).isEqualTo("가상신입");
        assertThat(req.getValue().employee().employmentTypeCode()).isEqualTo("REGULAR");
        assertThat(req.getValue().employee().rrn()).isNull();
        assertThat(req.getValue().employee().deptId()).isNull();
        assertThat(req.getValue().appointment()).isEqualTo(new AppointmentRequest("HIRE", LocalDate.of(2026, 12, 1),
                10L, "STAFF", null, null, null, null, null));
        verify(appointments).confirm("C001", 201L);
        verify(employeeImports, org.mockito.Mockito.atLeastOnce()).checkNewEmployee(eq("C001"), any(), any());
    }

    @Test
    void 같은_파일_안_성명과_생년월일이_같은_신규_입사자는_경고하되_확정은_막지_않는다() {
        Preview p = svc.preview(target, "C001", file(
                newHireRow("", "HIRE", "2026-12-01", "가상중복", "M", "1990-01-01"),
                newHireRow("", "HIRE", "2026-12-01", "가상중복", "M", "1990-01-01"),
                newHireRow("", "HIRE", "2026-12-01", "가상중복", "M", "1991-01-01")));
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
        assertThat(p.rows().get(0).warnings()).isEmpty();
        assertThat(p.rows().get(1).warnings()).anyMatch(s -> s.contains("2행과 성명·생년월일이 같아요"));
        assertThat(p.rows().get(2).warnings()).isEmpty();
        assertThat(p.summary()).containsExactly("신규 사원 3명 생성");
    }

    @Test
    void 신규_입사자_칸_오류_사례() {
        org.mockito.Mockito.doAnswer(inv -> {
            com.glassehr.dataimport.ImportRow r = inv.getArgument(2);
            r.error("없는 사업장이에요: S01");
            return null;
        }).when(employeeImports).checkNewEmployee(eq("C001"), any(), any());
        Preview p = svc.preview(target, "C001", file(
                newHireRow("X0001", "HIRE", "2020-03-02", "가상", "F", "1999-01-01"),   // 사번과 신규 칸을 함께 씀
                newHireRow("", "PROMO", "2026-12-01", "가상", "F", "1999-01-01"),       // 입사가 아닌데 사번 없음
                newHireRow("", "HIRE", "2026-12-01", "가상", "X", "1999-01-01"),        // 성별 형식
                newHireRow("", "HIRE", "2026-12-01", "", "F", "1999-01-01"),            // 성명 없음
                newHireRow("", "HIRE", "2026-12-01", "가상", "F", "1999-02-30"),        // 생년월일 형식
                row("", "HIRE", "2026-12-01", "10", "STAFF", ""),                       // 사번도 신규 칸도 없음
                newHireRow("", "HIRE", "2026-12-01", "가상사업장", "F", "1999-01-01")));  // 사업장·명부 검사 실패
        assertThat(p.confirmable()).isFalse();
        assertThat(p.summary()).isEmpty();
        assertThat(errors(p, 0)).anyMatch(s -> s.contains("사번이 있는 행에는 신규 입사자 칸"));
        assertThat(errors(p, 1)).anyMatch(s -> s.contains("신규 입사자의 입사 발령뿐"));
        assertThat(errors(p, 2)).anyMatch(s -> s.contains("성별은 M 또는 F"));
        assertThat(errors(p, 3)).anyMatch(s -> s.contains("성명을 입력해 주세요"));
        assertThat(errors(p, 4)).anyMatch(s -> s.contains("생년월일 날짜가 올바르지 않아요"));
        assertThat(errors(p, 5)).anyMatch(s -> s.contains("사번을 써 주세요"));
        assertThat(errors(p, 6)).anyMatch(s -> s.contains("없는 사업장"));
    }

    @Test
    void 신규_사원을_만든_가져오기를_되돌리면_발령과_사원을_함께_지운다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_appointment"), eq(Long.class), eq("C001"),
                anyLong())).thenAnswer(inv -> List.of(((Long) inv.getArgument(3)) == 9L ? 50L : 1L));
        when(jdbc.queryForList(startsWith("SELECT new_hire_yn"), eq(String.class), eq("C001"), eq(9L)))
                .thenReturn(List.of("Y"));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM hr_appointment"), eq(Integer.class), eq("C001"),
                anyLong(), anyLong())).thenReturn(0);

        target.undoBatch("C001", List.of(new UndoItem(3, 9L, "S01-2026-007 A-9"),
                new UndoItem(2, 7L, "X0001 A-7")), ACTOR);

        InOrder order = inOrder(jdbc);
        order.verify(jdbc).update("DELETE FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", "C001", 9L);
        order.verify(jdbc).update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", "C001", 50L);
        verify(appointments, never()).syncEmployee("C001", 50L);
        verify(appointments).syncEmployee("C001", 1L);
        verify(jdbc, never()).update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", "C001", 1L);
    }

    @Test
    void 가져오기로_만든_신규_사원에_다른_데이터가_붙으면_되돌리지_않는다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_appointment"), eq(Long.class), eq("C001"), eq(9L)))
                .thenReturn(List.of(50L));
        when(jdbc.queryForList(startsWith("SELECT new_hire_yn"), eq(String.class), eq("C001"), eq(9L)))
                .thenReturn(List.of("Y"));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM hr_appointment"), eq(Integer.class), eq("C001"),
                eq(50L), eq(9L))).thenReturn(0);
        when(jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", "C001", 50L))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("fk"));

        assertThatThrownBy(() -> target.undoBatch("C001", List.of(new UndoItem(3, 9L, "S01-2026-007 A-9")), ACTOR))
                .isInstanceOfSatisfying(DataImportException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("3행(S01-2026-007 A-9)").contains("신규 사원");
                });
    }

    @Test
    void 가져오기로_만든_신규_사원이_보존기한_남은_퇴직자면_되돌리지_않는다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_appointment"), eq(Long.class), eq("C001"), eq(9L)))
                .thenReturn(List.of(50L));
        when(jdbc.queryForList(startsWith("SELECT CASE WHEN retire_date"), eq(Integer.class), eq("C001"), eq(50L)))
                .thenReturn(List.of(1));
        when(jdbc.queryForList(startsWith("SELECT new_hire_yn"), eq(String.class), eq("C001"), eq(9L)))
                .thenReturn(List.of("Y"));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM hr_appointment"), eq(Integer.class), eq("C001"),
                eq(50L), eq(9L))).thenReturn(0);

        assertThatThrownBy(() -> target.undoBatch("C001", List.of(new UndoItem(3, 9L, "S01-2026-007 A-9")), ACTOR))
                .isInstanceOfSatisfying(DataImportException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getMessage()).contains("3행(S01-2026-007 A-9)").contains("보존기한");
                });
        verify(jdbc, never()).update(startsWith("DELETE FROM hr_appointment"), any(Object[].class));
        verify(jdbc, never()).update(startsWith("DELETE FROM employee"), any(Object[].class));
    }

    @Test
    void 행별_오류_사례() {
        Preview p = svc.preview(target, "C001", file(
                row("X9999", "HIRE", "2020-03-02", "10", "STAFF", ""),          // 없는 사번
                row("X0002", "PROMO", "2021-05-01", "", "SENIOR", "승진"),      // 기존 확정 발령보다 앞섬
                row("X0002", "PROMO", "2027-01-01", "", "SENIOR", "승진"),      // 오늘 이후
                row("X0001", "MOVE", "2021-01-01", "11", "", "조직 개편"),      // 이력 없는데 입사 발령 없음
                row("X0001", "NOPE", "2021-01-01", "", "", ""),                 // 없는 발령유형 코드
                row("X0001", "OLDX", "2021-01-01", "", "", "")));               // 쓰지 않는 발령유형
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(6);
        assertThat(errors(p, 0)).anyMatch(s -> s.contains("없는 사번"));
        assertThat(errors(p, 1)).anyMatch(s -> s.contains("이미 확정된 발령(2022-01-01)"));
        assertThat(errors(p, 2)).anyMatch(s -> s.contains("오늘 이후"));
        assertThat(errors(p, 3)).anyMatch(s -> s.contains("입사 발령부터"));
        assertThat(errors(p, 4)).anyMatch(s -> s.contains("없는 발령유형"));
        assertThat(errors(p, 5)).anyMatch(s -> s.contains("사용하지 않는 발령유형"));
    }

    @Test
    void 입사일과_다른_입사_발령과_발령일_역순은_오류다() {
        Preview wrongHire = svc.preview(target, "C001", file(row("X0001", "HIRE", "2020-03-03", "10", "SENIOR", "")));
        assertThat(errors(wrongHire, 0)).anyMatch(s -> s.contains("입사일(2020-03-02)과 같아야"));

        Preview reversed = svc.preview(target, "C001", file(
                row("X0002", "PROMO", "2024-01-01", "", "SENIOR", "승진"),
                row("X0002", "PROMO", "2023-01-01", "", "STAFF", "강등")));
        assertThat(errors(reversed, 1)).anyMatch(s -> s.contains("발령일 순서로"));
    }

    @Test
    void 이미_이력이_있는_사원은_기존_확정_발령_뒤로_이어_쓸_수_있다() {
        // X0002: 2022-01-01 기준 20번 부서 사원. 2024-01-01 승진 뒤 다시 강등해 지금 값(STAFF)과 같다.
        Preview p = svc.preview(target, "C001", file(
                row("X0002", "PROMO", "2024-01-01", "", "SENIOR", "승진"),
                row("X0002", "PROMO", "2025-01-01", "", "STAFF", "강등")));
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
    }

    @Test
    void 저장_중_발령_규칙_위반은_사번을_붙여_돌려준다() {
        when(appointments.create(eq("C001"), eq(1L), any()))
                .thenThrow(new AppointmentException(HttpStatus.BAD_REQUEST, "없는 부서예요"));
        byte[] f = file(row("X0001", "HIRE", "2020-03-02", "10", "SENIOR", ""));
        assertThatThrownBy(() -> svc.confirm(target, "C001", f, "appt.csv", ACTOR))
                .isInstanceOfSatisfying(DataImportException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getMessage()).contains("2행").contains("X0001").contains("없는 부서");
                });
    }

    @Test
    void 가져온_발령은_되돌리면_지우고_사원_현재_값을_다시_맞춘다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_appointment"), eq(Long.class), eq("C001"), eq(7L)))
                .thenReturn(List.of(1L));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM hr_appointment"), eq(Integer.class), eq("C001"),
                eq(1L), eq(7L))).thenReturn(0);
        target.undo("C001", 7L, "X0001 A-7", ACTOR);
        verify(jdbc).update("DELETE FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", "C001", 7L);
        verify(appointments).syncEmployee("C001", 1L);
    }

    @Test
    void 같은_사원의_가져온_발령은_모두_지운_뒤_현재_값을_한_번만_맞춘다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_appointment"), eq(Long.class), eq("C001"),
                anyLong())).thenReturn(List.of(1L));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM hr_appointment"), eq(Integer.class), eq("C001"),
                eq(1L), eq(8L))).thenReturn(0);

        target.undoBatch("C001", List.of(new UndoItem(3, 8L, "X0001 A-8"),
                new UndoItem(2, 7L, "X0001 A-7")), ACTOR);

        InOrder order = inOrder(jdbc, appointments);
        order.verify(jdbc).update("DELETE FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", "C001", 8L);
        order.verify(jdbc).update("DELETE FROM hr_appointment WHERE enter_cd = ? AND appt_id = ?", "C001", 7L);
        order.verify(appointments).syncEmployee("C001", 1L);
    }

    @Test
    void 가져온_뒤_다른_발령이_생기면_되돌리지_않는다() {
        when(jdbc.queryForList(startsWith("SELECT emp_id FROM hr_appointment"), eq(Long.class), eq("C001"), eq(7L)))
                .thenReturn(List.of(1L));
        when(jdbc.queryForObject(startsWith("SELECT COUNT(*) FROM hr_appointment"), eq(Integer.class), eq("C001"),
                eq(1L), eq(7L))).thenReturn(1);
        assertThatThrownBy(() -> target.undo("C001", 7L, "X0001 A-7", ACTOR))
                .isInstanceOfSatisfying(DataImportException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(jdbc, never()).update(startsWith("DELETE"), any(Object[].class));
        verify(appointments, never()).syncEmployee(anyString(), anyLong());
    }

    @Test
    void 확정하면_사원_id를_가져온_기록에_남긴다() {
        AppointmentView a = view(101L, "A-101");
        when(appointments.create(eq("C001"), eq(1L), any())).thenReturn(a);
        when(appointments.confirm("C001", 101L)).thenReturn(a);
        AppointmentImportTarget.Item item = new AppointmentImportTarget.Item(1L, "X0001",
                new AppointmentRequest("HIRE", LocalDate.of(2020, 3, 2), 10L, "SENIOR", null, null, null, null, null));
        assertThat(target.apply("C001", item, ACTOR)).isEqualTo(new Applied(101L, "X0001 A-101", 1L));
    }
}
