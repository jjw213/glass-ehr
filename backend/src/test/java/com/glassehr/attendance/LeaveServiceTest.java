package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.LeaveDtos.CreateRequest;
import com.glassehr.attendance.LeaveDtos.LeaveView;
import com.glassehr.attendance.LeaveDtos.ProofUpload;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import com.glassehr.attendance.WorkHoursService.ScheduledDay;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.AttendanceLeaveType;
import com.glassehr.code.AttendanceLeaveTypeRepository;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodStore;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

/** 휴가 신청·잔여·팀 현황(#34). 사원·날짜는 가짜 값(2099년), 연차 일수는 시험 값(법정 정답 아님). */
class LeaveServiceTest {

    private static final String ENTER = "C001";
    /** 2099-03-02(월) 09:00 KST */
    private static final Instant NOW = Instant.parse("2099-03-02T00:00:00Z");
    private static final LocalDate MON = LocalDate.of(2099, 3, 9);

    private LeaveRequestRepository requests;
    private LeaveRequestDayRepository days;
    private EmployeeRepository employees;
    private CommonCodeRepository codes;
    private AttendanceLeaveTypeRepository leaveTypes;
    private WorkHoursService workHours;
    private AnnualLeaveLedgerMapper ledger;
    private ApprovalService approvals;
    private LeaveService service;
    private final List<LeaveRequestDay> savedDays = new ArrayList<>();

    private final AuthUser self = new AuthUser("T001", ENTER, ENTER, "user5", 5L, Set.of(),
            Set.of(Permission.EMP_READ_SELF), Set.of(), "127.0.0.1");

