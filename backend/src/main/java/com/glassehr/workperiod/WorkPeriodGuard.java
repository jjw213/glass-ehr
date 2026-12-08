package com.glassehr.workperiod;

import java.time.YearMonth;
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

    /** 그 월이 잠겼으면 409. */
    public void requireOpen(String enterCd, WorkPeriodKind kind, YearMonth month) {
        // 쓰기 트랜잭션이 끝날 때까지 단계 변경과 같은 기간 행 잠금을 유지한다.
        if (kind.isLocked(store.lockStage(enterCd, kind, month, LOCK_ACTOR))) {
            throw WorkPeriodException.locked(month + " " + kind.label() + "이 마감되어 바꿀 수 없어요."
                    + " 마감 후 수정 요청을 내 주세요");
        }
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
