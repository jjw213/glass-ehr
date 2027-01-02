package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayLeaveRateStore.LeaveType;
import com.glassehr.payroll.PayLeaveRateStore.Rule;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여항목 관리 › 휴직 지급률(V172, #571). 휴직 유형 × 지급 항목마다 휴직 기간에 지급할 비율(%)과 적용 기간. 회사 정책이라 법정 수치가
 * 없다(근로기준법 등에 휴직 중 급여 지급률을 정한 조항이 없어 회사 규정을 따른다). 육아휴직 등 법정 휴직은 회사가 추가로 주는 정책 칸으로만
 * 쓴다 — 규칙이 없으면 #494 처리(육아휴직 무급)가 그대로다.
 * <ul>
 *   <li>대상 항목: 월 금액을 일할하는 지급 항목(계산 방식 임금·고정 수당·계산식). 원장·가산수당 항목은 그 달 입력·실적으로 계산해 제외.</li>
 *   <li>같은 (휴직 유형, 항목) 규칙끼리 기간이 겹치면 409.</li>
 *   <li>확정된 급여 월(WorkPeriodGuard)에 닿는 변경은 409: 추가는 시작일, 삭제는 시작일, 수정은 바뀐 내용이 처음 닿는 날로 본다.</li>
 * </ul>
 */
@Service
public class PayLeaveRateService {

    static final BigDecimal RATE_MAX = BigDecimal.valueOf(100);
    static final int MEMO_MAX = 200;
    /** 휴직 일수를 월 금액 기준으로 지급하는 계산 방식(PayCalcEngine.prorated 를 거치는 방식). */
    static final Set<String> METHODS = Set.of("WAGE", "FIXED", "FORMULA");

    public record SaveRequest(String leaveTypeCode, String itemCode, BigDecimal ratePct, LocalDate effectiveFrom,
            LocalDate effectiveTo, String memo) {
    }

    public record Overview(List<Rule> rules, List<LeaveType> leaveTypes) {
    }

    private final PayLeaveRateStore store;
    private final PayItemStore items;
    private final WorkPeriodGuard periods;

    public PayLeaveRateService(PayLeaveRateStore store, PayItemStore items, WorkPeriodGuard periods) {
        this.store = store;
        this.items = items;
        this.periods = periods;
    }

    @Transactional(readOnly = true)
    public Overview list(AuthUser user) {
        return new Overview(store.list(user.enterCd()), store.leaveTypes(user.enterCd()));
    }

    @Transactional
    public Rule create(AuthUser user, SaveRequest req) {
        String enterCd = user.enterCd();
        store.lock(enterCd);
        Rule r = validate(enterCd, 0L, req);
        guardLocked(enterCd, r.effectiveFrom());
        long id = store.insert(enterCd, r, user.loginId());
        return store.find(enterCd, id).orElseThrow();
    }

    @Transactional
    public Rule update(AuthUser user, long ruleId, SaveRequest req) {
        String enterCd = user.enterCd();
        store.lock(enterCd);
        Rule old = store.find(enterCd, ruleId).orElseThrow(PayLeaveRateService::notFound);
        Rule r = validate(enterCd, ruleId, req);
        firstChangedDay(old, r).ifPresent(d -> guardLocked(enterCd, d));
        store.update(enterCd, r, user.loginId());
        return store.find(enterCd, ruleId).orElseThrow();
    }

    @Transactional
    public void delete(AuthUser user, long ruleId) {
        String enterCd = user.enterCd();
        store.lock(enterCd);
        Rule old = store.find(enterCd, ruleId).orElseThrow(PayLeaveRateService::notFound);
        guardLocked(enterCd, old.effectiveFrom());
        store.delete(enterCd, ruleId);
    }

    /** 수정이 급여 계산에 처음 닿는 날. 메모만 바꾸면 없음, 종료일만 바꾸면 두 종료일 중 앞선 날의 다음 날. */
    static Optional<LocalDate> firstChangedDay(Rule old, Rule now) {
        boolean core = !old.leaveTypeCode().equals(now.leaveTypeCode()) || !old.itemCode().equals(now.itemCode())
                || old.ratePct().compareTo(now.ratePct()) != 0 || !old.effectiveFrom().equals(now.effectiveFrom());
        if (core) {
            return Optional.of(old.effectiveFrom().isBefore(now.effectiveFrom()) ? old.effectiveFrom() : now.effectiveFrom());
        }
        if (Objects.equals(old.effectiveTo(), now.effectiveTo())) return Optional.empty();
        LocalDate a = old.effectiveTo();
        LocalDate b = now.effectiveTo();
        LocalDate earlier = a == null ? b : b == null ? a : a.isBefore(b) ? a : b;
        return Optional.of(earlier.plusDays(1));
    }

    private void guardLocked(String enterCd, LocalDate day) {
        if (periods == null) return;
        YearMonth month = YearMonth.from(day);
        periods.latestLocked(enterCd, WorkPeriodKind.PAYROLL_MONTH).filter(last -> !month.isAfter(last))
                .ifPresent(last -> {
                    throw PayrollInputException.conflict("이미 확정된 급여 월(" + last + "까지)에 닿는 휴직 지급률은 바꿀 수 없어요");
                });
    }

    private Rule validate(String enterCd, long ruleId, SaveRequest req) {
        if (req == null) {
            throw PayrollInputException.badRequest("휴직 지급률을 보내 주세요");
        }
        String type = req.leaveTypeCode() == null ? "" : req.leaveTypeCode().strip();
        if (store.leaveTypes(enterCd).stream().noneMatch(t -> t.code().equals(type))) {
            throw PayrollInputException.badRequest("휴직 유형은 공통코드 휴직 유형(LEAVE_OF_ABSENCE_TYPE)에 있는 코드만 고를 수 있어요");
        }
        String code = req.itemCode() == null ? "" : req.itemCode().strip();
        List<PayItemStore.Row> versions = items.list(enterCd).stream().filter(v -> v.itemCode().equals(code)).toList();
        if (versions.isEmpty()) {
            throw PayrollInputException.badRequest("급여항목을 골라 주세요");
        }
        BigDecimal rate = req.ratePct();
        if (rate == null || rate.signum() < 0 || rate.compareTo(RATE_MAX) > 0 || rate.stripTrailingZeros().scale() > 2) {
            throw PayrollInputException.badRequest("지급률은 0~100%, 소수 둘째 자리까지 써 주세요");
        }
        if (req.effectiveFrom() == null) {
            throw PayrollInputException.badRequest("적용 시작일을 넣어 주세요");
        }
        if (req.effectiveTo() != null && req.effectiveTo().isBefore(req.effectiveFrom())) {
            throw PayrollInputException.badRequest("적용 종료일은 시작일보다 앞일 수 없어요");
        }
        String memo = req.memo() == null || req.memo().isBlank() ? null : req.memo().strip();
        if (memo != null && memo.length() > MEMO_MAX) {
            throw PayrollInputException.badRequest("메모는 " + MEMO_MAX + "자까지 쓸 수 있어요");
        }
        Rule row = new Rule(ruleId, type, type, code, rate, req.effectiveFrom(), req.effectiveTo(), memo);
        List<PayItemStore.Row> inPeriod = versions.stream()
                .filter(v -> row.overlaps(v.effectiveFrom(), v.effectiveTo())).toList();
        if (inPeriod.isEmpty() || inPeriod.stream()
                .anyMatch(v -> !PayItemService.PAY.equals(v.itemKind()) || !METHODS.contains(v.calcMethod()))) {
            throw PayrollInputException.badRequest("휴직 지급률은 계산 방식이 임금·고정 수당·계산식인 지급 항목에만 걸 수 있어요");
        }
        for (Rule other : store.forPair(enterCd, type, code)) {
            if (other.ruleId() != ruleId && other.overlaps(row.effectiveFrom(), row.effectiveTo())) {
                throw PayrollInputException.conflict("같은 휴직 유형·항목에 기간이 겹치는 지급률이 있어요 ("
                        + other.effectiveFrom() + "부터)");
            }
        }
        return row;
    }

    private static PayrollInputException notFound() {
        return PayrollInputException.notFound("휴직 지급률을 찾을 수 없어요");
    }
}
