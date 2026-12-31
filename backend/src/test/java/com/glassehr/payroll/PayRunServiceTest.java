package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.payroll.PayRunService.Check;
import com.glassehr.payroll.PayRunService.RunView;
import com.glassehr.payroll.PayRunService.SaveRequest;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PayRunStore.Target;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** 급여 차수와 단계(#416) 단위 테스트: 한 달 두 차수, 확정 뒤 수정 거부, 되돌리기 권한·사유, 근태 미구독 고객사, 시작 월, 명단. */
class PayRunServiceTest {

    private static final String ENTER = "E1";
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final WorkPeriodKind PAY = WorkPeriodKind.PAYROLL_MONTH;

    private PayRunStore store;
    private WorkPeriodService workPeriods;
    private WorkPeriodGuard guard;
    private final PayrollInputStore inputs = mock(PayrollInputStore.class);
    private final PayLedgerService ledger = mock(PayLedgerService.class);
    private TargetEvaluator targets;
    private EmployeeRepository employees;
    private AppointmentService appointments;
    private PayRunService service;
    private AuthUser user;
    private final Map<Long, Run> runs = new HashMap<>();
    private final List<Employee> emps = new ArrayList<>();
    private long nextId = 1;

    @BeforeEach
    void setUp() {
        store = mock(PayRunStore.class);
        workPeriods = mock(WorkPeriodService.class);
        guard = mock(WorkPeriodGuard.class);
        targets = mock(TargetEvaluator.class);
        employees = mock(EmployeeRepository.class);
        appointments = mock(AppointmentService.class);
        service = new PayRunService(store, workPeriods, guard, targets, employees, appointments, inputs, ledger);
        user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn(ENTER);
        when(user.loginId()).thenReturn("pay1");
        when(user.empId()).thenReturn(9L);
        when(user.has(Permission.PAYROLL_CLOSE)).thenReturn(true);
        when(store.startMonth(ENTER)).thenReturn(Optional.of(YearMonth.of(2026, 10)));
        when(guard.stage(eq(ENTER), eq(PAY), any())).thenReturn("INPUT");
        when(guard.lockStage(eq(ENTER), eq(PAY), any())).thenReturn("INPUT");
        when(guard.stage(eq(ENTER), eq(WorkPeriodKind.ATTENDANCE_MONTH), any())).thenReturn("OPEN");
        when(workPeriods.attendanceLinked(eq(ENTER), any())).thenReturn(true);
        when(employees.findByEnterCdOrderByEmpNoAsc(ENTER)).thenReturn(emps);
        // 차수 저장 대역: insert 한 행을 find 가 돌려준다.
        when(store.insert(eq(ENTER), any(), anyString())).thenAnswer(inv -> {
            Run r = inv.getArgument(1);
            long id = nextId++;
            runs.put(id, new Run(id, r.payMonth(), r.runSeq(), r.runKind(), r.runName(), r.payDate(), r.calcMode(),
                    r.stage(), r.targetRule(), null));
            return id;
        });
        when(store.find(eq(ENTER), anyLong())).thenAnswer(inv -> Optional.ofNullable(runs.get((Long) inv.getArgument(1))));
        when(store.lock(eq(ENTER), anyLong())).thenAnswer(inv -> Optional.ofNullable(runs.get((Long) inv.getArgument(1))));
        when(store.nextSeq(eq(ENTER), any())).thenAnswer(inv -> (int) runs.values().stream()
                .filter(r -> r.payMonth().equals(inv.getArgument(1))).count() + 1);
        when(store.regular(eq(ENTER), any())).thenAnswer(inv -> runs.values().stream()
                .filter(r -> r.payMonth().equals(inv.getArgument(1)) && "REGULAR".equals(r.runKind())).findFirst());
    }

    private static SaveRequest req(String kind, String name) {
        return new SaveRequest(NOV, kind, name, LocalDate.of(2026, 11, 25), null, null);
    }

    private Employee emp(long id, LocalDate hire, LocalDate retire) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn("E" + id);
        when(e.getName()).thenReturn("가짜" + id);
        when(e.getHireDate()).thenReturn(hire);
        when(e.getRetireDate()).thenReturn(retire);
        emps.add(e);
        return e;
    }

    private Run put(long id, String kind, String stage) {
        Run r = new Run(id, NOV, (int) id, kind, kind + " 차수", LocalDate.of(2026, 11, 25), "INTERNAL", stage, null,
                LocalDateTime.of(2026, 11, 1, 9, 0));
        runs.put(id, r);
        nextId = Math.max(nextId, id + 1);
        return r;
    }

    private static HttpStatus status(Throwable t) {
        return ((PayrollInputException) t).status();
    }

    @Test
    void 한_달에_정기와_상여_두_차수를_만들고_정기는_하나만() {
        RunView regular = service.create(user, req("REGULAR", "11월 정기급여"));
        RunView bonus = service.create(user, req("BONUS", "11월 상여"));
        assertThat(regular.runSeq()).isEqualTo(1);
        assertThat(bonus.runSeq()).isEqualTo(2);
        assertThat(regular.stage()).isEqualTo("INPUT");
        assertThat(bonus.payMonth()).isEqualTo(NOV);
        assertThatThrownBy(() -> service.create(user, req("REGULAR", "또 정기")))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        // 같은 법인의 차수 만들기를 줄 세운다
        verify(store, org.mockito.Mockito.times(3)).lockEnter(ENTER);
    }

    @Test
    void 정기_차수는_급여_월_단계에서_시작한다() {
        // 급여 월 행을 잠그고 읽는다(급여 월 되돌리기와 엇갈려 단계가 어긋나지 않게).
        when(guard.lockStage(ENTER, PAY, NOV)).thenReturn("CALCULATED");
        RunView regular = service.create(user, req("REGULAR", "11월 정기급여"));
        assertThat(regular.stage()).isEqualTo("CALCULATED");
        verify(guard, never()).stage(ENTER, PAY, NOV);
        assertThat(regular.editable()).isFalse();
        // INPUT 이 아니면 명단을 만들지 않는다
        verify(store, never()).replaceTargets(any(), anyLong(), any());
    }

    @Test
    void 외부_결과_확정_방식은_고를_수_없다() {
        SaveRequest ext = new SaveRequest(NOV, "BONUS", "외부", LocalDate.of(2026, 11, 25), "EXTERNAL", null);
        assertThatThrownBy(() -> service.create(user, ext))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.BAD_REQUEST))
                .hasMessageContaining("외부 결과 확정");
        verify(store, never()).insert(any(), any(), any());
    }

    @Test
    void 급여_시작_귀속월_전_달과_시작_월_미설정은_차수를_만들_수_없다() {
        SaveRequest sep = new SaveRequest(YearMonth.of(2026, 9), "REGULAR", "9월", LocalDate.of(2026, 9, 25), null,
                null);
        assertThatThrownBy(() -> service.create(user, sep))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("2026-10");
        when(store.startMonth(ENTER)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.create(user, req("REGULAR", "11월")))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("시작 귀속월");
        verify(store, never()).insert(any(), any(), any());
    }

    @Test
    void 기초_데이터가_있는_달은_차수를_만들_수_없다() {
        // #422: 중간 구독 기초 데이터와 우리 차수가 같은 달을 두 번 세지 않게 한다.
        when(store.openingExists(ENTER, NOV)).thenReturn(true);
        assertThatThrownBy(() -> service.create(user, req("REGULAR", "11월")))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("기초 데이터");
        verify(store, never()).insert(any(), any(), any());
    }

    @Test
    void 시작_월은_이미_있는_차수보다_늦출_수_없다() {
        when(store.existsBefore(ENTER, YearMonth.of(2026, 12))).thenReturn(true);
        assertThatThrownBy(() -> service.saveSetting(user, new PayRunService.Setting(YearMonth.of(2026, 12))))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        service.saveSetting(user, new PayRunService.Setting(YearMonth.of(2026, 9)));
        verify(store).saveStartMonth(ENTER, YearMonth.of(2026, 9), "pay1");
    }

    @Test
    void 확정_뒤에는_수정_삭제_명단_다시_불러오기를_거부한다() {
        put(1L, "BONUS", "CONFIRMED");
        assertThatThrownBy(() -> service.update(user, 1L, req("BONUS", "바꿈")))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.delete(user, 1L))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.reloadTargets(user, 1L))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).update(any(), anyLong(), any(), any(), any(), any());
        verify(store, never()).delete(any(), anyLong());
        verify(store, never()).replaceTargets(any(), anyLong(), any());
    }

    @Test
    void 되돌리기는_되돌리기_권한이_있어야_하고_사유가_필수다() {
        put(1L, "BONUS", "CONFIRMED");
        assertThatThrownBy(() -> service.revert(user, 1L, "CONFIRMED", "다시 계산"))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.FORBIDDEN));
        when(user.has(Permission.PAYROLL_CLOSE_REVERT)).thenReturn(true);
        assertThatThrownBy(() -> service.revert(user, 1L, "CONFIRMED", "  "))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.BAD_REQUEST));
        service.revert(user, 1L, "CONFIRMED", "다시 계산");
        verify(store).setStage(ENTER, 1L, "CALCULATED", "pay1");
        verify(store).addHist(ENTER, 1L, "REVERT", "CONFIRMED", "CALCULATED", "다시 계산", "pay1", 9L);
    }

    @Test
    void 지급된_상여_차수는_되돌리지_않는다() {
        when(user.has(Permission.PAYROLL_CLOSE_REVERT)).thenReturn(true);
        put(1L, "BONUS", "PAID");
        assertThatThrownBy(() -> service.revert(user, 1L, "PAID", "실수"))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).setStage(any(), anyLong(), any(), any());
    }

    @Test
    void 정기_차수_진행과_되돌리기는_급여_월_단계를_쓴다() {
        when(user.has(Permission.PAYROLL_CLOSE_REVERT)).thenReturn(true);
        put(1L, "REGULAR", "INPUT");
        when(store.targets(ENTER, 1L)).thenReturn(List.of(new Target(5L, LocalDate.of(2020, 1, 1), null, false,
                false, false)));
        // 계산 결과가 없으면 계산 단계로 넘어가지 않는다(2026-12-28)
        assertThatThrownBy(() -> service.advance(user, 1L, "INPUT"))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        when(store.hasResults(ENTER, 1L)).thenReturn(true);
        service.advance(user, 1L, "INPUT");
        verify(workPeriods).advance(ENTER, PAY, NOV, "INPUT", "pay1", 9L);
        put(2L, "REGULAR", "CONFIRMED");
        service.revert(user, 2L, "CONFIRMED", "정정");
        verify(workPeriods).revert(ENTER, PAY, NOV, "CONFIRMED", "정정", "pay1", 9L);
        // 정기 차수 단계는 리스너(PayRunPeriodSync)가 맞춘다. 서비스가 따로 바꾸지 않는다.
        verify(store, never()).setStage(any(), anyLong(), any(), any());
    }

    @Test
    void 정기_차수_확정은_법인_급여_월_차수_순서로_잠근다() {
        put(1L, "REGULAR", "CALCULATED");
        service.advance(user, 1L, "CALCULATED");

        var order = org.mockito.Mockito.inOrder(guard, store, workPeriods);
        order.verify(guard).lockPayrollBoundary(ENTER);
        order.verify(guard).lockStage(ENTER, PAY, NOV);
        order.verify(store).lock(ENTER, 1L);
        order.verify(workPeriods).advance(ENTER, PAY, NOV, "CALCULATED", "pay1", 9L);
    }

    @Test
    void 상여_차수는_자기_단계만_진행하고_현재_단계가_다르면_거부한다() {
        put(1L, "BONUS", "CALCULATED");
        assertThatThrownBy(() -> service.advance(user, 1L, "INPUT"))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        service.advance(user, 1L, "CALCULATED");
        verify(store).setStage(ENTER, 1L, "CONFIRMED", "pay1");
        verify(workPeriods, never()).advance(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 대상자가_없으면_입력_단계에서_진행하지_않는다() {
        put(1L, "BONUS", "INPUT");
        when(store.targets(ENTER, 1L)).thenReturn(List.of());
        assertThatThrownBy(() -> service.advance(user, 1L, "INPUT"))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        // 명단 수정과 같은 행 잠금을 잡은 뒤에 대상자 유무를 본다.
        var order = org.mockito.Mockito.inOrder(store);
        order.verify(store).lock(ENTER, 1L);
        order.verify(store).targets(ENTER, 1L);
    }

    @Test
    void 정기_차수_진행은_급여_월_행과_차수_행을_잠근_뒤_대상자를_본다() {
        put(1L, "REGULAR", "INPUT");
        when(store.targets(ENTER, 1L)).thenReturn(List.of());
        assertThatThrownBy(() -> service.advance(user, 1L, "INPUT"))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        var order = org.mockito.Mockito.inOrder(guard, store);
        order.verify(guard).lockStage(ENTER, PAY, NOV);
        order.verify(store).lock(ENTER, 1L);
        order.verify(store).targets(ENTER, 1L);
        verify(workPeriods, never()).advance(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 정기_차수_단계_이력은_급여_월_이력을_최근_순으로_보인다() {
        put(1L, "REGULAR", "INPUT");
        when(workPeriods.history(ENTER, PAY, NOV)).thenReturn(List.of(
                new com.glassehr.workperiod.WorkPeriodStore.HistRow(1L, "ADVANCE", "INPUT", "CALCULATED", null,
                        "pay1", 9L, LocalDateTime.of(2026, 11, 20, 9, 0)),
                new com.glassehr.workperiod.WorkPeriodStore.HistRow(2L, "REVERT", "CALCULATED", "INPUT", "정정",
                        "pay2", 8L, LocalDateTime.of(2026, 11, 21, 9, 0))));
        RunView v = service.detail(user, 1L);
        assertThat(v.history()).extracting(h -> h.action() + ":" + h.reason() + ":" + h.actorLoginId())
                .containsExactly("REVERT:정정:pay2", "ADVANCE:null:pay1");
        verify(store, never()).history(any(), anyLong());
    }

    @Test
    void 진행_권한이_없으면_403() {
        when(user.has(Permission.PAYROLL_CLOSE)).thenReturn(false);
        put(1L, "BONUS", "CALCULATED");
        assertThatThrownBy(() -> service.advance(user, 1L, "CALCULATED"))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void 근태_미구독_고객사도_차수를_만들고_근태_마감_경고가_없다() {
        when(workPeriods.attendanceLinked(eq(ENTER), any())).thenReturn(false);
        emp(1L, LocalDate.of(2020, 1, 1), null);
        when(store.targets(eq(ENTER), anyLong())).thenReturn(List.of(new Target(1L, LocalDate.of(2020, 1, 1), null,
                false, false, false)));
        RunView v = service.create(user, req("REGULAR", "11월 정기급여"));
        assertThat(v.checks()).extracting(Check::code).doesNotContain("ATTENDANCE_OPEN");
        verify(guard, never()).stage(ENTER, WorkPeriodKind.ATTENDANCE_MONTH, NOV);
    }

    @Test
    void 근태를_구독하면_근태_월_미마감을_점검에_보인다() {
        put(1L, "BONUS", "INPUT");
        when(store.targets(ENTER, 1L)).thenReturn(List.of(new Target(1L, LocalDate.of(2020, 1, 1), null, false,
                false, true)));
        RunView v = service.detail(user, 1L);
        assertThat(v.checks()).extracting(Check::code).containsExactly("ATTENDANCE_OPEN", "ON_LEAVE");
    }

    @Test
    void 보험료가_공제된_휴직일에_적용_기간이_빠진_보험만_경고한다() {
        put(1L, "BONUS", "CALCULATED");
        when(store.targets(ENTER, 1L)).thenReturn(List.of(new Target(1L, NOV.atDay(1), null, false, false, true)));
        when(appointments.leavePeriods(ENTER, NOV.atDay(1), NOV.atEndOfMonth())).thenReturn(List.of(
                new LeavePeriodView(1L, 77L, NOV.atDay(7), null, NOV.atDay(15), null, null, "LV")));
        when(store.leaveCharges(ENTER, 1L, NOV)).thenReturn(List.of(
                new PayRunStore.LeaveCharge(1L, "HEALTH", NOV.atDay(7), NOV.atDay(10)),
                new PayRunStore.LeaveCharge(1L, "HEALTH", NOV.atDay(11), null),
                new PayRunStore.LeaveCharge(1L, "NATIONAL_PENSION", null, null),
                new PayRunStore.LeaveCharge(1L, "EMPLOYMENT", NOV.atDay(8), null)));
        assertThat(service.detail(user, 1L).checks()).extracting(Check::code)
                .contains("LEAVE_CHARGED_NATIONAL_PENSION", "LEAVE_CHARGED_EMPLOYMENT")
                .doesNotContain("LEAVE_CHARGED_HEALTH");
    }

    @Test
    void 점검의_휴직_경고에_누가_언제부터_휴직인지_보인다() {
        put(1L, "BONUS", "INPUT");
        emp(1L, LocalDate.of(2020, 1, 1), null);
        when(store.targets(ENTER, 1L)).thenReturn(List.of(new Target(1L, LocalDate.of(2020, 1, 1), null, false,
                false, true)));
        when(appointments.leavePeriods(ENTER, NOV.atDay(1), NOV.atEndOfMonth())).thenReturn(List.of(
                new LeavePeriodView(1L, 77L, LocalDate.of(2026, 10, 1), LocalDate.of(2027, 9, 30), null, null, "가짜 사유", "LV")));
        RunView v = service.detail(user, 1L);
        assertThat(v.checks()).filteredOn(c -> c.code().equals("ON_LEAVE")).extracting(Check::message)
                .containsExactly("휴직 기간이 겹치는 대상자가 1명 있어요: 가짜1(E1, 2026-10-01~2027-09-30)");
    }

    @SuppressWarnings("unchecked")
    @Test
    void 정기급여는_연차_이월분이_있는_지난달_퇴직자만_추가한다() {
        LocalDate hire = LocalDate.of(2020, 1, 1);
        LocalDate retire = NOV.atDay(1).minusDays(1);
        emp(4L, hire, retire);
        emp(5L, hire, retire);
        var row = mock(PayrollInputStore.Row.class);
        when(row.empId()).thenReturn(4L);
        when(row.itemCode()).thenReturn("ANNUAL_LEAVE_UNUSED_DAY");
        when(inputs.list(ENTER, NOV, null, false)).thenReturn(List.of(row));
        service.create(user, req("REGULAR", "11월 정기"));
        verify(store).replaceTargets(ENTER, 1L, List.of(new Target(4L, hire, retire, false, false, false)));
    }

    @Test
    void 정기급여는_보험료_정산이_있는_지난달_퇴직자만_추가한다() {
        LocalDate hire = LocalDate.of(2020, 1, 1);
        LocalDate retire = NOV.atDay(1).minusDays(1);
        emp(4L, hire, retire);
        emp(5L, hire, retire);
        var row = mock(PayrollInputStore.Row.class);
        when(row.empId()).thenReturn(4L);
        when(row.sourceType()).thenReturn("MANUAL");
        when(row.itemCode()).thenReturn("HEALTH_SETTLE");
        when(inputs.list(ENTER, NOV, null, false)).thenReturn(List.of(row));
        service.create(user, req("REGULAR", "11월 정기"));
        verify(store).replaceTargets(ENTER, 1L, List.of(new Target(4L, hire, retire, false, false, false)));
    }

    @Test
    void 명단은_귀속월_재직자로_고정하고_입사_퇴사_휴직을_표시한다() {
        emp(1L, LocalDate.of(2020, 1, 1), null); // 계속 재직
        emp(2L, LocalDate.of(2026, 11, 10), null); // 월 중 입사
        emp(3L, LocalDate.of(2018, 1, 1), LocalDate.of(2026, 11, 15)); // 월 중 퇴사
        emp(4L, LocalDate.of(2018, 1, 1), LocalDate.of(2026, 10, 31)); // 지난달 퇴사: 빠짐
        emp(5L, LocalDate.of(2026, 12, 1), null); // 다음 달 입사: 빠짐
        when(appointments.leavePeriods(ENTER, NOV.atDay(1), NOV.atEndOfMonth())).thenReturn(List.of(
                new LeavePeriodView(1L, 77L, LocalDate.of(2026, 11, 20), null, null, null, "가짜 사유", "LV")));
        service.create(user, req("BONUS", "11월 상여"));
        ArgumentCaptor<List<Target>> cap = ArgumentCaptor.forClass(List.class);
        verify(store).replaceTargets(eq(ENTER), eq(1L), cap.capture());
        assertThat(cap.getValue()).containsExactly(
                new Target(1L, LocalDate.of(2020, 1, 1), null, false, false, true),
                new Target(2L, LocalDate.of(2026, 11, 10), null, true, false, false),
                new Target(3L, LocalDate.of(2018, 1, 1), LocalDate.of(2026, 11, 15), false, true, false));
    }

    @Test
    void 정기급여는_신청서_취소_정산만_있는_퇴직자도_포함한다() {
        LocalDate hire = LocalDate.of(2020, 1, 1);
        LocalDate retire = NOV.atDay(1).minusDays(1);
        emp(4L, hire, retire);
        emp(5L, hire, retire);
        var row = mock(PayrollInputStore.Row.class);
        when(row.empId()).thenReturn(4L);
        when(row.sourceType()).thenReturn("REQUEST");
        when(row.amount()).thenReturn(-30_000L);
        when(inputs.list(ENTER, NOV, null, false)).thenReturn(List.of(row));
        service.create(user, req("REGULAR", "11월 정기"));
        verify(store).replaceTargets(ENTER, 1L, List.of(new Target(4L, hire, retire, false, false, false)));
    }

    @Test
    void 정기급여는_양식_승인_지급만_있는_퇴직자도_포함한다() {
        LocalDate hire = LocalDate.of(2020, 1, 1);
        LocalDate retire = NOV.atDay(1).minusDays(1);
        emp(4L, hire, retire);
        var row = mock(PayrollInputStore.Row.class);
        when(row.empId()).thenReturn(4L);
        when(row.sourceType()).thenReturn("REQUEST");
        when(row.sourceRef()).thenReturn("FORM:42");
        when(row.amount()).thenReturn(30_000L);
        when(inputs.list(ENTER, NOV, null, false)).thenReturn(List.of(row));
        service.create(user, req("REGULAR", "11월 정기"));
        verify(store).replaceTargets(ENTER, 1L, List.of(new Target(4L, hire, retire, false, false, false)));
    }

    @Test
    void 새_차수_이름을_비우면_귀속월_종류_순번으로_만든다() {
        assertThat(PayRunService.autoName(java.time.YearMonth.of(2026, 11), "REGULAR", 1)).isEqualTo("11월 정기 급여 1차");
        assertThat(PayRunService.autoName(java.time.YearMonth.of(2026, 12), "BONUS", 2)).isEqualTo("12월 상여 2차");
        assertThat(PayRunService.autoName(java.time.YearMonth.of(2026, 1), "OTHER", 3)).isEqualTo("1월 기타 급여 3차");
        RunView made = service.create(user, req("BONUS", "  "));
        assertThat(made.runName()).endsWith("월 상여 " + made.runSeq() + "차");
    }
}
