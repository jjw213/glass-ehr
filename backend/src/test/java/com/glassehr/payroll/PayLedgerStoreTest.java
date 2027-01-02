package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.appointment.EmpStatus;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

class PayLedgerStoreTest {

    @Test
    void 확정본에_귀속월_말일의_부서와_직급을_이름까지_직접_바인딩한다() {
        var jdbc = mock(JdbcTemplate.class);
        var appointments = mock(AppointmentService.class);
        var tables = mock(PaySalaryTableStore.class);
        var store = spy(new PayLedgerStore(jdbc, appointments, tables));
        LocalDate day = LocalDate.of(2099, 3, 31);
        when(appointments.assignmentsOn("ZZ", day)).thenReturn(Map.of(
                1L, new AssignmentView(1L, day, 10L, "G1", null, EmpStatus.ACTIVE),
                2L, new AssignmentView(2L, day, null, null, null, EmpStatus.ACTIVE)));
        doReturn(Map.of(10L, "예시 원부서")).when(store).deptNames("ZZ", day);
        when(tables.grades("ZZ")).thenReturn(List.of(new PaySalaryTableStore.Grade("G1", "예시 직급")));
        var head = new PayLedgerStore.Head(1, 1, "209903", "REGULAR", "예시", day.plusDays(5),
                1, 2, 200, 0, 200, 0, "test", null);
        store.insert("ZZ", head, List.of(emp(1), emp(2)), List.of());

        var args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, org.mockito.Mockito.times(2)).update(startsWith("INSERT INTO pay_ledger_emp "), args.capture());
        var first = args.getAllValues().getFirst();
        assertThat(first).hasSize(27);
        assertThat(first[11]).isEqualTo(10L);
        assertThat(first[12]).isEqualTo("예시 원부서");
        assertThat(first).endsWith("G1", "예시 직급");
        var second = args.getAllValues().getLast();
        assertThat(second[11]).isNull();
        assertThat(second[12]).isNull();
        assertThat(second[25]).isNull();
        assertThat(second[26]).isNull();
    }

    private PayLedgerStore.Emp emp(long id) {
        return new PayLedgerStore.Emp(id, "ZZ" + id, "예시사원", null, null, null, null, null, 20L, "예시 전보처",
                null, null, null, null, null, null, 100, 100, 0, 0, 100, 0);
    }
}
