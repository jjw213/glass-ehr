package com.glassehr.payroll;

import static com.glassehr.payroll.PayRunJobs.Operation.*;
import static com.glassehr.payroll.PayRunJobs.Status.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

class PayRunJobsTest {
    private final PayRunStore store = mock(PayRunStore.class);
    private final PayCalcService calc = mock(PayCalcService.class);
    private final PayRunService runs = mock(PayRunService.class);
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private final PayRunJobs jobs = new PayRunJobs(store, calc, runs,
            new TransactionTemplate(mock(PlatformTransactionManager.class)), queue::add);
    private final AuthUser user = mock(AuthUser.class);
    private final PayRunStore.Run run = mock(PayRunStore.Run.class);

    PayRunJobsTest() {
        when(user.enterCd()).thenReturn("TEST");
        when(user.homeEnterCd()).thenReturn("TEST");
        when(user.loginId()).thenReturn("demo");
        when(store.find("TEST", 1)).thenReturn(Optional.of(run));
        when(runs.lockRun("TEST", 1)).thenReturn(run);
    }

    @Test
    void 계산_중복과_다른_법인_접근을_막고_단계_진행까지_기다린다() {
        when(run.stage()).thenReturn("INPUT");
        var job = jobs.start(user, 1, CALCULATE);
        assertThat(jobs.start(user, 1, CALCULATE)).isEqualTo(job);
        assertThatThrownBy(() -> jobs.start(user, 1, CONFIRM)).isInstanceOf(PayrollInputException.class);
        assertThat(jobs.running(user)).containsExactly(job);
        AuthUser colleague = mock(AuthUser.class);
        when(colleague.enterCd()).thenReturn("TEST");
        when(colleague.homeEnterCd()).thenReturn("TEST");
        when(colleague.loginId()).thenReturn("demo2");
        assertThat(jobs.running(colleague)).isEmpty();
        assertThat(jobs.start(colleague, 1, CALCULATE)).isEqualTo(job);
        assertThat(queue).hasSize(1);
        AuthUser other = mock(AuthUser.class);
        when(other.enterCd()).thenReturn("OTHER");
        assertThat(jobs.running(other)).isEmpty();
        assertThatThrownBy(() -> jobs.status(other, job.jobId())).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> jobs.start(other, 1, CALCULATE)).isInstanceOf(PayrollInputException.class);
        when(calc.calculate(user, 1)).thenAnswer(inv -> {
            PayRunJobs.progress(12, 25);
            var current = jobs.status(user, job.jobId());
            assertThat(current.processed()).isEqualTo(12);
            assertThat(current.total()).isEqualTo(25);
            assertThat(current.status()).isEqualTo(RUNNING);
            PayRunJobs.progress(25, 25);
            return null;
        });
        queue.remove().run();
        verify(runs).advance(user, 1, "INPUT");
        assertThat(jobs.status(user, job.jobId()).status()).isEqualTo(DONE);
        assertThat(jobs.running(user)).isEmpty();
    }

    @Test
    void 확정본_저장_인원을_세고_실패하면_오류를_유지한다() {
        var job = jobs.start(user, 1, CONFIRM);
        when(runs.advance(user, 1, "CALCULATED")).thenAnswer(inv -> {
            var head = mock(PayLedgerStore.Head.class);
            when(head.payMonth()).thenReturn("209901");
            when(head.payDate()).thenReturn(LocalDate.of(2099, 1, 25));
            var emp = mock(PayLedgerStore.Emp.class);
            new PayLedgerStore(mock(JdbcTemplate.class), mock(AppointmentService.class), mock(PaySalaryTableStore.class))
                    .insert("TEST", head, List.of(emp, emp), List.of());
            throw PayrollInputException.conflict("확정 실패");
        });
        queue.remove().run();
        var failed = jobs.status(user, job.jobId());
        assertThat(failed.status()).isEqualTo(FAILED);
        assertThat(failed.processed()).isEqualTo(2);
        assertThat(failed.total()).isEqualTo(2);
        assertThat(failed.error()).isEqualTo("확정 실패");
        when(run.stage()).thenReturn("CALCULATED");
        var retry = jobs.start(user, 1, RECALCULATE);
        when(calc.calculate(user, 1)).thenThrow(new IllegalStateException("SQL"));
        queue.remove().run();
        assertThat(jobs.status(user, retry.jobId()).error()).doesNotContain("SQL");
    }
}
