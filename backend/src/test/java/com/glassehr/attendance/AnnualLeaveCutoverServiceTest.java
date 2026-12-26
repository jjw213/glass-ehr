package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

/** 도입 시점 잔여 연차 넣기 검사. 시작일은 resolve 를 바꿔 끼워 DB 없이 본다. */
class AnnualLeaveCutoverServiceTest {

    private static final String C = "C001";
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AnnualLeaveLedgerMapper ledger = mock(AnnualLeaveLedgerMapper.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final AuthUser user = mock(AuthUser.class);

    private AnnualLeaveCutoverService service(LocalDate cut) {
        when(user.enterCd()).thenReturn(C);
        when(user.loginId()).thenReturn("hr");
        return new AnnualLeaveCutoverService(jdbc, ledger, employees,
                Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneId.of("Asia/Seoul"))) {
            @Override
            public LocalDate resolve(String enterCd) {
                return cut;
            }
        };
    }

    private Employee emp(long id, String no, LocalDate hire, LocalDate retire) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(no);
        when(e.getHireDate()).thenReturn(hire);
        when(e.getRetireDate()).thenReturn(retire);
        when(employees.findByEnterCdAndEmpNo(C, no)).thenReturn(Optional.of(e));
        when(employees.findByEnterCdAndEmpId(C, id)).thenReturn(Optional.of(e));
        return e;
    }

    @Test
    void 일수는_정수_소수_분수로_받는다() {
        assertThat(AnnualLeaveCutoverService.parseDays("15")).isEqualTo(LeaveDays.of(15));
        assertThat(AnnualLeaveCutoverService.parseDays(" 7.5 ")).isEqualTo(new LeaveDays(15, 2));
        assertThat(AnnualLeaveCutoverService.parseDays("11/6")).isEqualTo(new LeaveDays(11, 6));
        assertThat(AnnualLeaveCutoverService.parseDays("0")).isEqualTo(LeaveDays.ZERO);
        for (String bad : new String[] {"", "-1", "1.234", "abc", "3/0", "1,5"}) {
            assertThatThrownBy(() -> AnnualLeaveCutoverService.parseDays(bad)).isInstanceOf(AttendanceException.class);
        }
    }

    @Test
    void 붙여_넣은_행을_시작일_전날_발생_OPENING_으로_넣고_실패한_행은_사유를_돌려준다() {
        AnnualLeaveCutoverService s = service(LocalDate.of(2026, 1, 1));
        emp(1L, "S01", LocalDate.of(2018, 1, 2), null);
        emp(2L, "S02", LocalDate.of(2026, 2, 1), null);   // 시작일 뒤 입사

        List<AnnualLeaveCutoverService.OpeningResult> r = s.addOpenings(user, List.of(
                new AnnualLeaveCutoverService.OpeningRequest(null, "S01", "7.5", null, " 이전 시스템 "),
                new AnnualLeaveCutoverService.OpeningRequest(null, "S02", "3", null, null),
                new AnnualLeaveCutoverService.OpeningRequest(null, "S99", "3", null, null)));

        assertThat(r).extracting(AnnualLeaveCutoverService.OpeningResult::ok).containsExactly(true, false, false);
        assertThat(r.get(1).message()).contains("시작일 뒤에 입사");
        assertThat(r.get(2).message()).contains("사번이 없어요");
        ArgumentCaptor<LedgerRow> row = ArgumentCaptor.forClass(LedgerRow.class);
        verify(ledger).insert(eq(C), row.capture());
        LedgerRow x = row.getValue();
        assertThat(x.entryType()).isEqualTo("ACCRUAL");
        assertThat(x.accrualKind()).isEqualTo("OPENING");
        assertThat(x.leaveBasis()).isEqualTo("HIRE_DATE");
        assertThat(x.grantDate()).isEqualTo(LocalDate.of(2025, 12, 31));
        assertThat(x.periodFrom()).isEqualTo(x.grantDate());
        assertThat(x.lastUsableDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(x.daysNum()).isEqualTo(15);
        assertThat(x.daysDen()).isEqualTo(2);
        assertThat(x.inputNote()).isEqualTo("이전 시스템");
        assertThat(x.createdBy()).isEqualTo("hr");
    }

    @Test
    void 시작일이_없거나_기한이_시작일_전이거나_이미_넣었으면_막는다() {
        emp(1L, "S01", LocalDate.of(2018, 1, 2), null);
        AnnualLeaveCutoverService.OpeningRequest ok =
                new AnnualLeaveCutoverService.OpeningRequest(1L, null, "3", null, null);

        assertThat(service(null).addOpenings(user, List.of(ok)).get(0).message()).contains("시작일을 먼저");
        assertThat(service(LocalDate.of(2026, 1, 1)).addOpenings(user, List.of(
                new AnnualLeaveCutoverService.OpeningRequest(1L, null, "3", LocalDate.of(2025, 12, 31), null)))
                .get(0).message()).contains("사용 기한은 시작일");
        doThrow(new DuplicateKeyException("dup")).when(ledger).insert(eq(C), any());
        assertThat(service(LocalDate.of(2026, 1, 1)).addOpenings(user, List.of(ok)).get(0).message())
                .contains("이미 잔여 연차를 넣은");
    }

    @Test
    void 빈_목록과_너무_많은_행은_거절한다() {
        AnnualLeaveCutoverService s = service(LocalDate.of(2026, 1, 1));
        assertThatThrownBy(() -> s.addOpenings(user, List.of())).isInstanceOf(AttendanceException.class);
        List<AnnualLeaveCutoverService.OpeningRequest> many = java.util.Collections.nCopies(
                AnnualLeaveCutoverService.BULK_MAX + 1, new AnnualLeaveCutoverService.OpeningRequest(1L, null, "1", null, null));
        assertThatThrownBy(() -> s.addOpenings(user, many)).isInstanceOf(AttendanceException.class);
        verify(ledger, never()).insert(any(), any());
    }
}
