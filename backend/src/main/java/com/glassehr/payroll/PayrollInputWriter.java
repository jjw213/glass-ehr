package com.glassehr.payroll;

import com.glassehr.payroll.PayrollInputStore.Row;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodStore;
import java.time.YearMonth;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여 입력 원장 쓰기 한 곳(#216, docs/common-parts-design.md 3장). 모듈은 {@link #put}만 부른다.
 * <ul>
 *   <li>같은 (법인, 사원, 귀속월, 출처 종류, 출처 ID, 항목)을 다시 넣으면 기존 ACTIVE 행을 취소하고 새 행을 넣는다(재처리 멱등).
 *       값·근거가 같으면 아무것도 바꾸지 않는다. 값이 0이면 기존 행만 취소한다.</li>
 *   <li>귀속 급여 월이 마감(CONFIRMED 이후)됐으면 추가·취소 모두 409(3.2, {@link WorkPeriodGuard#requireOpen}).
 *       마감 뒤 차이는 다음 귀속월에 소급 행(MANUAL, source_ref = 원래 월)으로 넣는다.</li>
 *   <li>급여 월이 CALCULATED 인데 원장이 바뀌면 같은 트랜잭션에서 INPUT 으로 되돌리고 이력에 사유를 남긴다(5.1 계산 무효화).</li>
 * </ul>
 */
@Service
public class PayrollInputWriter {

    static final int REF_MAX = 100;
    static final int REASON_MAX = 500;
    static final String REPLACED = "같은 출처를 다시 넣어 바꿈";
    static final String INVALIDATED = "급여 입력 원장이 바뀌어 계산 결과를 무효화";

    private final PayrollInputStore store;
    private final WorkPeriodGuard periods;
    private final WorkPeriodStore periodStore;
    private final PayItemService payItems;
    private final PayRunStore payRuns;

    public PayrollInputWriter(PayrollInputStore store, WorkPeriodGuard periods, WorkPeriodStore periodStore,
            PayItemService payItems, PayRunStore payRuns) {
        this.store = store;
        this.periods = periods;
        this.periodStore = periodStore;
        this.payItems = payItems;
        this.payRuns = payRuns;
    }

    public enum Outcome { INSERTED, REPLACED, UNCHANGED, CANCELLED, NOTHING }

    public record Result(Outcome outcome, Long inputId) {
    }

    /**
     * 원장에 값을 넣는다. value 는 항목이 금액이면 원 정수, 수량이면 단위(분·일·건) 정수.
     * 음수는 수기(MANUAL) 소급 조정에서만 받는다.
     */
    @Transactional
    public Result put(String enterCd, long empId, YearMonth payMonth, PayrollInputItem item, long value,
            PayrollInputSource source, String sourceRef, String reason, String actor) {
        return write(enterCd, empId, payMonth, item, item.name(), value, 1L, source, sourceRef, reason, actor, false);
    }

    /**
     * 일(DAY) 수량 항목에 분수 일수 num / den 을 넣는다(#426 연차 미사용 일수 — 회계연도 비례분·반일 사용이 분수라서).
     * 기약분수로 줄여 저장해 같은 값의 재처리를 UNCHANGED 로 본다. 일 단위가 아닌 항목이나 분모 0 이하는 400.
     */
    @Transactional
    public Result putDays(String enterCd, long empId, YearMonth payMonth, PayrollInputItem item, long num, long den,
            PayrollInputSource source, String sourceRef, String reason, String actor) {
        if (!"DAY".equals(item.unit())) {
            throw PayrollInputException.badRequest("분수 수량은 일 단위 항목에만 넣을 수 있어요");
        }
        if (den <= 0) {
            throw PayrollInputException.badRequest("일수 분모는 1 이상이어야 해요");
        }
        long g = java.math.BigInteger.valueOf(num).gcd(java.math.BigInteger.valueOf(den)).longValue();
        long n = g == 0 ? 0 : num / g;
        long d = g == 0 ? 1 : den / g;
        return write(enterCd, empId, payMonth, item, item.name(), n, d, source, sourceRef, reason, actor, false);
    }

    /**
     * 급여항목 관리(#297, pay_item)의 금액 항목을 원장에 넣는다(원 정수). 귀속월 말일에 적용되는 사용 중인 버전이 없으면 400.
     * 그 버전을 잠가 같은 코드의 기간 변경·삭제와 줄 세운다(원장 참조 무결성).
     */
    @Transactional
    public Result putPayItem(String enterCd, long empId, YearMonth payMonth, String payItemCode, long amount,
            PayrollInputSource source, String sourceRef, String reason, String actor) {
        payItems.lockForLedger(enterCd, payItemCode, payMonth);
        return write(enterCd, empId, payMonth, null, payItemCode, amount, 1L, source, sourceRef, reason, actor, false);
    }

    /**
     * 승인 후 취소 정산(#298, 설계 3.2): 원래 귀속월이 마감돼 그 줄을 취소할 수 없을 때, 다음 열린 귀속월에
     * 같은 출처 종류로 반대 금액(음수) 줄을 넣는다. amount 는 음수, 근거 필수.
     */
    @Transactional
    public Result settlePayItem(String enterCd, long empId, YearMonth payMonth, String payItemCode, long amount,
            PayrollInputSource source, String sourceRef, String reason, String actor) {
        if (amount >= 0) {
            throw PayrollInputException.badRequest("정산 줄은 반대 금액(음수)이어야 해요");
        }
        if (reason == null || reason.isBlank()) {
            throw PayrollInputException.badRequest("정산 줄은 근거를 적어 주세요");
        }
        // 사용 중지된 항목도 기존 지급분은 되돌릴 수 있어야 하므로 사용 여부는 보지 않는다.
        if (!payItems.lockForSettlement(enterCd, payItemCode, payMonth).usesLedgerAmount()) {
            throw PayrollInputException.badRequest(payMonth + " 정산 대상 급여항목 " + payItemCode
                    + "의 계산 방식은 원장 금액(INPUT)이어야 해요");
        }
        return write(enterCd, empId, payMonth, null, payItemCode, amount, 1L, source, sourceRef, reason, actor, true);
    }

    /** item 이 null 이면 급여항목 금액 행(code). den 은 수량 분모(정수 수량·금액은 1). settlement = 승인 후 취소 정산(음수 허용). */
    private Result write(String enterCd, long empId, YearMonth payMonth, PayrollInputItem item, String code,
            long value, long den, PayrollInputSource source, String sourceRef, String reason, String actor, boolean settlement) {
        String ref = sourceRef == null ? "" : sourceRef.strip();
        if (ref.isEmpty() || ref.length() > REF_MAX) {
            throw PayrollInputException.badRequest("출처 ID는 1~" + REF_MAX + "자여야 해요");
        }
        String why = reason == null || reason.isBlank() ? null : reason.strip();
        if (source.reasonRequired() && why == null) {
            throw PayrollInputException.badRequest("수기·파일 입력은 근거를 적어 주세요");
        }
        if (why != null && why.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("근거는 " + REASON_MAX + "자까지 적을 수 있어요");
        }
        if (value < 0 && source != PayrollInputSource.MANUAL && !settlement) {
            throw PayrollInputException.badRequest("음수 값은 수기 소급 조정에서만 넣을 수 있어요");
        }
        // 마감된 귀속월이면 409. 급여 월 행을 잠가 단계 변경·같은 월 다른 쓰기와 줄 세운다.
        periods.requireOpen(enterCd, WorkPeriodKind.PAYROLL_MONTH, payMonth);
        Optional<Row> existing = store.findActive(enterCd, empId, payMonth, source, ref, code);
        if (existing.isPresent() && existing.get().value() == value && existing.get().quantityDen() == den
                && Objects.equals(existing.get().reason(), why)) {
            return new Result(Outcome.UNCHANGED, existing.get().inputId());
        }
        if (existing.isEmpty() && value == 0) {
            return new Result(Outcome.NOTHING, null);
        }
        existing.ifPresent(r -> store.cancel(enterCd, r.inputId(), actor, REPLACED));
        Result result;
        if (value == 0) {
            result = new Result(Outcome.CANCELLED, existing.get().inputId());
        } else {
            long id = item != null && den != 1L
                    ? store.insert(enterCd, empId, payMonth, item, value, den, source, ref, why, actor)
                    : item != null ? store.insert(enterCd, empId, payMonth, item, value, source, ref, why, actor)
                    : store.insertAmount(enterCd, empId, payMonth, code, value, source, ref, why, actor);
            result = new Result(existing.isPresent() ? Outcome.REPLACED : Outcome.INSERTED, id);
        }
        invalidateCalculation(enterCd, payMonth, actor);
        return result;
    }

    /** 행 하나를 취소한다(사유 필수). 마감된 귀속월이면 409, 다른 법인 행이면 404. */
    @Transactional
    public Row cancel(String enterCd, long inputId, String reason, String actor) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw PayrollInputException.badRequest("취소 사유를 적어 주세요");
        }
        if (why.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("사유는 " + REASON_MAX + "자까지 적을 수 있어요");
        }
        Row row = store.find(enterCd, inputId)
                .orElseThrow(() -> PayrollInputException.notFound("급여 입력 행을 찾을 수 없어요"));
        YearMonth month = YearMonth.parse(row.payMonth().substring(0, 4) + "-" + row.payMonth().substring(4));
        periods.requireOpen(enterCd, WorkPeriodKind.PAYROLL_MONTH, month);
        if (store.cancel(enterCd, inputId, actor, why) == 0) {
            throw PayrollInputException.conflict("이미 취소된 행이에요");
        }
        invalidateCalculation(enterCd, month, actor);
        return store.find(enterCd, inputId).orElseThrow();
    }

    /** 원장 밖의 계산 입력(차수 금액 조정 등)이 바뀌었을 때도 같은 규칙으로 계산을 무효화한다. 호출자의 트랜잭션에서 실행된다. */
    void invalidate(String enterCd, YearMonth month, String actor) {
        invalidateCalculation(enterCd, month, actor);
    }

    /** 설계 5.1: CALCULATED 단계에서 원장이 바뀌면 INPUT 으로 되돌린다(계산 결과는 확정·지급에 쓸 수 없게). */
    private void invalidateCalculation(String enterCd, YearMonth month, String actor) {
        String stage = periodStore.lockStage(enterCd, WorkPeriodKind.PAYROLL_MONTH, month, actor);
        if ("CALCULATED".equals(stage)) {
            periodStore.changeStage(enterCd, WorkPeriodKind.PAYROLL_MONTH, month, "REVERT", stage,
                    WorkPeriodKind.PAYROLL_MONTH.firstStage(), INVALIDATED, actor, null);
            // 정기 차수 단계는 급여 월과 함께 움직인다(설계 3.3 D4, #416).
            payRuns.syncRegularStage(enterCd, month, WorkPeriodKind.PAYROLL_MONTH.firstStage(), actor);
        }
    }
}
