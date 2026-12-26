package com.glassehr.attendance;

import com.glassehr.attendance.DailySummaryBoardService.BulkResult;
import com.glassehr.attendance.WorkSummaryBatchStore.RunRow;
import com.glassehr.attendance.WorkSummaryBatchStore.SettingRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 근무 집계 자동화(#313, 저장소 주인 결정 2026-12-11). 일별 근로시간 집계(#29, {@link WorkHoursService#recalculate})를
 * 월중에도 최신으로 둔다. 법령 수치 없음(회사 운영 설정) — 계산 규칙은 기존 재계산 그대로다.
 *
 * <ul>
 *   <li>집계 배치: 법인별 설정(사용 여부·하루 1~6회 서울 시각). 각 시각 슬롯은 전날을 그 법인의 재직 사원 전체로
 *       다시 집계한다({@link DailySummaryBoardService#recalculateBulk} — 마감된 근태 월은 건너뛰고 사원별 실패는 계속).
 *       같은 슬롯은 실행 기록 행 선점으로 여러 서버여도 한 번만 돈다.</li>
 *   <li>타각 즉시 집계: 그날 적용 근태 실적 기준이 타각 정책이고 "타각 시 바로 개인 집계"가 켜져 있으면 타각 커밋 뒤
 *       그 사원의 근무 시작일을 다시 집계한다. 실패해도 타각은 그대로 두고 기록만 남긴다(다음 배치가 다시 계산).</li>
 * </ul>
 * 일별 근무 실적 생성(#285)처럼 같은 배치에 붙을 일은 {@link #runSlot} 안에 단계를 더한다.
 */
@Service
public class WorkSummaryBatchService {

    static final String ACTOR = "work-summary-batch";
    /** 설정이 없을 때 기본값: 켜짐, 매일 03:00 1회(#313 결정 1). */
    static final List<String> DEFAULT_TIMES = List.of("03:00");
    static final int MAX_TIMES = 6;
    static final int RECENT_RUNS = 20;
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HH:mm")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final Logger log = LoggerFactory.getLogger(WorkSummaryBatchService.class);

    private final WorkSummaryBatchStore store;
    private final DailySummaryBoardService board;
    private final WorkHoursService workHours;
    private final AttendanceRecordPolicyService recordPolicies;
    private final WorkPeriodGuard periods;
    private final TransactionTemplate newTransaction;
    private final Clock clock;

    public record Setting(boolean enabled, List<String> times, String updatedBy, LocalDateTime updatedAt) {
    }

    public record SettingRequest(Boolean enabled, List<String> times) {
    }

    public record View(Setting setting, List<RunRow> runs) {
    }

    @Autowired
    public WorkSummaryBatchService(WorkSummaryBatchStore store, DailySummaryBoardService board,
            WorkHoursService workHours, AttendanceRecordPolicyService recordPolicies, WorkPeriodGuard periods,
            PlatformTransactionManager manager) {
        this(store, board, workHours, recordPolicies, periods, manager, Clock.system(PunchDtos.SEOUL));
    }

    WorkSummaryBatchService(WorkSummaryBatchStore store, DailySummaryBoardService board, WorkHoursService workHours,
            AttendanceRecordPolicyService recordPolicies, WorkPeriodGuard periods, PlatformTransactionManager manager,
            Clock clock) {
        this.store = store;
        this.board = board;
        this.workHours = workHours;
        this.recordPolicies = recordPolicies;
        this.periods = periods;
        this.clock = clock;
        TransactionTemplate t = new TransactionTemplate(manager);
        t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.newTransaction = t;
    }

    LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    // ------------------------------------------------------------------ 설정 API

    @Transactional(readOnly = true)
    public View view(String enterCd) {
        return new View(setting(enterCd), store.recentRuns(enterCd, RECENT_RUNS));
    }

    @Transactional
    public View save(AuthUser user, SettingRequest req) {
        if (req == null || req.enabled() == null) {
            throw AttendanceException.badRequest("사용 여부를 골라 주세요");
        }
        List<String> times = normalize(req.times());
        store.saveSetting(user.enterCd(), req.enabled(), String.join(",", times), user.loginId(), now());
        return view(user.enterCd());
    }

    /** 1~6개, 'HH:mm'(00:00~23:59), 중복 불가. 오름차순으로 돌려준다. */
    static List<String> normalize(List<String> raw) {
        if (raw == null || raw.isEmpty() || raw.size() > MAX_TIMES) {
            throw AttendanceException.badRequest("실행 시각은 1~" + MAX_TIMES + "개로 정해 주세요");
        }
        TreeSet<String> out = new TreeSet<>();
        for (String s : raw) {
            String t = s == null ? "" : s.trim();
            try {
                LocalTime.parse(t, HHMM);
            } catch (DateTimeParseException e) {
                throw AttendanceException.badRequest("실행 시각은 00:00~23:59 형식으로 적어 주세요: " + t);
            }
            if (!out.add(t)) {
                throw AttendanceException.badRequest("같은 실행 시각을 두 번 넣을 수 없어요: " + t);
            }
        }
        return new ArrayList<>(out);
    }

    Setting setting(String enterCd) {
        Optional<SettingRow> row = store.setting(enterCd);
        return row.map(r -> new Setting(r.enabled(), Arrays.asList(r.runTimes().split(",")), r.updatedBy(),
                r.updatedAt())).orElse(new Setting(true, DEFAULT_TIMES, null, null));
    }

    // ------------------------------------------------------------------ 배치

    /**
     * 한 법인: 설정이 켜져 있으면 오늘 이미 지난 시각 슬롯 중 아직 실행(선점)되지 않은 것만 돌린다. 대상일은 전날.
     *
     * @return 이번에 실행한 슬롯 수
     */
    public int runDue(String enterCd, LocalDateTime now) {
        return runDue(enterCd, null, now);
    }

    int runDue(String enterCd, LocalDateTime previous, LocalDateTime now) {
        return runDue(enterCd, previous, now, null);
    }

    /**
     * lastTarget 이 있으면 대상일이 그날 이하인 슬롯만 실행한다(#430: 근태 해지 뒤 읽기 전용 기간에도 종료일까지의 집계는
     * 저장해 둬야 마지막 달 마감 전에 담당자 수정으로 타각 누락을 고칠 수 있다).
     */
    int runDue(String enterCd, LocalDateTime previous, LocalDateTime now, LocalDate lastTarget) {
        Setting s = setting(enterCd);
        if (!s.enabled()) {
            return 0;
        }
        LocalDate today = now.toLocalDate();
        int ran = 0;
        // fixedDelay에는 실행 시간도 더해지므로 실제 직전 폴링 이후의 슬롯을 실행일별로 확인한다.
        if (previous != null) {
            for (LocalDate day = previous.toLocalDate(); day.isBefore(today); day = day.plusDays(1)) {
                ran += runDay(enterCd, s, day, previous, now, lastTarget);
            }
        }
        return ran + runDay(enterCd, s, today, null, now, lastTarget);
    }

    private int runDay(String enterCd, Setting s, LocalDate day, LocalDateTime after, LocalDateTime now,
            LocalDate lastTarget) {
        LocalDate target = day.minusDays(1);
        if (lastTarget != null && target.isAfter(lastTarget)) {
            return 0;
        }
        Set<String> done = new HashSet<>(store.claimedSlots(enterCd, target));
        int ran = 0;
        for (String slot : s.times()) {
            LocalDateTime due = day.atTime(LocalTime.parse(slot, HHMM));
            if (done.contains(slot) || due.isAfter(now) || (after != null && !due.isAfter(after))) {
                continue;
            }
            Optional<Long> runId = store.claim(enterCd, target, slot, now);
            if (runId.isEmpty()) {
                continue; // 다른 서버가 먼저 선점
            }
            runSlot(enterCd, target, runId.get());
            ran++;
        }
        return ran;
    }

    /** 선점한 실행 하나: 대상일을 재직 사원 전체로 다시 집계하고 실행 기록을 끝낸다. */
    void runSlot(String enterCd, LocalDate target, long runId) {
        try {
            // 재계산은 사원의 1주로 확장된다(시작 요일은 법인 설정·근무유형마다 다르다, #355). 새벽 퇴근이 있으면
            // 대상일이 주 시작일인 사원도 전날(이전 주 마지막 날)을 다시 집계하도록 전날을 늘 포함한다.
            LocalDate from = store.hasOvernightOut(enterCd, target)
                    ? target.minusDays(1) : target;
            BulkResult r = board.recalculateBulk(enterCd, null, from, target, ACTOR);
            String msg = r.skippedMonths().isEmpty() ? null : "마감된 근태 월이라 건너뜀: " + r.skippedMonths();
            store.finish(enterCd, runId, now(), r.targets(), r.processed(), r.failed(), r.skipped(), "DONE", msg);
        } catch (RuntimeException ex) {
            log.warn("근무 집계 배치 실패 enterCd={} target={}: {}", enterCd, target, ex.getClass().getSimpleName());
            String msg = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
            store.finish(enterCd, runId, now(), 0, 0, 0, 0, "FAILED", msg.length() > 300 ? msg.substring(0, 300) : msg);
        }
    }

    // ------------------------------------------------------------------ 타각 즉시 집계

    /**
     * 타각 저장 뒤 부른다(타각 트랜잭션 안). 근무 시작일 workDate 의 적용 정책이 타각 즉시 집계를 켠 타각 정책이면
     * 커밋 뒤 그 사원의 그날을 새 트랜잭션으로 다시 집계한다. 정책 조회·재집계가 실패해도 타각은 그대로 둔다.
     */
    public void onPunch(String enterCd, long empId, LocalDate workDate, String actor) {
        Runnable task = () -> aggregateNow(enterCd, empId, workDate, actor);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    private void aggregateNow(String enterCd, long empId, LocalDate workDate, String actor) {
        try {
            // 커밋 직후에도 원래 자원이 연결돼 있으므로 정책 조회부터 새 트랜잭션에서 실행한다.
            newTransaction.executeWithoutResult(st -> {
                var version = recordPolicies.resolve(enterCd, empId, workDate).version();
                if (version != null && version.aggregatesOnPunch()
                        && !periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(workDate))) {
                    workHours.recalculate(enterCd, empId, workDate, workDate, actor);
                }
            });
        } catch (RuntimeException ex) {
            // 타각은 이미 커밋됐다. 개인정보 없이 법인·사원 ID·사유만 남기고 다음 배치가 다시 계산한다.
            log.warn("타각 즉시 집계 실패 enterCd={} empId={} date={}: {}", enterCd, empId, workDate,
                    ex.getClass().getSimpleName());
        }
    }
}
