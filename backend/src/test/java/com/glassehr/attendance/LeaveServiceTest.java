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

import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalService;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.LeaveDtos.BirthInput;
import com.glassehr.attendance.LeaveDtos.CreateRequest;
import com.glassehr.attendance.StatutoryLeaveRules.MaternityRates;
import com.glassehr.familyleave.FamilyLeaveService;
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
import java.util.HashSet;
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
    private StatutoryLeaveLegalRates rates;
    private FamilyLeaveService familyLeave;
    private final AttendanceTypeRequestRepository typeRequests = mock(AttendanceTypeRequestRepository.class);
    private Employee emp;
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
        rates = mock(StatutoryLeaveLegalRates.class);
        familyLeave = mock(FamilyLeaveService.class);
        this.emp = emp;
        when(emp.getGender()).thenReturn("F");
        service = new LeaveService(requests, days, employees, codes, leaveTypes, workHours,
                new AnnualLeaveUsage(ledger, requests, days), approvals, new WorkPeriodGuard(store), rates,
                familyLeave, mock(LeaveGrantService.class), typeRequests, Clock.fixed(NOW, ZoneOffset.UTC));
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

    // ------------------------------------------------------------------ 법정휴가(#36)
    // 기준값은 시험 값이다(법정 정답은 StatutoryLeaveFixtureTest 가 tests/legal-fixtures 로 대조한다).

    private void statutoryType(String code, String name, String gender, Boolean paid) {
        leaveType(code, name, "STATUTORY", paid, false, null);
        AttendanceLeaveType t = leaveTypes.findByEnterCdAndCode(ENTER, code).orElseThrow();
        when(t.isUnitHalfDay()).thenReturn(false);
        when(t.getGenderLimit()).thenReturn(gender);
        when(t.getLegalBasis()).thenReturn("근거");
    }

    private static CreateRequest birthReq(String code, LocalDate from, LocalDate to, BirthInput birth) {
        return new CreateRequest(code, LeaveRequest.Unit.DAY, from, to, null, null, birth);
    }

    private void maternitySetup() {
        statutoryType("MATERNITY", "출산전후휴가", "F", null);
        when(rates.maternity(any())).thenReturn(new MaternityRates(90, 45, 120, 60, 100));
        when(rates.maternityPaidDays(any(), eq(false))).thenReturn(60);
    }

    @Test
    void 출산전후휴가는_달력일로_신청하고_유급_일수_뒤는_무급이다() {
        maternitySetup();
        LocalDate due = MON.plusDays(11);
        LeaveView v = service.request(self, birthReq("MATERNITY", MON, MON.plusDays(89),
                new BirthInput(due, null, null, null, null)));

        assertThat(v.processType()).isEqualTo("STATUTORY");
        assertThat(v.birth().dueDate()).isEqualTo(due);
        assertThat(savedDays).isNotEmpty();
        assertThat(savedDays).allSatisfy(d -> assertThat(d.isPaid())
                .isEqualTo(d.getLeaveDate().isBefore(MON.plusDays(60))));
        assertThat(savedDays).anyMatch(d -> !d.isPaid());
    }

    @Test
    void 출산전후휴가는_출산_후_최소_일수와_분할_사유와_대상을_검사한다() {
        maternitySetup();
        LocalDate due = MON.plusDays(11);
        // 출산(예정)일을 지나 끝나는데 산후 일수가 모자람
        assertThatThrownBy(() -> service.request(self, birthReq("MATERNITY", MON, MON.plusDays(40),
                new BirthInput(due, null, null, null, null))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
        // 출산 전에만 쓰는데 분할 사유가 없음
        assertThatThrownBy(() -> service.request(self, birthReq("MATERNITY", MON, MON.plusDays(3),
                new BirthInput(due, null, null, null, null))))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
        // 출산 전 사용이 산후 최소 일수를 침범
        assertThatThrownBy(() -> service.request(self, birthReq("MATERNITY", MON, MON.plusDays(60),
                new BirthInput(MON.plusDays(60), null, null, null, LeaveRequest.SplitReason.AGE_40_OR_OVER))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
        // 출산예정일 없음
        assertThatThrownBy(() -> service.request(self, req("MATERNITY", LeaveRequest.Unit.DAY, MON, MON)))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
        // 대상 성별 아님
        when(emp.getGender()).thenReturn("M");
        assertThatThrownBy(() -> service.request(self, birthReq("MATERNITY", MON, MON.plusDays(89),
                new BirthInput(due, null, null, null, null))))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
    }

    @Test
    void 배우자_출산휴가는_같은_출산의_사용일수를_합산하고_유급_일수까지만_유급이다() {
        statutoryType("SPOUSE_MATERNITY", "배우자 출산휴가", null, null);
        when(rates.spouse(any())).thenReturn(new StatutoryLeaveRules.SpouseRates(20, 120, 3, null));
        when(rates.spousePaidDays(any())).thenReturn(20);
        LocalDate birth = MON.minusDays(4);
        LeaveRequest prior = mock(LeaveRequest.class);
        when(prior.getBirthDate()).thenReturn(birth);
        when(prior.getDaysNum()).thenReturn(18L);
        when(prior.getDaysDen()).thenReturn(1L);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq("SPOUSE_MATERNITY"), anyCollection(), any(), any()))
                .thenReturn(List.of(prior));

        assertThatThrownBy(() -> service.request(self, birthReq("SPOUSE_MATERNITY", MON, MON.plusDays(4),
                new BirthInput(null, birth, null, null, null))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));

        LeaveView v = service.request(self, birthReq("SPOUSE_MATERNITY", MON, MON.plusDays(1),
                new BirthInput(null, birth, null, null, null)));
        assertThat(v.birth().birthDate()).isEqualTo(birth);
        assertThat(savedDays).hasSize(2).allMatch(LeaveRequestDay::isPaid);
        // 출산 정보 없으면 거부
        assertThatThrownBy(() -> service.request(self, req("SPOUSE_MATERNITY", LeaveRequest.Unit.DAY, MON, MON)))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
    }

    @Test
    void 예정일로_쓴_배우자_출산휴가는_실제_출산일_신청에도_합산한다() {
        statutoryType("SPOUSE_MATERNITY", "배우자 출산휴가", null, null);
        when(rates.spouse(any())).thenReturn(new StatutoryLeaveRules.SpouseRates(20, 120, 3, 50));
        when(rates.spousePaidDays(any())).thenReturn(20);
        LocalDate due = MON.minusDays(2);
        LocalDate birth = due.minusDays(3);
        LeaveRequest prior = mock(LeaveRequest.class);
        when(prior.getDueDate()).thenReturn(due);
        when(prior.getDaysNum()).thenReturn(20L);
        when(prior.getDaysDen()).thenReturn(1L);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq("SPOUSE_MATERNITY"), anyCollection(), any(), any()))
                .thenReturn(List.of(prior));

        assertThatThrownBy(() -> service.request(self, birthReq("SPOUSE_MATERNITY", MON, MON,
                new BirthInput(null, birth, null, null, null))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
    }

    @Test
    void 개정_시행_전에_종전_청구기한이_끝난_출산에는_새_기한을_적용하지_않는다() {
        statutoryType("SPOUSE_MATERNITY", "배우자 출산휴가", null, null);
        LocalDate birth = LocalDate.of(2024, 11, 1);
        LocalDate revisedFrom = LocalDate.of(2025, 2, 23);
        LocalDate start = revisedFrom.plusDays(1);
        when(rates.spouse(birth)).thenReturn(new StatutoryLeaveRules.SpouseRates(10, 90, 1, null));
        when(rates.spouse(start)).thenReturn(new StatutoryLeaveRules.SpouseRates(20, 120, 3, null));
        when(rates.spouseClaimDaysEffectiveFrom(start)).thenReturn(revisedFrom);

        assertThatThrownBy(() -> service.request(self, birthReq("SPOUSE_MATERNITY", start, start,
                new BirthInput(null, birth, null, null, null))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
    }

    @Test
    void 생리휴가는_월_한도와_여성_대상을_검사하고_무급이다() {
        statutoryType("MENSTRUAL", "생리휴가", "F", false);
        when(rates.menstrualDaysPerMonth(any())).thenReturn(1);

        service.request(self, req("MENSTRUAL", LeaveRequest.Unit.DAY, MON, MON));
        assertThat(savedDays).hasSize(1).noneMatch(LeaveRequestDay::isPaid);

        LeaveRequest prior = mock(LeaveRequest.class);
        when(prior.getRequestId()).thenReturn(41L);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq("MENSTRUAL"), anyCollection(), any(), any()))
                .thenReturn(List.of(prior));
        when(days.findDays(eq(ENTER), eq(List.of(41L)), any(), any())).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 41L, MON.plusDays(1), LeaveKind.FULL_DAY, 480, 1, 1)));
        assertThatThrownBy(() -> service.request(self, req("MENSTRUAL", LeaveRequest.Unit.DAY, MON.plusDays(3),
                MON.plusDays(3)))).satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
        // 출산 정보는 받지 않는다
        assertThatThrownBy(() -> service.request(self, birthReq("MENSTRUAL", MON, MON,
                new BirthInput(MON, null, null, null, null)))).satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST));
    }

    @Test
    void 가족돌봄휴가는_가족돌봄휴직과_합친_연간_한도를_넘지_못한다() {
        statutoryType("FAMILY_CARE", "가족돌봄휴가", null, null);
        when(rates.familyCareDaysPerYear(any())).thenReturn(10);
        when(rates.familyCareLeaveOfAbsenceDaysPerYear(any())).thenReturn(90);
        when(rates.familyCarePaidDays(any())).thenReturn(0);
        when(familyLeave.familyCareLeaveOfAbsenceDays(ENTER, 5L, 2099)).thenReturn(89);

        assertThatThrownBy(() -> service.request(self, req("FAMILY_CARE", LeaveRequest.Unit.DAY, MON,
                MON.plusDays(1)))).satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));

        when(familyLeave.familyCareLeaveOfAbsenceDays(ENTER, 5L, 2099)).thenReturn(0);
        service.request(self, req("FAMILY_CARE", LeaveRequest.Unit.DAY, MON, MON.plusDays(1)));
        assertThat(savedDays).hasSize(2).noneMatch(LeaveRequestDay::isPaid);
    }

    @Test
    void 팀_현황에서_다른_사원의_법정휴가_종류와_사유는_가린다() {
        LeaveRequest r = teamLeaveOfOther();

        assertThat(service.team(self, null, MON, MON).leaves()).singleElement().satisfies(t -> {
            assertThat(t.leaveTypeName()).isEqualTo("휴가");
            assertThat(t.reason()).isNull();
        });
        // 응답 어디에도 실제 이름·사유가 없다
        assertThat(service.team(self, null, MON, MON).toString()).doesNotContain("생리휴가", "복통");
        assertThat(r.getReason()).isEqualTo("복통");
    }

    @Test
    void 팀_현황에서_그_신청의_결재자는_실제_이름과_사유를_본다() {
        LeaveRequest r = teamLeaveOfOther();
        ApprovalDoc doc = mock(ApprovalDoc.class);
        when(doc.involves(5L)).thenReturn(true);
        when(approvals.findByRequest(ENTER, LeaveApprovalHandler.REQUEST_TYPE, 60L)).thenReturn(doc);

        assertThat(service.team(self, null, MON, MON).leaves()).singleElement().satisfies(t -> {
            assertThat(t.leaveTypeName()).isEqualTo("생리휴가");
            assertThat(t.reason()).isEqualTo(r.getReason());
        });
    }

    @Test
    void 사유_숨김을_끈_종류는_팀원에게_사유를_보인다() {
        teamLeaveOfOther();
        AttendanceLeaveType t = leaveTypes.findByEnterCdAndCode(ENTER, "MENSTRUAL").orElseThrow();
        when(t.isHideReason()).thenReturn(false);
        when(t.getDisplayName()).thenReturn(null);
        when(t.publicName(anyString())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.team(self, null, MON, MON).leaves()).singleElement().satisfies(v -> {
            assertThat(v.leaveTypeName()).isEqualTo("생리휴가");
            assertThat(v.reason()).isEqualTo("복통");
        });
    }

    @Test
    void 최대_연속_사용_일수를_넘는_신청은_거부한다() {
        AttendanceLeaveType sick = leaveTypes.findByEnterCdAndCode(ENTER, "SICK").orElseThrow();
        when(sick.getMaxConsecutiveDays()).thenReturn(new BigDecimal("3"));
        when(sick.isProofRequired()).thenReturn(false);
        // 월~금(수요일 공휴일) = 휴가일 4일 > 3일
        assertThatThrownBy(() -> service.request(self, req("SICK", LeaveRequest.Unit.DAY, MON, MON.plusDays(4))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT))
                .hasMessageContaining("3일까지");
        // 3일 이내는 된다
        service.request(self, req("SICK", LeaveRequest.Unit.DAY, MON, MON.plusDays(3)));
    }

    @Test
    void 주말만_끼고_이어진_같은_종류_신청은_합쳐서_연속_일수를_센다() {
        AttendanceLeaveType sick = leaveTypes.findByEnterCdAndCode(ENTER, "SICK").orElseThrow();
        when(sick.getMaxConsecutiveDays()).thenReturn(new BigDecimal("3"));
        when(sick.isProofRequired()).thenReturn(false);
        // 지난주 목·금 2일 승인 → 이번 주 월·화 2일은 주말만 끼어 이어지므로 4일
        LeaveRequest prior = mock(LeaveRequest.class);
        when(prior.getStartDate()).thenReturn(MON.minusDays(4));
        when(prior.getEndDate()).thenReturn(MON.minusDays(3));
        when(prior.getDaysNum()).thenReturn(2L);
        when(prior.getDaysDen()).thenReturn(1L);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq("SICK"), anyCollection(), any(), any()))
                .thenReturn(List.of(prior));
        when(days.findDays(eq(ENTER), anyCollection(), any(), any())).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 0L, MON.minusDays(4), LeaveKind.FULL_DAY, 480, 1, 1),
                new LeaveRequestDay(ENTER, 0L, MON.minusDays(3), LeaveKind.FULL_DAY, 480, 1, 1)));
        assertThatThrownBy(() -> service.request(self, req("SICK", LeaveRequest.Unit.DAY, MON, MON.plusDays(1))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
        // 하루는 3일이라 된다
        service.request(self, req("SICK", LeaveRequest.Unit.DAY, MON, MON));
    }

    @Test
    void 휴일에만_신청_기간이_겹쳐도_실제_휴가일이_이어지면_합산한다() {
        AttendanceLeaveType sick = leaveTypes.findByEnterCdAndCode(ENTER, "SICK").orElseThrow();
        when(sick.getMaxConsecutiveDays()).thenReturn(new BigDecimal("5"));
        when(sick.isProofRequired()).thenReturn(false);
        LeaveRequest prior = mock(LeaveRequest.class);
        when(prior.getRequestId()).thenReturn(81L);
        when(prior.getStartDate()).thenReturn(MON.minusDays(7));
        when(prior.getEndDate()).thenReturn(MON.minusDays(1));
        when(prior.getDaysNum()).thenReturn(5L);
        when(prior.getDaysDen()).thenReturn(1L);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq("SICK"), anyCollection(), any(), any()))
                .thenReturn(List.of(prior));
        when(days.findDays(eq(ENTER), anyCollection(), any(), any())).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 81L, MON.minusDays(3), LeaveKind.FULL_DAY, 480, 1, 1)));

        // 기존 신청은 일요일까지, 새 신청은 토요일부터지만 실제 휴가일은 금요일 뒤 월·화요일로 이어진다.
        assertThatThrownBy(() -> service.request(self,
                req("SICK", LeaveRequest.Unit.DAY, MON.minusDays(2), MON.plusDays(1))))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT))
                .hasMessageContaining("이어진 신청 포함 7일");
    }

    @Test
    void 연속_구간이_조회_범위_밖으로_늘어나면_기존_신청을_추가로_조회한다() {
        AttendanceLeaveType sick = leaveTypes.findByEnterCdAndCode(ENTER, "SICK").orElseThrow();
        when(sick.getMaxConsecutiveDays()).thenReturn(new BigDecimal("100"));
        when(sick.isProofRequired()).thenReturn(false);
        List<LeaveRequest> prior = new ArrayList<>();
        List<LeaveRequestDay> priorDays = new ArrayList<>();
        for (int week = 1; week <= 20; week++) {
            long id = 100L + week;
            LocalDate monday = MON.minusWeeks(week);
            LeaveRequest request = mock(LeaveRequest.class);
            when(request.getRequestId()).thenReturn(id);
            when(request.getStartDate()).thenReturn(monday);
            when(request.getEndDate()).thenReturn(monday.plusDays(4));
            when(request.getDaysNum()).thenReturn(5L);
            when(request.getDaysDen()).thenReturn(1L);
            prior.add(request);
            for (int day = 0; day < 5; day++) {
                priorDays.add(new LeaveRequestDay(ENTER, id, monday.plusDays(day), LeaveKind.FULL_DAY, 480, 1, 1));
            }
        }
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq("SICK"), anyCollection(), any(), any()))
                .thenAnswer(inv -> {
                    LocalDate from = inv.getArgument(4);
                    LocalDate to = inv.getArgument(5);
                    return prior.stream()
                            .filter(r -> !r.getEndDate().isBefore(from) && !r.getStartDate().isAfter(to))
                            .toList();
                });
        when(days.findDays(eq(ENTER), anyCollection(), any(), any())).thenAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Set<Long> ids = new HashSet<>((java.util.Collection<Long>) inv.getArgument(1));
            LocalDate from = inv.getArgument(2);
            LocalDate to = inv.getArgument(3);
            return priorDays.stream()
                    .filter(d -> ids.contains(d.getRequestId()) && !d.getLeaveDate().isBefore(from)
                            && !d.getLeaveDate().isAfter(to))
                    .toList();
        });

        assertThatThrownBy(() -> service.request(self, req("SICK", LeaveRequest.Unit.DAY, MON, MON)))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT))
                .hasMessageContaining("이어진 신청 포함 101일");
    }

    @Test
    void 최소_연속_사용_일수보다_짧은_신청은_거부한다() {
        AttendanceLeaveType fam = leaveTypes.findByEnterCdAndCode(ENTER, "FAM").orElseThrow();
        when(fam.getMinConsecutiveDays()).thenReturn(new BigDecimal("2"));
        assertThatThrownBy(() -> service.request(self, req("FAM", LeaveRequest.Unit.DAY, MON, MON)))
                .satisfies(t -> assertStatus(t, HttpStatus.BAD_REQUEST))
                .hasMessageContaining("2일 이상");
        service.request(self, req("FAM", LeaveRequest.Unit.DAY, MON, MON.plusDays(1)));
    }

    @Test
    void 제거_대상과_이어지지_않은_과거_신청은_재검증하지_않는다() {
        LeaveRequest removed = mock(LeaveRequest.class);
        when(removed.getRequestId()).thenReturn(90L);
        when(removed.getEnterCd()).thenReturn(ENTER);
        when(removed.getEmpId()).thenReturn(5L);
        when(removed.getLeaveTypeCode()).thenReturn("FAM");
        when(removed.getStartDate()).thenReturn(MON);
        when(removed.getEndDate()).thenReturn(MON.plusDays(1));
        when(days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(ENTER, 90L)).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 90L, MON, LeaveKind.FULL_DAY, 480, 1, 1),
                new LeaveRequestDay(ENTER, 90L, MON.plusDays(1), LeaveKind.FULL_DAY, 480, 1, 1)));

        LeaveRequest isolated = mock(LeaveRequest.class);
        when(isolated.getRequestId()).thenReturn(91L);
        when(isolated.getDaysNum()).thenReturn(1L);
        when(isolated.getDaysDen()).thenReturn(1L);
        when(requests.findByTypeOverlapping(eq(ENTER), eq(5L), eq("FAM"), anyCollection(), any(), any()))
                .thenReturn(List.of(isolated));
        when(days.findDays(eq(ENTER), anyCollection(), any(), any())).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 91L, MON.minusMonths(1), LeaveKind.FULL_DAY, 480, 1, 1)));

        service.checkConsecutiveAfterRemoval(removed);

        verify(codes, never()).findByEnterCdAndGroupCodeAndCode(ENTER, CodeGroups.LEAVE_TYPE, "FAM");
    }

    /** 같은 부서 다른 사원(6)의 생리휴가(표시 이름 '휴가', 사유 '복통'). */
    private LeaveRequest teamLeaveOfOther() {
        statutoryType("MENSTRUAL", "생리휴가", "F", false);
        AttendanceLeaveType t = leaveTypes.findByEnterCdAndCode(ENTER, "MENSTRUAL").orElseThrow();
        when(t.getDisplayName()).thenReturn("휴가");
        when(t.publicName(anyString())).thenReturn("휴가");
        Employee other = mock(Employee.class);
        when(other.getEmpId()).thenReturn(6L);
        when(other.getName()).thenReturn("가짜사원");
        when(employees.findByEnterCdAndCurrentDeptIdOrderByEmpNoAsc(ENTER, 10L)).thenReturn(List.of(other));
        LeaveRequest r = mock(LeaveRequest.class);
        when(r.getRequestId()).thenReturn(60L);
        when(r.getEmpId()).thenReturn(6L);
        when(r.getLeaveTypeCode()).thenReturn("MENSTRUAL");
        when(r.getProcessType()).thenReturn(LeaveRequest.ProcessType.STATUTORY);
        when(r.getLeaveUnit()).thenReturn(LeaveRequest.Unit.DAY);
        when(r.getStatus()).thenReturn(LeaveRequest.Status.APPROVED);
        when(r.getStartDate()).thenReturn(MON);
        when(r.getEndDate()).thenReturn(MON);
        when(r.getEnterCd()).thenReturn(ENTER);
        when(r.getReason()).thenReturn("복통");
        when(requests.findOverlapping(eq(ENTER), anyCollection(), anyCollection(), any(), any())).thenReturn(List.of(r));
        when(days.findDays(eq(ENTER), eq(List.of(60L)), any(), any())).thenReturn(List.of(
                new LeaveRequestDay(ENTER, 60L, MON, LeaveKind.FULL_DAY, 480, 1, 1)));
        return r;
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
        when(t.isHideReason()).thenReturn(true);
        when(t.publicName(anyString())).thenAnswer(inv -> inv.getArgument(0));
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
    void 같은_날_근태_구분_신청과_겹치는_휴가는_거부하고_다른_반은_받는다() {
        // 화요일 오전 반일 출장(결재 중·승인) — 근태 구분 신청 쪽 겹침 규칙과 같다(#397 리뷰).
        LocalDate tue = MON.plusDays(1);
        AttendanceTypeRequest trip = new AttendanceTypeRequest(ENTER, 5L, "BIZ_TRIP", tue, tue,
                com.glassehr.code.WorkRecognition.Unit.HALF_DAY, AttendanceTypeRequest.HalfPart.AM, null, null,
                "부산", "출장", null, null, MON.atStartOfDay());
        when(typeRequests.findOverlapping(eq(ENTER), eq(5L), any(), any(), eq(AttendanceTypeRequestService.ACTIVE)))
                .thenReturn(List.of(trip));
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.DAY, MON, tue)))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.HALF_AM, tue, tue)))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
        assertThat(service.request(self, req("AL", LeaveRequest.Unit.HALF_PM, tue, tue)).days()).isEqualTo("1/2");
    }

    @Test
    void 외부_근태_가져오기로_넣은_근태_구분과_겹치는_휴가는_거부하고_다른_반은_받는다() {
        // 화요일 종일 출장을 먼저 가져온 뒤의 직접 신청(#399 리뷰) — 가져온 뒤 신청해도 신청 테이블과 같은 기준으로 막는다.
        LocalDate tue = MON.plusDays(1);
        LocalDate wed = MON.plusDays(3); // 목요일(수요일은 이 테스트의 휴일)
        when(workHours.typeUses(eq(ENTER), eq(5L), any(), any())).thenReturn(List.of(
                new DailyWorkSummaryMapper.TypeUse(tue, "DAY", null, "SCHEDULE", "N"),
                new DailyWorkSummaryMapper.TypeUse(wed, "HALF_AM", null, "SCHEDULE", "N")));
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.HALF_AM, tue, tue)))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT))
                .hasMessageContaining("외부 근태 가져오기");
        assertThatThrownBy(() -> service.request(self, req("AL", LeaveRequest.Unit.HALF_AM, wed, wed)))
                .satisfies(t -> assertStatus(t, HttpStatus.CONFLICT));
        assertThat(service.request(self, req("AL", LeaveRequest.Unit.HALF_PM, wed, wed)).days()).isEqualTo("1/2");
        assertThat(service.request(self, req("AL", LeaveRequest.Unit.DAY, MON, MON)).days()).isEqualTo("1");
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