    @BeforeEach
    void setUp() {
        requests = mock(LeaveRequestRepository.class);
        days = mock(LeaveRequestDayRepository.class);
        employees = mock(EmployeeRepository.class);
        codes = mock(CommonCodeRepository.class);
        leaveTypes = mock(AttendanceLeaveTypeRepository.class);
        workHours = mock(WorkHoursService.class);
        ledger = mock(AnnualLeaveLedgerMapper.class);
        approvals = mock(ApprovalService.class);
        Employee emp = mock(Employee.class);
        when(emp.getHireDate()).thenReturn(LocalDate.of(2098, 1, 1));
        when(emp.getCurrentDeptId()).thenReturn(10L);
        when(employees.findForUpdate(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(employees.findByEnterCdAndEmpId(ENTER, 5L)).thenReturn(Optional.of(emp));
        when(requests.saveAndFlush(any())).thenAnswer(inv -> {
            LeaveRequest r = inv.getArgument(0);
            ReflectionTestUtils.setField(r, "requestId", 77L);
            return r;
        });
        when(days.saveAllAndFlush(any())).thenAnswer(inv -> {
            List<LeaveRequestDay> list = new ArrayList<>(inv.getArgument(0));
            savedDays.addAll(list);
            return list;
        });
        when(approvals.submit(anyString(), anyString(), anyLong(), anyString(), anyLong())).thenReturn(300L);
        WorkPeriodStore store = mock(WorkPeriodStore.class);
        when(store.stage(any(), any(), any())).thenReturn(Optional.empty());
        when(store.lockStage(any(), any(), any(), any())).thenReturn("OPEN");
        service = new LeaveService(requests, days, employees, codes, leaveTypes, workHours,
                new AnnualLeaveUsage(ledger, requests, days), approvals, new WorkPeriodGuard(store),
                Clock.fixed(NOW, ZoneOffset.UTC));
        leaveType("AL", "연차", "ANNUAL", null, false, null);
        leaveType("FAM", "경조사", "COMPANY", true, false, new BigDecimal("2"));
        leaveType("SICK", "병가", "UNPAID", false, true, null);
        // 연차 3일, 2099-01-01 발생 ~ 2099-12-31 사용.
        when(ledger.findEntries(ENTER, 5L)).thenReturn(List.of(new LedgerRow(1L, 5L, "ACCRUAL", "HIRE_DATE", "ANNUAL",
                LocalDate.of(2099, 1, 1), LocalDate.of(2099, 1, 1), 3, 1, LocalDate.of(2098, 1, 1),
                LocalDate.of(2098, 12, 31), LocalDate.of(2099, 12, 31), "test", null, "test", null)));
        // 월·화·수(공휴일)·목·금, 소정근로 480분.
        when(workHours.scheduledDays(eq(ENTER), eq(5L), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            List<ScheduledDay> list = new ArrayList<>();
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
                boolean weekend = d.getDayOfWeek().getValue() >= 6;
                boolean holiday = d.equals(MON.plusDays(2));
                DayKind k = weekend || holiday ? DayKind.HOLIDAY : DayKind.WORKDAY;
                list.add(new ScheduledDay(d, k, true, k == DayKind.WORKDAY ? 480 : 0));
            }
            return list;
        });
    }

    private void leaveType(String code, String name, String process, Boolean paid, boolean proof, BigDecimal limit) {
        CommonCode c = mock(CommonCode.class);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(name);
        when(c.getProcessType()).thenReturn(process);
        when(c.isActive()).thenReturn(true);
        when(codes.findByEnterCdAndGroupCodeAndCode(ENTER, CodeGroups.LEAVE_TYPE, code)).thenReturn(Optional.of(c));
        AttendanceLeaveType t = mock(AttendanceLeaveType.class);
        when(t.isUnitDay()).thenReturn(true);
        when(t.isUnitHalfDay()).thenReturn(!"FAM".equals(code));
        when(t.getPaid()).thenReturn(paid);
        when(t.isProofRequired()).thenReturn(proof);
        when(t.getAnnualLimitDays()).thenReturn(limit);
        when(leaveTypes.findByEnterCdAndCode(ENTER, code)).thenReturn(Optional.of(t));
    }

    private static CreateRequest req(String code, LeaveRequest.Unit unit, LocalDate from, LocalDate to) {
        return new CreateRequest(code, unit, from, to, null, null);
    }

    private static void assertStatus(Throwable t, HttpStatus status) {
        assertThat(t).isInstanceOf(AttendanceException.class);
        assertThat(((AttendanceException) t).status()).isEqualTo(status);
    }

    @Test
    void 휴일이_든_기간은_소정근로일만_휴가일로_잡고_차감한다() {
        LeaveView v = service.request(self, req("AL", LeaveRequest.Unit.DAY, MON, MON.plusDays(3)));
        assertThat(v.days()).isEqualTo("3");
        assertThat(v.paid()).isTrue();
        assertThat(v.approvalId()).isEqualTo(300L);
        assertThat(savedDays).extracting(LeaveRequestDay::getLeaveDate)
                .containsExactly(MON, MON.plusDays(1), MON.plusDays(3));
        assertThat(savedDays).allSatisfy(d -> assertThat(d.getLeaveMinutes()).isEqualTo(480));
        verify(approvals).submit(eq(ENTER), eq(LeaveApprovalHandler.REQUEST_TYPE), eq(77L), anyString(), eq(5L));
    }

    @Test
    void 휴일만_있는_기간은_400() {
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.DAY, MON.plusDays(5),
                MON.plusDays(6)))).satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
        verify(requests, never()).saveAndFlush(any());
    }

    @Test
    void 연차_잔여일수를_넘으면_409() {
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.DAY, MON, MON.plusDays(4))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT))
                .hasMessageContaining("잔여일수");
        verify(approvals, never()).submit(anyString(), anyString(), anyLong(), anyString(), anyLong());
    }

    @Test
    void 결재_중인_연차도_잔여에서_뺀다() {
        LeaveRequest pending = mock(LeaveRequest.class);
        when(pending.getRequestId()).thenReturn(50L);
        when(requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(ENTER, 5L,
                LeaveRequest.ProcessType.ANNUAL, LeaveRequest.Status.IN_PROGRESS)).thenReturn(List.of(pending));
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 50L)).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 50L, MON.plusDays(14), LeaveKind.FULL_DAY, 480, 1, 1),
                new LeaveRequestDay(ENTER, 50L, MON.plusDays(15), LeaveKind.FULL_DAY, 480, 1, 1)));
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.DAY, MON, MON.plusDays(1))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
        // 하루는 된다.
        assertThat(service.request(self, req("AL", LeaveRequest.Unit.DAY, MON, MON)).days()).isEqualTo("1");
    }

    @Test
    void 반차는_반나절_분과_반일_차감이고_하루만() {
        LeaveView v = service.request(self, req("AL", LeaveRequest.Unit.HALF_PM, MON, MON));
        assertThat(v.days()).isEqualTo("1/2");
        assertThat(savedDays.get(0).getLeaveKind()).isEqualTo(LeaveKind.HALF_DAY_PM);
        assertThat(savedDays.get(0).getLeaveMinutes()).isEqualTo(240);
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.HALF_AM, MON, MON.plusDays(1))))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
    }

    @Test
    void 허용하지_않는_단위는_400() {
        assertThatThrownBy(() -> service.request(self, req("FAM", LeaveRequest.Unit.HALF_AM, MON, MON)))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
    }

    @Test
    void 약정휴가_연간_한도를_넘으면_409() {
        LeaveRequest used = mock(LeaveRequest.class);
        when(used.getRequestId()).thenReturn(60L);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq("FAM"), anyCollection(), any(), any()))
                .thenReturn(List.of(used));
        when(days.findDays(eq(ENTER), eq(List.of(60L)), any(), any())).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 60L, LocalDate.of(2099, 1, 5), LeaveKind.FULL_DAY, 480, 1, 1)));
        assertThatThrownBy(() -> service.request(self, req("FAM", LeaveRequest.Unit.DAY, MON, MON.plusDays(1))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT))
                .hasMessageContaining("한도");
        LeaveView ok = service.request(self, req("FAM", LeaveRequest.Unit.DAY, MON, MON));
        assertThat(ok.paid()).isTrue();
        assertThat(ok.processType()).isEqualTo("COMPANY");
    }

    @Test
    void 증빙이_필요한_휴가는_증빙_없이_400_PDF는_받는다() {
        assertThatThrownBy(() -> service.request(self, req("SICK", LeaveRequest.Unit.DAY, MON, MON)))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
        String pdf = Base64.getEncoder().encodeToString("%PDF-1.4 fake".getBytes());
        LeaveView v = service.request(self, new CreateRequest("SICK", LeaveRequest.Unit.DAY, MON, MON, "진료",
                new ProofUpload("note.pdf", pdf)));
        assertThat(v.hasProof()).isTrue();
        assertThat(v.paid()).isFalse();
        String txt = Base64.getEncoder().encodeToString("hello".getBytes());
        assertThatThrownBy(() -> service.request(self, new CreateRequest("SICK", LeaveRequest.Unit.DAY, MON, MON,
                null, new ProofUpload("a.txt", txt)))).satisfies(t -> assertStatus(t, HttpStatus.UNSUPPORTED_MEDIA_TYPE));
    }

    @Test
    void 같은_날_결재_중이거나_승인된_휴가가_있으면_409() {
        LeaveRequest other = mock(LeaveRequest.class);
        when(other.getRequestId()).thenReturn(40L);
        when(requests.findOverlapping(eq(ENTER), eq(List.of(5L)), anyCollection(), any(), any()))
                .thenReturn(List.of(other));
        when(days.findDays(eq(ENTER), eq(List.of(40L)), any(), any())).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 40L, MON.plusDays(1), LeaveKind.FULL_DAY, 480, 1, 1)));
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.DAY, MON, MON.plusDays(1))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
    }

    @Test
    void 법정휴가와_다른_사원_조회와_다른_부서_현황은_막는다() {
        leaveType("MAT", "출산전후휴가", "STATUTORY", null, false, null);
        assertThatThrownBy(() -> service.request(self, req("MAT", LeaveRequest.Unit.DAY, MON, MON)))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.list(self, 6L, MON, MON))
                .satisfies(t -> assertStatus(t, HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> service.team(self, 99L, MON, MON))
                .satisfies(t -> assertStatus(t, HttpStatus.FORBIDDEN));
    }

    @Test
    void 잔여_조회는_결재_중을_뺀_오늘_쓸_수_있는_일수() {
        LeaveRequest pending = mock(LeaveRequest.class);
        when(pending.getRequestId()).thenReturn(50L);
        when(requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(ENTER, 5L,
                LeaveRequest.ProcessType.ANNUAL, LeaveRequest.Status.IN_PROGRESS)).thenReturn(List.of(pending));
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 50L)).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 50L, MON, LeaveKind.HALF_DAY_AM, 240, 1, 2)));
        LeaveDtos.BalanceView b = service.balance(self, 5L);
        assertThat(b.annualRemainingToday()).isEqualTo("5/2");
        assertThat(b.grants()).singleElement().satisfies(g -> {
            assertThat(g.accrued()).isEqualTo("3");
            assertThat(g.pending()).isEqualTo("1/2");
        });
    }

    @Test
    void 팀_현황은_본인_부서_사원의_결재_중_승인_휴가() {
        Employee a = mock(Employee.class);
        when(a.getEmpId()).thenReturn(5L);
        when(a.getName()).thenReturn("가나다");
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, 10L)).thenReturn(List.of(a));
        LeaveRequest r = new LeaveRequest(ENTER, 5L, "AL", LeaveRequest.ProcessType.ANNUAL, true,
                LeaveRequest.Unit.DAY, MON, MON, 1, 1, "비공개 사유", null, "user5", MON.atStartOfDay());
        ReflectionTestUtils.setField(r, "requestId", 70L);
        when(requests.findOverlapping(eq(ENTER), anyCollection(), anyCollection(), eq(MON), eq(MON.plusDays(6))))
                .thenReturn(List.of(r));
        when(days.findDays(eq(ENTER), eq(List.of(70L)), any(), any())).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 70L, MON, LeaveKind.FULL_DAY, 480, 1, 1)));
        LeaveDtos.TeamView t = service.team(self, null, MON, MON.plusDays(6));
        assertThat(t.deptId()).isEqualTo(10L);
        assertThat(t.leaves()).singleElement().satisfies(l -> {
            assertThat(l.empName()).isEqualTo("가나다");
            assertThat(l.leaveTypeName()).isEqualTo("연차");
            assertThat(l.leaveDates()).containsExactly(MON);
        });
    }
}
