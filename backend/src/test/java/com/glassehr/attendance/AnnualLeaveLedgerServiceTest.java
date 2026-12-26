package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeaveLedgerMapper.BasisSetting;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.AnnualLeaveRules.Attendance;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * 연차 원장 반영 구조 검사. 기준값은 법정 값과 다른 시험용 값(기본 10일, 월 2일)이라 법령 정답이 아니다.
 * 법정 정답은 AnnualLeaveFixtureTest(tests/legal-fixtures/annual-leave*.csv)가 본다.
 */
class AnnualLeaveLedgerServiceTest {

    private static final String C = "C001";
    private static final long EMP = 7L;
    private static final AnnualLeaveRules.Rates TEST_RATES =
            new AnnualLeaveRules.Rates(10, new BigDecimal("80"), 2, 1, 2, 1, 20);

    private final AnnualLeaveLedgerMapper mapper = mock(AnnualLeaveLedgerMapper.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final AnnualLeaveAttendanceSource source = mock(AnnualLeaveAttendanceSource.class);
    private final AnnualLeaveLegalRates rates = mock(AnnualLeaveLegalRates.class);
    private final Employee emp = mock(Employee.class);
    private AnnualLeaveLedgerService service;

    @BeforeEach
    void setUp() {
        service = new AnnualLeaveLedgerService(mapper, employees, source, rates, new NoApprovedLeaveProvider(),
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneId.of("Asia/Seoul")));
        when(employees.findForUpdate(C, EMP)).thenReturn(Optional.of(emp));
        when(rates.asOf(any())).thenReturn(TEST_RATES);
        when(mapper.findEntries(C, EMP)).thenReturn(List.of());
    }

    private void employee(LocalDate hire, LocalDate retire) {
        when(emp.getHireDate()).thenReturn(hire);
        when(emp.getRetireDate()).thenReturn(retire);
    }

    private void attendance(Set<LocalDate> scheduled, List<String> unresolved) {
        when(source.load(eq(C), anyLong(), any(), any())).thenReturn(new AnnualLeaveAttendanceSource.Input(
                new Attendance(scheduled, Set.of(), List.of()), unresolved,
                Set.of("MATERNITY_INPUT_UNLINKED")));
    }

    private List<LedgerRow> inserted(int times) {
        ArgumentCaptor<LedgerRow> rows = ArgumentCaptor.forClass(LedgerRow.class);
        verify(mapper, times(times)).insert(eq(C), rows.capture());
        return rows.getAllValues();
    }

    @Test
    void 원장을_읽기_전에_승인과_같은_사원_행을_잠근다() {
        employee(LocalDate.of(2025, 1, 1), null);
        attendance(Set.of(), List.of());

        service.sync(C, EMP, LocalDate.of(2025, 1, 1));

        InOrder order = inOrder(employees, mapper);
        order.verify(employees).findForUpdate(C, EMP);
        order.verify(mapper).findEntries(C, EMP);
        verify(employees, never()).findByEnterCdAndEmpId(C, EMP);
    }

