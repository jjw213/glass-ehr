package com.glassehr.workperiod;

import java.time.YearMonth;

/**
 * 단계 진행 직전에 모듈이 할 일(예: 근태 월 마감 때 점검·확정 데이터 만들기, #39). work_period 행을 잠근 같은 트랜잭션에서
 * 이력보다 먼저 부른다. 예외를 던지면 단계가 바뀌지 않는다. workperiod 가 근태·급여 모듈을 직접 알지 않게 하려고 둔다.
 */
public interface PeriodAdvanceListener {

    void beforeAdvance(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId);
}
