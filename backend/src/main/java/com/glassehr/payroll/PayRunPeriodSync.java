package com.glassehr.payroll;

import com.glassehr.workperiod.PeriodAdvanceListener;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.YearMonth;
import org.springframework.stereotype.Component;

/**
 * 급여 월(work_period PAYROLL_MONTH) 단계가 바뀌면 그 귀속월 정기 차수 단계를 같이 맞춘다(급여 설계 3.3 D4 = 1안, #416).
 * 정기 차수 진행·되돌리기도, 근태·급여 마감 화면의 급여 월 되돌리기도 이 한 곳을 거친다. 상여·기타 차수는 건드리지 않는다.
 * CONFIRMED 로 진행할 때는 먼저 급여대장 확정 전 점검·확정본 저장(#420, {@link PayLedgerService#confirm})을 한다 —
 * 막는 점검이 있으면 409 로 단계가 바뀌지 않는다.
 * 잠금 순서: work_period 행 → pay_run 행.
 */
@Component
public class PayRunPeriodSync implements PeriodAdvanceListener {

    private static final String CONFIRMED = "CONFIRMED";

    private final PayRunStore store;
    private final PayLedgerService ledger;

    public PayRunPeriodSync(PayRunStore store, PayLedgerService ledger) {
        this.store = store;
        this.ledger = ledger;
    }

    @Override
    public void beforeAdvance(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId) {
        if (kind != WorkPeriodKind.PAYROLL_MONTH) {
            return;
        }
        if (CONFIRMED.equals(to)) {
            store.regular(enterCd, month).flatMap(r -> store.lock(enterCd, r.runId()))
                    .ifPresent(run -> {
                        store.checkSettlementOrder(enterCd, month, true);
                        ledger.confirm(enterCd, run, actorLoginId);
                    });
        }
        store.syncRegularStage(enterCd, month, to, actorLoginId);
    }

    @Override
    public void beforeRevert(String enterCd, WorkPeriodKind kind, YearMonth month, String from, String to,
            String actorLoginId, Long actorEmpId) {
        if (kind == WorkPeriodKind.PAYROLL_MONTH) {
            if (CONFIRMED.equals(from)) store.checkSettlementOrder(enterCd, month, false);
            store.syncRegularStage(enterCd, month, to, actorLoginId);
        }
    }
}