    @Test
    void 새_발생을_원장에_넣고_연결되지_않은_입력을_표시한다() {
        employee(LocalDate.of(2025, 1, 1), null);
        attendance(Set.of(), List.of());

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2025, 3, 2));

        assertThat(o.status()).isEqualTo("DONE");
        assertThat(o.accruals()).isEqualTo(2);
        List<LedgerRow> rows = inserted(2);
        assertThat(rows).extracting(LedgerRow::grantDate)
                .containsExactly(LocalDate.of(2025, 2, 1), LocalDate.of(2025, 3, 1));
        assertThat(rows.get(0).entryType()).isEqualTo("ACCRUAL");
        assertThat(rows.get(0).accrualKind()).isEqualTo("MONTHLY_FIRST_YEAR");
        assertThat(rows.get(0).daysNum()).isEqualTo(2);
        assertThat(rows.get(0).leaveBasis()).isEqualTo("HIRE_DATE");
        assertThat(rows.get(0).inputNote()).isEqualTo("MATERNITY_INPUT_UNLINKED,USAGE_INPUT_UNLINKED");
        verify(source).load(C, EMP, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 3, 1));
    }

    @Test
    void 다시_돌려도_이미_있는_발생은_넣지_않는다() {
        employee(LocalDate.of(2025, 1, 1), null);
        attendance(Set.of(), List.of());
        service.sync(C, EMP, LocalDate.of(2025, 3, 2));
        List<LedgerRow> first = inserted(2);
        when(mapper.findEntries(C, EMP)).thenReturn(first);

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2025, 3, 2));

        assertThat(o.accruals()).isZero();
        assertThat(o.conflicts()).isEmpty();
        inserted(2);
    }

    @Test
    void 원장과_재계산_일수가_다르면_고치지_않고_알린다() {
        employee(LocalDate.of(2025, 1, 1), null);
        attendance(Set.of(), List.of());
        when(mapper.findEntries(C, EMP)).thenReturn(List.of(new LedgerRow(1L, EMP, "ACCRUAL", "HIRE_DATE",
                "MONTHLY_FIRST_YEAR", LocalDate.of(2025, 2, 1), LocalDate.of(2025, 2, 1), 1, 1, LocalDate.of(2025, 1, 1),
                LocalDate.of(2025, 1, 31), LocalDate.of(2025, 12, 31), "x", null, "t", null)));

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2025, 2, 2));

        assertThat(o.accruals()).isZero();
        assertThat(o.conflicts()).singleElement().asString().contains("원장 1일, 재계산 2일");
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 과거_정정으로_사라진_발생은_원장과의_충돌로_알린다() {
        employee(LocalDate.of(2025, 1, 1), null);
        Set<LocalDate> scheduled = Set.of(LocalDate.of(2025, 1, 2));
        when(source.load(eq(C), anyLong(), any(), any())).thenReturn(new AnnualLeaveAttendanceSource.Input(
                new Attendance(scheduled, scheduled, List.of()), List.of(), Set.of()));
        when(mapper.findEntries(C, EMP)).thenReturn(List.of(new LedgerRow(1L, EMP, "ACCRUAL", "HIRE_DATE",
                "MONTHLY_FIRST_YEAR", LocalDate.of(2025, 2, 1), LocalDate.of(2025, 2, 1), 2, 1,
                LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 31), LocalDate.of(2025, 12, 31), "x", null, "t", null)));

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2025, 2, 2));

        assertThat(o.conflicts()).singleElement().asString().contains("원장에만 있고 재계산에서는 발생하지 않아요");
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 같은_발생일의_종류가_바뀌면_새_발생을_중복해_넣지_않는다() {
        employee(LocalDate.of(2025, 1, 1), null);
        Set<LocalDate> scheduled = Set.of(LocalDate.of(2025, 1, 2), LocalDate.of(2025, 2, 2),
                LocalDate.of(2025, 3, 2), LocalDate.of(2025, 4, 2), LocalDate.of(2025, 5, 2));
        when(source.load(eq(C), anyLong(), any(), any())).thenReturn(new AnnualLeaveAttendanceSource.Input(
                new Attendance(scheduled, Set.of(LocalDate.of(2025, 1, 2), LocalDate.of(2025, 2, 2)), List.of()),
                List.of(), Set.of()));
        when(mapper.findEntries(C, EMP)).thenReturn(List.of(new LedgerRow(1L, EMP, "ACCRUAL", "HIRE_DATE",
                "ANNUAL", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 1), 10, 1,
                LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), LocalDate.of(2026, 12, 31), "x", null, "t", null)));

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2026, 1, 2));

        assertThat(o.conflicts()).anySatisfy(c -> assertThat(c).contains("원장 발생 종류 ANNUAL", "재계산 발생 종류 MONTHLY_LOW_ATTENDANCE"));
        ArgumentCaptor<LedgerRow> rows = ArgumentCaptor.forClass(LedgerRow.class);
        verify(mapper, atLeastOnce()).insert(eq(C), rows.capture());
        assertThat(rows.getAllValues()).filteredOn(r -> r.entryType().equals("ACCRUAL"))
                .noneSatisfy(r -> assertThat(r.grantDate()).isEqualTo(LocalDate.of(2026, 1, 1)));
    }

    @Test
    void 같은_날의_최초_1년_월_단위분과_회계연도_비례분을_모두_넣는다() {
        employee(LocalDate.of(2024, 7, 1), null);
        when(mapper.findSetting(eq(C), any())).thenReturn(new BasisSetting("FISCAL_YEAR", "0101"));
        attendance(Set.of(LocalDate.of(2024, 6, 3), LocalDate.of(2024, 7, 2)), List.of());

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2025, 1, 2));

        assertThat(o.accruals()).isEqualTo(7);
        assertThat(o.conflicts()).isEmpty();
        assertThat(inserted(7)).filteredOn(r -> r.grantDate().equals(LocalDate.of(2025, 1, 1)))
                .extracting(LedgerRow::accrualKind)
                .containsExactlyInAnyOrder("MONTHLY_FIRST_YEAR", "PRORATED");
    }

    @Test
    void 사용_기간이_지난_발생분은_남은_일수로_소멸한다() {
        employee(LocalDate.of(2025, 1, 1), null);
        attendance(Set.of(LocalDate.of(2025, 6, 2)), List.of());

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2026, 1, 2));

        // 최초 1년 월 단위 11건 + 1년 발생 1건, 월 단위분은 최초 1년 끝(2025-12-31) 다음 날 소멸(제60조 제7항 단서)
        assertThat(o.accruals()).isEqualTo(12);
        assertThat(o.expirations()).isEqualTo(11);
        List<LedgerRow> expires = inserted(23).stream().filter(r -> r.entryType().equals("EXPIRE")).toList();
        assertThat(expires).allSatisfy(r -> {
            assertThat(r.entryDate()).isEqualTo(LocalDate.of(2026, 1, 1));
            assertThat(r.daysNum()).isEqualTo(2);
            assertThat(r.inputNote()).isEqualTo("USAGE_INPUT_UNLINKED");
        });
    }

    @Test
    void 사용_기간_중_퇴직하면_소멸로_적지_않는다() {
        employee(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 6, 30));
        attendance(Set.of(), List.of());

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2026, 1, 2));

        assertThat(o.accruals()).isEqualTo(5);
        assertThat(o.expirations()).isZero();
        verify(source).load(C, EMP, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 6, 30));
    }

    @Test
    void 처리_기준이_없는_입력이_있으면_원장에_쓰지_않는다() {
        employee(LocalDate.of(2025, 1, 1), null);
        attendance(Set.of(), List.of("출근율 처리 기준이 없는 날이에요(HALF_DAY_ABSENT): 2025-01-02"));

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2025, 3, 2));

        assertThat(o.status()).isEqualTo("UNRESOLVED");
        assertThat(o.unresolved()).hasSize(1);
        verify(mapper, never()).insert(any(), any());
    }

    @Test
    void 산정_방식이_바뀐_사원은_보류한다() {
        employee(LocalDate.of(2025, 1, 1), null);
        when(mapper.findSetting(eq(C), any())).thenReturn(new BasisSetting("FISCAL_YEAR", "0101"));
        when(mapper.findEntries(C, EMP)).thenReturn(List.of(new LedgerRow(1L, EMP, "ACCRUAL", "HIRE_DATE",
                "MONTHLY_FIRST_YEAR", LocalDate.of(2025, 2, 1), LocalDate.of(2025, 2, 1), 2, 1, LocalDate.of(2025, 1, 1),
                LocalDate.of(2025, 1, 31), LocalDate.of(2025, 12, 31), "x", null, "t", null)));

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2025, 3, 2));

        assertThat(o.status()).isEqualTo("UNRESOLVED");
        verify(source, never()).load(any(), anyLong(), any(), any());
    }

    @Test
    void 입사_전이면_건너뛴다() {
        employee(LocalDate.of(2025, 1, 1), null);
        assertThat(service.sync(C, EMP, LocalDate.of(2024, 12, 31)).status()).isEqualTo("SKIPPED");
    }

    @Test
    void 회계연도_퇴직_정산은_시작일_당일_퇴직부터_생성한다() {
        LocalDate cut = LocalDate.of(2026, 1, 1);
        service = new AnnualLeaveLedgerService(mapper, employees, source, rates, new NoApprovedLeaveProvider(),
                Clock.fixed(Instant.parse("2026-01-02T00:00:00Z"), ZoneId.of("Asia/Seoul")), company -> cut);
        when(mapper.findSetting(eq(C), any())).thenReturn(new BasisSetting("FISCAL_YEAR", "0101"));
        attendance(Set.of(), List.of());
        LocalDate hire = LocalDate.of(2024, 7, 1);
        employee(hire, LocalDate.of(2025, 8, 1));
        assertThat(service.sync(C, EMP, cut.plusDays(1)).settlements()).isZero();
        inserted(0);

        employee(hire, cut);
        assertThat(service.sync(C, EMP, cut.plusDays(1)).settlements()).isEqualTo(1);
    }

    @Test
    void 회계연도_기준_퇴직자는_정산을_한_번_남긴다() {
        employee(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 3, 15));
        when(mapper.findSetting(eq(C), any())).thenReturn(new BasisSetting("FISCAL_YEAR", "0101"));
        attendance(Set.of(), List.of());

        AnnualLeaveLedgerService.Outcome o = service.sync(C, EMP, LocalDate.of(2025, 4, 1));

        assertThat(o.accruals()).isEqualTo(2);
        assertThat(o.settlements()).isEqualTo(1);
        List<LedgerRow> rows = inserted(3);
        LedgerRow s = rows.get(2);
        assertThat(s.entryType()).isEqualTo("SETTLEMENT");
        assertThat(s.leaveBasis()).isEqualTo("FISCAL_YEAR");
        assertThat(s.grantDate()).isEqualTo(LocalDate.of(2025, 3, 15));
        assertThat(s.daysNum()).isZero();
        assertThat(s.inputNote()).isEqualTo("입사일 기준 4, 회계연도 기준 4, 차이 0");
        // 입사 회계연도 시작일부터 자료를 읽는다(비례분 분모).
        verify(source).load(C, EMP, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 3, 15));

        List<LedgerRow> ledger = new ArrayList<>(rows);
        when(mapper.findEntries(C, EMP)).thenReturn(ledger);
        assertThat(service.sync(C, EMP, LocalDate.of(2025, 4, 2)).settlements()).isZero();
    }

    @Test
    void 입사_회계연도_시작일() {
        java.time.MonthDay apr = java.time.MonthDay.of(4, 1);
        assertThat(AnnualLeaveLedgerService.hireFiscalYearStart(LocalDate.of(2025, 3, 31), apr))
                .isEqualTo(LocalDate.of(2024, 4, 1));
        assertThat(AnnualLeaveLedgerService.hireFiscalYearStart(LocalDate.of(2025, 4, 1), apr))
                .isEqualTo(LocalDate.of(2025, 4, 1));
    }

    // ───── 연차 자동 계산 시작일(도입일, AnnualLeaveCutover) ─────

    private AnnualLeaveLedgerService withCutover(LocalDate cut) {
        return new AnnualLeaveLedgerService(mapper, employees, source, rates, new NoApprovedLeaveProvider(),
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneId.of("Asia/Seoul")), enterCd -> cut);
    }

    @Test
    void 시작일_전_입사자는_시작일부터만_집계를_읽고_시작일_전_발생은_만들지_않는다() {
        employee(LocalDate.of(2018, 1, 2), null);
        attendance(Set.of(), List.of());   // 시작일 뒤 집계: 1/1 휴일뿐(소정근로일 없음)

        AnnualLeaveLedgerService.Outcome o = withCutover(LocalDate.of(2026, 1, 1)).sync(C, EMP, LocalDate.of(2026, 3, 1));

        assertThat(o.status()).isEqualTo("DONE");
        verify(source).load(C, EMP, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 28));
        List<LedgerRow> rows = inserted(1);
        // 2025-01-02~2026-01-01 판단 기간: 시작일 전 평일은 출근으로 봐 출근율 충족 → 1/2 연 단위 발생
        assertThat(rows.get(0).accrualKind()).isEqualTo("ANNUAL");
        assertThat(rows.get(0).grantDate()).isEqualTo(LocalDate.of(2026, 1, 2));
        assertThat(rows).noneMatch(r -> r.grantDate().isBefore(LocalDate.of(2026, 1, 1)));
    }

    @Test
    void 시작일이_입사일보다_앞이면_예전처럼_입사일부터_계산한다() {
        employee(LocalDate.of(2025, 1, 1), null);
        attendance(Set.of(), List.of());

        AnnualLeaveLedgerService.Outcome o = withCutover(LocalDate.of(2024, 6, 1)).sync(C, EMP, LocalDate.of(2025, 3, 2));

        assertThat(o.accruals()).isEqualTo(2);
        verify(source).load(C, EMP, LocalDate.of(2025, 1, 1), LocalDate.of(2025, 3, 1));
    }

    @Test
    void 도입_시점_잔여_연차와_시작일_전_발생은_불일치로_알리지_않고_기한이_지나면_소멸한다() {
        employee(LocalDate.of(2018, 1, 2), null);
        attendance(Set.of(), List.of());
        when(mapper.findEntries(C, EMP)).thenReturn(List.of(
                new LedgerRow(1L, EMP, "ACCRUAL", "HIRE_DATE", "OPENING", LocalDate.of(2025, 12, 31),
                        LocalDate.of(2025, 12, 31), 15, 2, LocalDate.of(2025, 12, 31), LocalDate.of(2025, 12, 31),
                        LocalDate.of(2026, 1, 31), "도입 시점 잔여", null, "hr", null),
                new LedgerRow(2L, EMP, "ACCRUAL", "HIRE_DATE", "ANNUAL", LocalDate.of(2025, 1, 2),
                        LocalDate.of(2025, 1, 2), 15, 1, LocalDate.of(2024, 1, 2), LocalDate.of(2025, 1, 1),
                        LocalDate.of(2026, 1, 1), "x", null, "t", null)));

        AnnualLeaveLedgerService.Outcome o = withCutover(LocalDate.of(2026, 1, 1)).sync(C, EMP, LocalDate.of(2026, 3, 1));

        assertThat(o.conflicts()).isEmpty();
        List<LedgerRow> rows = inserted(3);
        assertThat(rows).filteredOn(r -> r.entryType().equals("EXPIRE"))
                .extracting(LedgerRow::accrualKind).containsExactlyInAnyOrder("OPENING", "ANNUAL");
        assertThat(rows).filteredOn(r -> r.entryType().equals("EXPIRE") && r.accrualKind().equals("OPENING"))
                .singleElement().satisfies(r -> {
                    assertThat(r.daysNum()).isEqualTo(15);
                    assertThat(r.daysDen()).isEqualTo(2);
                    assertThat(r.entryDate()).isEqualTo(LocalDate.of(2026, 2, 1));
                });
    }

    @Test
    void 시작일_전_평일만_출근한_소정근로일로_더한다() {
        Attendance base = new Attendance(Set.of(LocalDate.of(2026, 1, 5)), Set.of(LocalDate.of(2026, 1, 5)), List.of());
        Attendance a = AnnualLeaveCutover.assumePresentBefore(base, LocalDate.of(2025, 12, 26), LocalDate.of(2025, 12, 31));

        // 12/26(금), 12/29~31(월~수). 12/27·28 주말은 빼고, 시작일 뒤 결근은 그대로
        assertThat(a.scheduledWorkDays()).containsExactlyInAnyOrder(LocalDate.of(2025, 12, 26), LocalDate.of(2025, 12, 29),
                LocalDate.of(2025, 12, 30), LocalDate.of(2025, 12, 31), LocalDate.of(2026, 1, 5));
        assertThat(a.absentDays()).containsExactly(LocalDate.of(2026, 1, 5));
        assertThat(AnnualLeaveCutover.assumePresentBefore(base, LocalDate.of(2026, 1, 1), LocalDate.of(2025, 12, 31)))
                .isSameAs(base);
    }
}
