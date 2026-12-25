package com.glassehr.workperiod;

import java.time.YearMonth;

/**
 * 단계 진행 직전에 모듈이 할 일(예: 근태 월 마감 때 점검·확정 데이터 만들기, #39). work_period 행을 잠근 같은 트랜잭션에서
 * 이력보다 먼저 부른다. 예외를 던지면 단계가 바뀌지 않는다. workperiod 가 근태·급여 모듈을 직접 알지 않게 하려고 둔다.
 */
public interface PeriodAdvanceListener {

    void beforeAdvance(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId);

    /**
     * 단계 되돌리기 직전(같은 트랜잭션, 이력보다 먼저). 예외를 던지면 단계가 바뀌지 않는다.
     * 급여 정기 차수 단계를 급여 월과 함께 움직이는 데 쓴다(#416, 급여 설계 3.3 D4).
     */
    default void beforeRevert(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId) {
    }
}
