package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.BonusRuleStore.Row;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여항목 관리 › 상여 지급 규칙(V150, 2026-12-27). 대상 항목은 지급 항목 중 원장 금액(INPUT) 방식만 — 급여 계산이 그 달 원장 입력이
 * 없을 때 규칙 금액(월 임금 × 지급률)을 넣는다. 같은 항목에서 사용 중인 규칙끼리 기간이 겹치고 지급월이 같으면 409.
 */
@Service
public class BonusRuleService {

    static final BigDecimal RATE_MAX = BigDecimal.valueOf(10_000);
    static final int NAME_MAX = 100;
    static final int MEMO_MAX = 200;

    /** payMonths = 1~12. use 가 null 이면 사용. */
    public record SaveRequest(String itemCode, String ruleName, BigDecimal ratePct, List<Integer> payMonths,
            LocalDate effectiveFrom, LocalDate effectiveTo, Boolean use, String memo) {
    }

    private final BonusRuleStore store;
    private final PayItemStore items;

    public BonusRuleService(BonusRuleStore store, PayItemStore items) {
        this.store = store;
        this.items = items;
    }

    @Transactional(readOnly = true)
    public List<Row> list(AuthUser user) {
        return store.list(user.enterCd());
    }

    @Transactional
    public Row create(AuthUser user, SaveRequest req) {
        Row r = validate(user.enterCd(), 0L, req);
        long id = store.insert(user.enterCd(), r, user.loginId());
        return store.find(user.enterCd(), id).orElseThrow();
    }

    @Transactional
    public Row update(AuthUser user, long ruleId, SaveRequest req) {
        store.find(user.enterCd(), ruleId).orElseThrow(() -> PayrollInputException.notFound("상여 규칙을 찾을 수 없어요"));
        Row r = validate(user.enterCd(), ruleId, req);
        store.update(user.enterCd(), r, user.loginId());
        return store.find(user.enterCd(), ruleId).orElseThrow();
    }

    @Transactional
    public void delete(AuthUser user, long ruleId) {
        if (store.delete(user.enterCd(), ruleId) == 0) {
            throw PayrollInputException.notFound("상여 규칙을 찾을 수 없어요");
        }
    }

    private Row validate(String enterCd, long ruleId, SaveRequest req) {
        if (req == null) {
            throw PayrollInputException.badRequest("상여 규칙을 보내 주세요");
        }
        String code = req.itemCode() == null ? "" : req.itemCode().strip();
        List<PayItemStore.Row> versions = items.list(enterCd).stream().filter(v -> v.itemCode().equals(code)).toList();
        if (versions.isEmpty()) {
            throw PayrollInputException.badRequest("급여항목을 골라 주세요");
        }
        String name = req.ruleName() == null ? "" : req.ruleName().strip();
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw PayrollInputException.badRequest("규칙 이름은 1~" + NAME_MAX + "자로 써 주세요");
        }
        BigDecimal rate = req.ratePct();
        if (rate == null || rate.signum() <= 0 || rate.compareTo(RATE_MAX) > 0 || rate.stripTrailingZeros().scale() > 4) {
            throw PayrollInputException.badRequest("지급률은 0보다 크고 10000% 이하, 소수 넷째 자리까지 써 주세요");
        }
        if (req.payMonths() == null || req.payMonths().isEmpty()
                || req.payMonths().stream().anyMatch(m -> m == null || m < 1 || m > 12)) {
            throw PayrollInputException.badRequest("지급월을 1~12월 중에서 하나 이상 골라 주세요");
        }
        List<Integer> months = new ArrayList<>(new TreeSet<>(req.payMonths()));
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
        boolean use = req.use() == null || req.use();
        Row row = new Row(ruleId, code, name, rate, months, req.effectiveFrom(), req.effectiveTo(), use, memo);
        if (versions.stream().filter(v -> appliesInPayMonth(row, v))
                .anyMatch(v -> !PayItemService.PAY.equals(v.itemKind()) || !v.usesLedgerAmount())) {
            throw PayrollInputException.badRequest("상여 규칙은 계산 방식이 '원장 금액'인 지급 항목에만 걸 수 있어요");
        }
        if (use) {
            store.lockItem(enterCd, code);
            for (Row other : store.forItem(enterCd, code)) {
                if (other.ruleId() != ruleId && overlaps(row, other)) {
                    throw PayrollInputException.conflict("같은 항목에 기간·지급월이 겹치는 상여 규칙이 있어요: " + other.ruleName());
                }
            }
        }
        return row;
    }

    private static boolean appliesInPayMonth(Row rule, PayItemStore.Row item) {
        // 규칙은 귀속월 일부만 겹쳐도 적용하고, 항목 버전은 귀속월 말일 기준으로 고른다.
        YearMonth start = YearMonth.from(rule.effectiveFrom().isAfter(item.effectiveFrom())
                ? rule.effectiveFrom() : item.effectiveFrom());
        for (int payMonth : rule.payMonths()) {
            YearMonth month = start.plusMonths(Math.floorMod(payMonth - start.getMonthValue(), 12));
            if ((rule.effectiveTo() == null || !rule.effectiveTo().isBefore(month.atDay(1)))
                    && item.covers(month.atEndOfMonth())) {
                return true;
            }
        }
        return false;
    }

    static boolean overlaps(Row a, Row b) {
        // 지급월은 매년 반복되므로 두 규칙이 모두 시작한 달부터 한 해만 확인한다.
        YearMonth start = YearMonth.from(a.effectiveFrom().isAfter(b.effectiveFrom()) ? a.effectiveFrom() : b.effectiveFrom());
        for (int i = 0; i < 12; i++) {
            YearMonth month = start.plusMonths(i);
            if (a.appliesTo(month) && b.appliesTo(month)) {
                return true;
            }
        }
        return false;
    }
}
