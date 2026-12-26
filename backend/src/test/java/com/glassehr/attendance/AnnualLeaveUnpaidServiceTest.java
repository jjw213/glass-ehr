package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.AnnualLeavePromotionMapper.NoticeRow;
import com.glassehr.attendance.AnnualLeavePromotionRules.Track;
import com.glassehr.attendance.AnnualLeaveUnpaidService.UnpaidDays;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 연차 미사용 수당 대상 일수(#426). 날짜·사원은 가짜 값(2099년). 촉진 기한 계산의 법정 정답은
 * AnnualLeavePromotionFixtureTest 에서 보고, 여기서는 저장된 통지 기록으로 제61조 완료 판정·퇴직 잔여 흐름만 본다.
 */
class AnnualLeaveUnpaidServiceTest {

    private static final String C = "C001";
    private static final long EMP = 7L;
    private static final LocalDate GRANT = LocalDate.of(2098, 1, 1);
    private static final LocalDate LAST = LocalDate.of(2098, 12, 31);
    private static final LocalDate EXPIRED_ON = LocalDate.of(2099, 1, 1);
    private static final LocalDate DESIGNATED = LocalDate.of(2098, 12, 20);

    private final AnnualLeaveLedgerMapper ledger = mock(AnnualLeaveLedgerMapper.class);
    private final AnnualLeavePromotionMapper promotions = mock(AnnualLeavePromotionMapper.class);
    private final AnnualLeavePromotionLegalRates rates = mock(AnnualLeavePromotionLegalRates.class);
    private final LeavePromoRefusalRepository refusals = mock(LeavePromoRefusalRepository.class);
    private final WorkHoursService workHours = mock(WorkHoursService.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final AnnualLeaveUnpaidService service = new AnnualLeaveUnpaidService(ledger, promotions, rates, refusals,
            workHours, employees);
    private final List<LedgerRow> rows = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(ledger.findUnpaidCandidates(eq(C), any(), any())).thenReturn(List.of(EMP));
        when(ledger.findEntries(C, EMP)).thenReturn(rows);
        when(rates.trackOf(any(), any(), any())).thenReturn(Optional.of(Track.ONE_YEAR_OR_MORE));
        when(employees.findByEnterCdAndEmpId(C, EMP)).thenReturn(Optional.empty());
        when(workHours.currentShift(eq(C), eq(EMP), any())).thenReturn(new WorkHoursService.Shift(null, null));
        when(refusals.findOne(eq(C), eq(EMP), any())).thenReturn(Optional.empty());
        when(promotions.findByEmp(C, EMP)).thenReturn(List.of());
    }

    private static LedgerRow row(long id, String type, long num, long den, LocalDate entryDate) {
        return new LedgerRow(id, EMP, type, "HIRE_DATE", "ANNUAL", GRANT, entryDate, num, den, null, null, LAST,
                null, null, null, null);
    }

    private static NoticeRow notice(long id, String stage, LocalDate sent, LocalDate deadlineTo, LocalDate planned) {
        return new NoticeRow(id, EMP, Track.ONE_YEAR_OR_MORE.name(), LAST, stage, 5, 2, null, deadlineTo, "통지",
                "DOCUMENT", sent.atStartOfDay(), "admin", sent.atTime(10, 0), "admin", null,
                planned == null ? null : planned.atStartOfDay());
    }

    private void expire(long num, long den) {
        rows.add(row(1L, "ACCRUAL", 15, 1, GRANT));
        rows.add(row(2L, "EXPIRE", num, den, EXPIRED_ON));
    }

    private List<UnpaidDays> run() {
        return service.unpaid(C, LocalDate.of(2099, 1, 1), LocalDate.of(2099, 1, 31));
    }

    @Test
    void 촉진_미완료_소멸분은_분수_일수_그대로_대상() {
        expire(5, 2);
        List<UnpaidDays> out = run();
        assertThat(out).singleElement().satisfies(u -> {
            assertThat(u.kind()).isEqualTo(AnnualLeaveUnpaidService.KIND_EXPIRE);
            assertThat(u.promotionExempt()).isFalse();
            assertThat(u.daysNum()).isEqualTo(5);
            assertThat(u.daysDen()).isEqualTo(2);
            assertThat(u.ref()).isEqualTo("AL-EXPIRE:2");
            assertThat(u.note()).contains("제60조 제7항");
        });
    }

    @Test
    void 촉진_완료_1차_촉구와_2차_지정_통보_후_지정일_미출근이면_제61조_면제() {
        expire(5, 2);
        when(promotions.findByEmp(C, EMP)).thenReturn(List.of(
                notice(11L, "FIRST", LocalDate.of(2098, 7, 1), LocalDate.of(2098, 7, 10), null),
                notice(12L, "SECOND", LocalDate.of(2098, 10, 25), LocalDate.of(2098, 10, 31), null)));
        when(promotions.findDates(C, 12L)).thenReturn(List.of(DESIGNATED));
        assertThat(run()).singleElement().satisfies(u -> {
            assertThat(u.promotionExempt()).isTrue();
            assertThat(u.note()).contains("제61조").contains("2차 지정 통보");
        });
    }

    @Test
    void 촉진_완료_근로자가_사용_시기를_제출하고_그날_쉬었으면_면제() {
        expire(1, 1);
        when(promotions.findByEmp(C, EMP)).thenReturn(List.of(
                notice(11L, "FIRST", LocalDate.of(2098, 7, 1), LocalDate.of(2098, 7, 10), LocalDate.of(2098, 7, 5))));
        when(promotions.findDates(C, 11L)).thenReturn(List.of(DESIGNATED));
        assertThat(run()).singleElement().satisfies(u -> assertThat(u.promotionExempt()).isTrue());
    }

    @Test
    void 지정일에_출근해_노무를_받았으면_거부_통지가_있을_때만_면제() {
        expire(1, 1);
        when(promotions.findByEmp(C, EMP)).thenReturn(List.of(
                notice(11L, "FIRST", LocalDate.of(2098, 7, 1), LocalDate.of(2098, 7, 10), null),
                notice(12L, "SECOND", LocalDate.of(2098, 10, 25), LocalDate.of(2098, 10, 31), null)));
        when(promotions.findDates(C, 12L)).thenReturn(List.of(DESIGNATED));
        when(workHours.currentShift(C, EMP, DESIGNATED))
                .thenReturn(new WorkHoursService.Shift(DESIGNATED.atTime(9, 0), null));
        assertThat(run()).singleElement().satisfies(u -> assertThat(u.promotionExempt()).isFalse());

        // 원시 타각 없이 승인 정정으로 출퇴근이 확정된 경우에도 노무수령 거부 통지가 필요하다.
        when(workHours.currentShift(C, EMP, DESIGNATED))
                .thenReturn(new WorkHoursService.Shift(DESIGNATED.atTime(9, 0), DESIGNATED.atTime(18, 0)));
        assertThat(run()).singleElement().satisfies(u -> assertThat(u.promotionExempt()).isFalse());

        when(refusals.findOne(C, EMP, DESIGNATED)).thenReturn(Optional.of(new LeavePromoRefusalRepository.Row(1L,
                EMP, DESIGNATED, 12L, "PUNCH", 1L, LocalDateTime.of(2098, 12, 20, 9, 0), "system", "거부", null)));
        assertThat(run()).singleElement().satisfies(u -> assertThat(u.promotionExempt()).isTrue());
    }

    @Test
    void 촉구를_기한_뒤에_보냈거나_2차_지정이_없으면_촉진_미완료() {
        expire(1, 1);
        when(promotions.findByEmp(C, EMP)).thenReturn(List.of(
                notice(11L, "FIRST", LocalDate.of(2098, 7, 20), LocalDate.of(2098, 7, 10), null),
                notice(12L, "SECOND", LocalDate.of(2098, 10, 25), LocalDate.of(2098, 10, 31), null)));
        assertThat(run()).singleElement().satisfies(u -> assertThat(u.promotionExempt()).isFalse());

        when(promotions.findByEmp(C, EMP)).thenReturn(List.of(
                notice(11L, "FIRST", LocalDate.of(2098, 7, 1), LocalDate.of(2098, 7, 10), null)));
        assertThat(run()).singleElement().satisfies(u -> assertThat(u.promotionExempt()).isFalse());
    }

    @Test
    void 촉진_대상이_아닌_발생분은_통지가_있어도_면제하지_않음() {
        expire(1, 1);
        when(rates.trackOf(any(), any(), any())).thenReturn(Optional.empty());
        assertThat(run()).singleElement().satisfies(u -> assertThat(u.promotionExempt()).isFalse());
    }

    @Test
    void 퇴직자는_퇴직일까지_소멸하지_않은_남은_일수와_정산_일수를_면제_없이_넘김() {
        LocalDate retire = LocalDate.of(2099, 1, 15);
        LocalDate grant2 = LocalDate.of(2099, 1, 1);
        rows.add(new LedgerRow(1L, EMP, "ACCRUAL", "HIRE_DATE", "ANNUAL", grant2, grant2, 15, 1, null, null,
                LocalDate.of(2099, 12, 31), null, null, null, null));
        rows.add(new LedgerRow(2L, EMP, "USE", "HIRE_DATE", "ANNUAL", grant2, LocalDate.of(2099, 1, 5), 7, 2, null,
                null, LocalDate.of(2099, 12, 31), null, null, null, null));
        rows.add(new LedgerRow(3L, EMP, "SETTLEMENT", "FISCAL_YEAR", "ANNUAL", grant2, retire, 1, 2, null, null,
                null, null, null, null, null));
        Employee emp = mock(Employee.class);
        when(emp.getRetireDate()).thenReturn(retire);
        when(employees.findByEnterCdAndEmpId(C, EMP)).thenReturn(Optional.of(emp));
        // 15 - 3.5 + 0.5 = 12일
        assertThat(run()).singleElement().satisfies(u -> {
            assertThat(u.kind()).isEqualTo(AnnualLeaveUnpaidService.KIND_RETIRE);
            assertThat(u.promotionExempt()).isFalse();
            assertThat(u.daysNum() * 1).isEqualTo(12 * u.daysDen());
            assertThat(u.ref()).isEqualTo("AL-RETIRE:" + retire);
        });
    }

    @Test
    void 퇴직_전_휴가_승인으로_잔여가_없어지면_같은_출처로_0일을_넘긴다() {
        LocalDate retire = LocalDate.of(2099, 1, 15);
        LocalDate grant = retire.minusDays(10);
        Employee emp = mock(Employee.class);
        when(emp.getRetireDate()).thenReturn(retire);
        when(employees.findByEnterCdAndEmpId(C, EMP)).thenReturn(Optional.of(emp));
        rows.add(new LedgerRow(1L, EMP, "ACCRUAL", "HIRE_DATE", "ANNUAL", grant, grant, 1, 1, null, null,
                retire.plusMonths(1), null, null, null, null));
        UnpaidDays before = run().get(0);
        assertThat(before.daysNum()).isOne();
        rows.add(new LedgerRow(2L, EMP, "USE", "HIRE_DATE", "ANNUAL", grant, retire.minusDays(1), 1, 1, null,
                null, retire.plusMonths(1), null, null, null, null));
        assertThat(run()).singleElement().satisfies(u -> {
            assertThat(u.ref()).isEqualTo(before.ref());
            assertThat(u.daysNum()).isZero();
            assertThat(u.daysDen()).isPositive();
            assertThat(u.promotionExempt()).isFalse();
        });
    }

    @Test
    void 퇴직일이_기간_밖이면_퇴직_잔여를_넘기지_않음() {
        rows.add(row(1L, "ACCRUAL", 15, 1, GRANT));
        Employee emp = mock(Employee.class);
        when(emp.getRetireDate()).thenReturn(LocalDate.of(2099, 3, 1));
        when(employees.findByEnterCdAndEmpId(eq(C), anyLong())).thenReturn(Optional.of(emp));
        assertThat(run()).isEmpty();
    }
}
