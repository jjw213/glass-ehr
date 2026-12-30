package com.glassehr.workperiod;

import java.time.YearMonth;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 단계별 잠금 검사 한 곳(docs/common-parts-design.md 5.2). 월 데이터를 쓰는 서비스는 저장 전에
 * {@link #requireOpen}을 부른다. 잠김 → 409.
 * <ul>
 *   <li>근태 월 CLOSED: 그 월 출퇴근·근태 기록·일별 집계 수정, 그 월 근무일 대상 신청 승인</li>
 *   <li>급여 월 CONFIRMED 이후: 그 월 급여 입력 원장·계산 결과·적용 식·항목 설정의 소급 변경(급여 모듈에서 붙인다)</li>
 * </ul>
 */
@Component
public class WorkPeriodGuard {

    private static final String LOCK_ACTOR = "work-period-guard";

    private final WorkPeriodStore store;

    public WorkPeriodGuard(WorkPeriodStore store) {
        this.store = store;
    }

    /** 현재 단계. 기록이 없으면 첫 단계. */
    public String stage(String enterCd, WorkPeriodKind kind, YearMonth month) {
        return store.stage(enterCd, kind, month).orElse(kind.firstStage());
    }

    public boolean isLocked(String enterCd, WorkPeriodKind kind, YearMonth month) {
        return kind.isLocked(stage(enterCd, kind, month));
    }

    /** 잠긴(마감된) 가장 늦은 월. 없으면 빈 값. */
    public java.util.Optional<YearMonth> latestLocked(String enterCd, WorkPeriodKind kind) {
        return store.latestLocked(enterCd, kind);
    }

    /** 근태 정책의 적용 시작일 검사부터 저장까지 근태 마감과 직렬화한다. */
    public void lockAttendancePolicyBoundary(String enterCd) {
        store.lockAttendancePolicyBoundary(enterCd);
    }

    /** 앞 급여 이력의 종료일 검사와 저장을 급여 월 확정과 직렬화한다. */
    public void lockPayrollBoundary(String enterCd) {
        store.lockPeriodBoundary(enterCd);
    }

    /** 기간 행을 잠그고(없으면 첫 단계로 만든다) 현재 단계를 돌려준다. 트랜잭션이 끝날 때까지 단계 변경과 줄 선다. */
    public String lockStage(String enterCd, WorkPeriodKind kind, YearMonth month) {
        return store.lockStage(enterCd, kind, month, LOCK_ACTOR);
    }

    /** 그 월이 잠겼으면 409. */
    public void requireOpen(String enterCd, WorkPeriodKind kind, YearMonth month) {
        // 쓰기 트랜잭션이 끝날 때까지 단계 변경과 같은 기간 행 잠금을 유지한다.
        if (kind.isLocked(store.lockStage(enterCd, kind, month, LOCK_ACTOR))) {
            throw WorkPeriodException.locked(month + " " + kind.label() + "이 마감되어 바꿀 수 없어요."
                    + " 마감 후 수정 요청을 내 주세요");
        }
    }

    /**
     * 출퇴근 잠금 대기 중 월 경계를 넘는 경우에 대비해 현재 월과 다음 월을 월순으로 미리 잠근다.
     * 반환값에는 마감된 월만 들어 있다.
     */
    public Set<YearMonth> lockPunchWindow(String enterCd, YearMonth month) {
        Set<YearMonth> locked = new HashSet<>();
        for (YearMonth candidate : List.of(month, month.plusMonths(1))) {
            if (WorkPeriodKind.ATTENDANCE_MONTH.isLocked(
                    store.lockStage(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, candidate, LOCK_ACTOR))) {
                locked.add(candidate);
            }
        }
        return Set.copyOf(locked);
    }

    /**
     * 정정으로 다시 계산할 전날 월과 근무일 월을 월순으로 잠근다. 근무일 월은 열려 있어야 하며,
     * 전날 월이 마감됐으면 재계산 시작일을 근무일로 좁힌다.
     */
    public java.time.LocalDate lockAttendanceRecalculation(String enterCd, java.time.LocalDate workDate) {
        java.time.LocalDate previousDate = workDate.minusDays(1);
        YearMonth previous = YearMonth.from(previousDate);
        YearMonth current = YearMonth.from(workDate);
        boolean previousLocked = false;
        for (YearMonth candidate : previous.equals(current) ? List.of(current) : List.of(previous, current)) {
            boolean locked = WorkPeriodKind.ATTENDANCE_MONTH.isLocked(
                    store.lockStage(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, candidate, LOCK_ACTOR));
            if (candidate.equals(previous)) {
                previousLocked = locked;
            }
            if (candidate.equals(current) && locked) {
                throw locked(current, WorkPeriodKind.ATTENDANCE_MONTH);
            }
        }
        return previousLocked ? workDate : previousDate;
    }

    public void requirePunchMonthOpen(YearMonth month, Set<YearMonth> lockedMonths) {
        if (lockedMonths.contains(month)) {
            throw locked(month, WorkPeriodKind.ATTENDANCE_MONTH);
        }
    }

    private static WorkPeriodException locked(YearMonth month, WorkPeriodKind kind) {
        return WorkPeriodException.locked(month + " " + kind.label() + "이 마감되어 바꿀 수 없어요."
                + " 마감 후 수정 요청을 내 주세요");
    }

    /**
     * 그 월이 {@code stage} 단계 이상이면 409. 근태 REVIEW(검토)부터 관리자 외 근태 정정 신청을 마감할 때 쓴다(설계 5.2).
     */
    public void requireBefore(String enterCd, WorkPeriodKind kind, YearMonth month, String stage, String message) {
        // 검사 뒤 저장하기 전에 단계가 바뀌지 않도록 단계 변경과 같은 행을 잠근다.
        String current = store.lockStage(enterCd, kind, month, LOCK_ACTOR);
        if (kind.indexOf(current) >= kind.indexOf(stage)) {
            throw WorkPeriodException.locked(message);
        }
    }
}
