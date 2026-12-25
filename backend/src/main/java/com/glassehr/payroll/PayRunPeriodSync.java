package com.glassehr.payroll;

import com.glassehr.workperiod.PeriodAdvanceListener;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.YearMonth;
import org.springframework.stereotype.Component;

/**
 * 급여 월(work_period PAYROLL_MONTH) 단계가 바뀌면 그 귀속월 정기 차수 단계를 같이 맞춘다(급여 설계 3.3 D4 = 1안, #416).
 * 정기 차수 진행·되돌리기도, 근태·급여 마감 화면의 급여 월 되돌리기도 이 한 곳을 거친다. 상여·기타 차수는 건드리지 않는다.
 * 잠금 순서: work_period 행 → pay_run 행.
 */
@Component
public class PayRunPeriodSync implements PeriodAdvanceListener {

    private final PayRunStore store;

    public PayRunPeriodSync(PayRunStore store) {
        this.store = store;
    }

    @Override
    public void beforeAdvance(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId) {
        if (kind == WorkPeriodKind.PAYROLL_MONTH) {
            store.syncRegularStage(enterCd, month, to, actorLoginId);
        }
    }

    @Override
    public void beforeRevert(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId) {
        if (kind == WorkPeriodKind.PAYROLL_MONTH) {
            store.syncRegularStage(enterCd, month, to, actorLoginId);
        }
    }
}
