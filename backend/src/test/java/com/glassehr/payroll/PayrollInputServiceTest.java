package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeaveUnpaidService;
import com.glassehr.attendance.AnnualLeaveUnpaidService.UnpaidDays;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.overtime.OvertimeCompensationService;
import com.glassehr.overtime.OvertimeDtos.ExpiredCompLeaveView;
import com.glassehr.payroll.PayrollInputService.CollectResult;
import com.glassehr.payroll.PayrollInputService.ManualRequest;
import com.glassehr.payroll.PayrollInputStore.Row;
import com.glassehr.payroll.PayrollInputWriter.Outcome;
import com.glassehr.payroll.PayrollInputWriter.Result;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class PayrollInputServiceTest {

    private static final String ENTER = "E01";
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final YearMonth DEC = YearMonth.of(2026, 12);
    private static final AuthUser HR = new AuthUser("T001", ENTER, ENTER, "hr1", 1L, Set.of("PAYROLL"),
            Set.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    private PayrollInputStore store;
    private PayrollInputWriter writer;
    private EmployeeRepository employees;
    private OvertimeCompensationService compLeaves;
    private AnnualLeaveUnpaidService annualLeaves;
    private PayrollInputService service;

    @BeforeEach
    void setUp() {
        store = mock(PayrollInputStore.class);
        writer = mock(PayrollInputWriter.class);
        employees = mock(EmployeeRepository.class);
        compLeaves = mock(OvertimeCompensationService.class);
        Clock clock = Clock.fixed(LocalDate.of(2026, 12, 10).atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(),
                ZoneId.of("Asia/Seoul"));
        annualLeaves = mock(AnnualLeaveUnpaidService.class);
        service = new PayrollInputService(store, writer, employees, compLeaves, annualLeaves, clock);
        when(employees.findByEnterCdAndEmpId(ENTER, 7L)).thenReturn(Optional.of(mock(Employee.class)));
        when(employees.findForUpdate(eq(ENTER), anyLong())).thenReturn(Optional.of(mock(Employee.class)));
        when(store.find(eq(ENTER), anyLong())).thenReturn(Optional.of(mock(Row.class)));
    }

    @Test
    void 소급_원장_개별_취소는_막고_일반_행은_취소한다() {
        Row row = mock(Row.class);
        when(store.find(ENTER, 21L)).thenReturn(Optional.of(row));
        when(row.sourceType()).thenReturn("RETRO");
        var req = new PayrollInputService.CancelRequest("정정");
        assertThatThrownBy(() -> service.cancel(HR, 21L, req))
                .isInstanceOfSatisfying(PayrollInputException.class, ex ->
                        assertThat(ex.status()).isEqualTo(HttpStatus.CONFLICT))
                .hasMessageContaining("소급 반영 내역");
        verify(writer, never()).cancel(any(), anyLong(), any(), any());

        when(row.sourceType()).thenReturn("MANUAL");
        service.cancel(HR, 21L, req);
        verify(writer).cancel(ENTER, 21L, "정정", "hr1");
    }

    @Test
    void 마감_뒤_차이는_다음_귀속월에_원래_월을_출처로_한_조정_행으로_넣는다() {
        when(writer.put(ENTER, 7L, DEC, PayrollInputItem.OVERTIME_MIN, -30, PayrollInputSource.MANUAL, "202611",
                "11월 연장 과다 입력 소급", "hr1")).thenReturn(new Result(Outcome.INSERTED, 20L));
        service.manual(HR, new ManualRequest(7L, "2026-12", "OVERTIME_MIN", -30L, "2026-11", "11월 연장 과다 입력 소급"));
        verify(writer).put(ENTER, 7L, DEC, PayrollInputItem.OVERTIME_MIN, -30, PayrollInputSource.MANUAL, "202611",
                "11월 연장 과다 입력 소급", "hr1");
    }

    @Test
    void 그_달_수기_입력은_원래_월이_귀속월이고_음수와_미래_원래_월은_거부한다() {
        when(writer.put(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any()))
                .thenReturn(new Result(Outcome.INSERTED, 21L));
        service.manual(HR, new ManualRequest(7L, "2026-11", "NIGHT_MIN", 60L, null, "야간 누락분"));
        verify(writer).put(ENTER, 7L, NOV, PayrollInputItem.NIGHT_MIN, 60, PayrollInputSource.MANUAL, "202611",
                "야간 누락분", "hr1");
        assertThatThrownBy(() -> service.manual(HR, new ManualRequest(7L, "2026-11", "NIGHT_MIN", -60L, null, "x")))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.manual(HR, new ManualRequest(7L, "2026-11", "NIGHT_MIN", 60L, "2026-12", "x")))
                .isInstanceOf(PayrollInputException.class);
        // 시스템 항목이 아닌 코드는 급여항목 관리 금액 항목으로 Writer 에 넘기고, 없으면 Writer 가 400 을 낸다(#297).
        when(writer.putPayItem(any(), anyLong(), any(), eq("NO_SUCH"), anyLong(), any(), any(), any(), any()))
                .thenThrow(PayrollInputException.badRequest("급여항목 관리에 없는 항목"));
        assertThatThrownBy(() -> service.manual(HR, new ManualRequest(7L, "2026-11", "NO_SUCH", 60L, null, "x")))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 시스템_항목이_아닌_코드는_급여항목_금액으로_넣는다() {
        when(writer.putPayItem(ENTER, 7L, NOV, "MEAL", 100000, PayrollInputSource.MANUAL, "202611", "식대", "hr1"))
                .thenReturn(new Result(Outcome.INSERTED, 22L));
        service.manual(HR, new ManualRequest(7L, "2026-11", " MEAL ", 100000L, null, "식대"));
        verify(writer).putPayItem(ENTER, 7L, NOV, "MEAL", 100000, PayrollInputSource.MANUAL, "202611", "식대", "hr1");
        verify(writer, never()).put(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 다른_법인_사원에게는_넣을_수_없고_404() {
        when(employees.findByEnterCdAndEmpId(ENTER, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.manual(HR, new ManualRequest(99L, "2026-11", "NIGHT_MIN", 60L, null, "x")))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(writer, never()).put(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 보상휴가_기한_경과_미사용분은_발생_내역마다_한_귀속월에만_넣는다() {
        ExpiredCompLeaveView a = new ExpiredCompLeaveView(100L, 7L, 1L, LocalDate.of(2026, 9, 1), 120, 180, 60, 120,
                LocalDate.of(2026, 11, 20));
        ExpiredCompLeaveView b = new ExpiredCompLeaveView(101L, 8L, 2L, LocalDate.of(2026, 8, 1), 60, 90, 0, 90,
                LocalDate.of(2026, 10, 2));
        when(compLeaves.expiredUnused(ENTER, NOV.atEndOfMonth())).thenReturn(List.of(a, b));
        when(store.activeInOtherMonth(ENTER, 8L, NOV, PayrollInputSource.COMP_LEAVE, "101",
                "COMP_LEAVE_EXPIRED_MIN")).thenReturn(true);
        when(writer.put(eq(ENTER), eq(7L), eq(NOV), eq(PayrollInputItem.COMP_LEAVE_EXPIRED_MIN), eq(120L),
                eq(PayrollInputSource.COMP_LEAVE), eq("100"), any(), eq("hr1"))).thenReturn(new Result(Outcome.INSERTED, 5L));

        CollectResult r = service.collectExpiredCompLeave(HR, NOV);

        assertThat(r.asOf()).isEqualTo(NOV.atEndOfMonth());
        assertThat(r.outcomes()).containsEntry(Outcome.INSERTED, 1);
        assertThat(r.skippedPosted()).isEqualTo(1);
        verify(compLeaves).lockGrant(ENTER, 100L);
        verify(compLeaves).lockGrant(ENTER, 101L);
        verify(writer, never()).put(any(), eq(8L), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 진행_중인_귀속월은_오늘까지_기한이_지난_것만_본다() {
        when(compLeaves.expiredUnused(ENTER, LocalDate.of(2026, 12, 10))).thenReturn(List.of());
        assertThat(service.collectExpiredCompLeave(HR, DEC).asOf()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThatThrownBy(() -> service.collectExpiredCompLeave(HR, YearMonth.of(2027, 1)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 연차_미사용_일수는_촉진_완료분을_빼고_분수_일수로_넣는다() {
        UnpaidDays expired = new UnpaidDays(7L, "EXPIRE", "AL-EXPIRE:11", 15, 2, LocalDate.of(2026, 11, 1), false,
                "소멸");
        UnpaidDays promoted = new UnpaidDays(8L, "EXPIRE", "AL-EXPIRE:12", 5, 1, LocalDate.of(2026, 11, 1), true,
                "근로기준법 제61조");
        UnpaidDays retired = new UnpaidDays(9L, "RETIRE", "AL-RETIRE:2026-11-15", 3, 1, LocalDate.of(2026, 11, 15),
                false, "퇴직");
        UnpaidDays posted = new UnpaidDays(10L, "EXPIRE", "AL-EXPIRE:13", 1, 1, LocalDate.of(2026, 10, 1), false, "소멸");
        when(annualLeaves.unpaid(eq(ENTER), any(), eq(NOV.atEndOfMonth())))
                .thenReturn(List.of(expired, promoted, retired, posted));
        when(store.activeInOtherMonth(ENTER, 10L, NOV, PayrollInputSource.ATTENDANCE, "AL-EXPIRE:13",
                "ANNUAL_LEAVE_UNUSED_DAY")).thenReturn(true);
        when(writer.putDays(any(), anyLong(), any(), any(), anyLong(), anyLong(), any(), any(), any(), any()))
                .thenReturn(new Result(Outcome.INSERTED, 5L));

        PayrollInputService.AnnualLeaveCollectResult r = service.collectAnnualLeaveUnused(HR, NOV);

        assertThat(r.outcomes()).containsEntry(Outcome.INSERTED, 2);
        var order = inOrder(employees, store, writer);
        for (UnpaidDays u : List.of(expired, retired)) {
            order.verify(employees).findForUpdate(ENTER, u.empId());
            order.verify(store).activeInOtherMonth(ENTER, u.empId(), NOV, PayrollInputSource.ATTENDANCE, u.ref(),
                    "ANNUAL_LEAVE_UNUSED_DAY");
            order.verify(writer).putDays(ENTER, u.empId(), NOV, PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY,
                    u.daysNum(), u.daysDen(), PayrollInputSource.ATTENDANCE, u.ref(), u.note(), "hr1");
        }
        assertThat(r.promotionExempt()).isEqualTo(1);
        assertThat(r.skippedPosted()).isEqualTo(1);
        verify(writer).putDays(ENTER, 7L, NOV, PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY, 15, 2,
                PayrollInputSource.ATTENDANCE, "AL-EXPIRE:11", "소멸", "hr1");
        verify(writer).putDays(ENTER, 9L, NOV, PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY, 3, 1,
                PayrollInputSource.ATTENDANCE, "AL-RETIRE:2026-11-15", "퇴직", "hr1");
        verify(writer, never()).putDays(any(), eq(8L), any(), any(), anyLong(), anyLong(), any(), any(), any(), any());
        verify(writer, never()).putDays(any(), eq(10L), any(), any(), anyLong(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 근태_미구독이면_연차_미사용_일수를_수기로_분수까지_넣는다() {
        when(writer.putDays(any(), anyLong(), any(), any(), anyLong(), anyLong(), any(), any(), any(), any()))
                .thenReturn(new Result(Outcome.INSERTED, 5L));
        service.manual(HR, new ManualRequest(7L, "2026-11", "ANNUAL_LEAVE_UNUSED_DAY", 3L, null, "연차 1.5일 미사용", 2L));
        verify(writer).putDays(ENTER, 7L, NOV, PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY, 3, 2,
                PayrollInputSource.MANUAL, "202611", "연차 1.5일 미사용", "hr1");
        // 분 단위 항목·급여항목 금액에는 분모를 받지 않는다.
        assertThatThrownBy(() -> service.manual(HR, new ManualRequest(7L, "2026-11", "NIGHT_MIN", 3L, null, "x", 2L)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.manual(HR, new ManualRequest(7L, "2026-11", "MEAL", 3L, null, "x", 2L)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 촉진_면제로_바뀌면_같은달_기존_입력을_취소한다() {
        String ref = "AL-EXPIRE:12";
        when(annualLeaves.unpaid(eq(ENTER), any(), eq(NOV.atEndOfMonth()))).thenReturn(List.of(
                new UnpaidDays(8L, "EXPIRE", ref, 5, 1, NOV.atDay(1), true, "촉진 완료")));
        when(store.findActive(ENTER, 8L, NOV, PayrollInputSource.ATTENDANCE, ref, "ANNUAL_LEAVE_UNUSED_DAY"))
                .thenReturn(Optional.of(mock(Row.class)));
        when(writer.putDays(ENTER, 8L, NOV, PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY, 0, 1,
                PayrollInputSource.ATTENDANCE, ref, "촉진 완료", "hr1")).thenReturn(new Result(Outcome.CANCELLED, 5L));

        var result = service.collectAnnualLeaveUnused(HR, NOV);
        assertThat(result.promotionExempt()).isOne();
        assertThat(result.outcomes()).containsEntry(Outcome.CANCELLED, 1);
    }
}
