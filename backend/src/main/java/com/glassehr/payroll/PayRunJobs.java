package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.workperiod.WorkPeriodException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** 한 서버에서 실행 중인 차수 작업과 최근 조회용 결과만 보관한다. 금액·명단은 기존 조회 API에서만 제공한다. */
@Service
public class PayRunJobs {
    public enum Operation { CALCULATE, RECALCULATE, CONFIRM }
    public enum Status { RUNNING, DONE, FAILED }
    public record View(UUID jobId, long runId, Operation operation, String step, int processed, int total,
            Status status, String error) {}

    private static final class Job {
        final String enterCd;
        final String homeEnterCd;
        final String loginId;
        volatile View view;
        volatile Instant finished;

        Job(AuthUser user, long id, Operation operation) {
            enterCd = user.enterCd();
            homeEnterCd = user.homeEnterCd();
            loginId = user.loginId();
            view = new View(UUID.randomUUID(), id, operation, operation == Operation.CONFIRM ? "확정" : "계산",
                    0, 0, Status.RUNNING, null);
        }

        void update(int processed, int total, Status status, String error) {
            view = new View(view.jobId(), view.runId(), view.operation(), view.step(), processed, total, status, error);
            if (status != Status.RUNNING) finished = Instant.now();
        }
    }

    // 정기 확정은 근무기간 리스너를 경유한다. 같은 작업 스레드의 저장만 세고 동기 호출에는 영향을 주지 않는다.
    private static final ThreadLocal<Job> CURRENT = new ThreadLocal<>();

    static void progress(int processed, int total) {
        Job job = CURRENT.get();
        if (job != null) job.update(processed, total, Status.RUNNING, null);
    }

    private final Map<UUID, Job> jobs = new HashMap<>();
    private final PayRunStore store;
    private final PayCalcService calc;
    private final PayRunService runs;
    private final TransactionTemplate transaction;
    private final Executor executor;

    public PayRunJobs(PayRunStore store, PayCalcService calc, PayRunService runs, TransactionTemplate transaction,
            @Qualifier("applicationTaskExecutor") Executor executor) {
        this.store = store;
        this.calc = calc;
        this.runs = runs;
        this.transaction = transaction;
        this.executor = executor;
    }

    public View start(AuthUser user, long id, Operation operation) {
        String enterCd = user.enterCd();
        store.find(enterCd, id).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        Job job;
        synchronized (this) {
            for (Job existing : jobs.values()) {
                View active = existing.view;
                if (!existing.enterCd.equals(enterCd) || active.runId() != id || active.status() != Status.RUNNING) continue;
                if (active.operation() == operation) return active;
                throw PayrollInputException.conflict("이 차수에서 다른 작업이 진행 중이에요");
            }
            job = new Job(user, id, operation);
            jobs.put(job.view.jobId(), job);
        }
        try {
            executor.execute(() -> execute(job, user, id, operation));
        } catch (RejectedExecutionException e) {
            job.update(0, 0, Status.FAILED, "작업을 시작하지 못했어요. 잠시 뒤 다시 시도해 주세요");
        }
        return job.view;
    }

    private void execute(Job job, AuthUser user, long id, Operation operation) {
        CURRENT.set(job);
        try {
            transaction.executeWithoutResult(tx -> {
                if (operation == Operation.CONFIRM) {
                    runs.advance(user, id, "CALCULATED");
                } else {
                    String from = operation == Operation.CALCULATE ? "INPUT" : "CALCULATED";
                    if (!from.equals(runs.lockRun(user.enterCd(), id).stage())) {
                        throw PayrollInputException.conflict("차수 단계가 바뀌었어요. 다시 불러와 주세요");
                    }
                    calc.calculate(user, id);
                    if (operation == Operation.CALCULATE) runs.advance(user, id, from);
                }
            });
            job.update(job.view.processed(), job.view.total(), Status.DONE, null);
        } catch (RuntimeException e) {
            String message = e instanceof PayrollInputException || e instanceof WorkPeriodException
                    ? e.getMessage() : "급여 작업을 처리하지 못했어요. 잠시 뒤 다시 시도해 주세요";
            job.update(job.view.processed(), job.view.total(), Status.FAILED, message);
        } finally {
            CURRENT.remove();
        }
    }

    synchronized View status(AuthUser user, UUID id) {
        Job job = jobs.get(id);
        if (job == null || !job.enterCd.equals(user.enterCd())) {
            throw PayrollInputException.notFound("급여 작업을 찾을 수 없어요");
        }
        return job.view;
    }

    synchronized List<View> running(AuthUser user) {
        // 새로고침 때 다른 담당자의 창을 자동으로 열지 않는다. 같은 차수의 중복 요청은 담당자와 무관하게 합친다.
        return jobs.values().stream().filter(j -> j.enterCd.equals(user.enterCd())
                && j.homeEnterCd.equals(user.homeEnterCd()) && j.loginId.equals(user.loginId())).map(j -> j.view)
                .filter(v -> v.status() == Status.RUNNING).toList();
    }

    @Scheduled(fixedDelayString = "PT5M")
    synchronized void expire() {
        Instant cutoff = Instant.now().minus(Duration.ofHours(1));
        jobs.values().removeIf(j -> j.finished != null && j.finished.isBefore(cutoff));
    }
}
