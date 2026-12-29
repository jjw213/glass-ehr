package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

class PaySlipStoreTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PaySlipStore store = new PaySlipStore(jdbc);
    private final Timestamp at = Timestamp.valueOf("2099-03-25 09:00:00");

    @Test
    void 동시_최초_열람으로_삽입이_겹치면_같은_확정본과_사원의_횟수를_다시_갱신한다() {
        when(jdbc.update(startsWith("UPDATE pay_slip_view"), eq(at), eq(at), eq("S01"), eq(7L), eq(2), eq(3L)))
                .thenReturn(0, 1);
        when(jdbc.update(startsWith("INSERT INTO pay_slip_view"), eq("S01"), eq(7L), eq(2), eq(3L), eq(at), eq(at)))
                .thenThrow(new DuplicateKeyException("pk_pay_slip_view"));

        store.recordView("S01", 7L, 2, 3L, at.toLocalDateTime());

        verify(jdbc, times(2)).update(startsWith("UPDATE pay_slip_view"), eq(at), eq(at), eq("S01"), eq(7L), eq(2), eq(3L));
    }

    @Test
    void 중복_오류_뒤에도_갱신할_행이_없으면_오류를_숨기지_않는다() {
        var conflict = new DuplicateKeyException("pk_pay_slip_view");
        when(jdbc.update(startsWith("INSERT INTO pay_slip_view"), eq("S01"), eq(7L), eq(2), eq(3L), eq(at), eq(at)))
                .thenThrow(conflict);
        assertThatThrownBy(() -> store.recordView("S01", 7L, 2, 3L, at.toLocalDateTime())).isSameAs(conflict);
    }
}
