package com.glassehr.payroll;

import com.glassehr.formula.Formula;
import com.glassehr.formula.FormulaException;
import com.glassehr.formula.FormulaItemOrder;
import com.glassehr.formula.FormulaResult;
import com.glassehr.formula.FormulaVariable;
import com.glassehr.formula.FormulaVariableProvider;
import com.glassehr.formula.FormulaVariables;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 급여 계산 1단계: 지급 항목(#417, 급여 설계 4.1의 1~5). 사원 한 명·차수 하나의 입력(원장·사원 급여 정보에서 읽은 값)만 받아
 * 항목별 금액·계산 근거·과세/비과세를 낸다. DB·Spring 을 모르는 순수 계산이라 법령 fixture 테스트가 그대로 부른다.
 *
 * <ul>
 *   <li>값의 출처가 없으면(원장 행 없음·식 변수 없음·기준시간 없음) 그 항목은 결과에 넣지 않고 경고를 남긴다 — 0 으로 조용히
 *       계산하지 않는다(이슈 #417, 설계 2.2).</li>
 *   <li>중간 계산은 BigDecimal, 원 단위 처리는 항목마다 마지막에 한 번만 한다(설계 4.2).</li>
 * </ul>
 */
final class PayCalcEngine {

    /** 시급 환산 등 중간 나눗셈 자릿수. 원 단위 처리 전 누적 오차를 없앨 만큼 크게 둔다(설계 4.2: 중간 반올림 금지). */
    private static final int SCALE = 12;
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal SIXTY = BigDecimal.valueOf(60);

    private PayCalcEngine() {
    }

    /** 항목 계산 방식(pay_item.calc_method). */
    enum CalcMethod {
        /** 사원 임금 이력(pay_emp_wage)의 월 금액. */
        WAGE,
        /** 사원 고정 수당(pay_emp_fixed_item) 금액. 사원에게 없으면 항목을 만들지 않는다(대상 아님). */
        FIXED,
        /** 그 달 원장 금액 행(putPayItem) 합계. */
        INPUT,
        /** 계산식(공통 2장). */
        FORMULA,
        /** 원장 분(연장·야간·휴일·보상휴가 소멸) × 통상시급 × 가산(근로기준법 제56조). */
        PREMIUM
    }

    /** 가산수당 종류: 원장 항목({@link PayrollInputItem})과 1:1. */
    enum Premium {
        /** 근로기준법 제56조 제1항: 연장근로 = 통상임금 100% + 가산율(OVERTIME_PREMIUM_RATE). */
        OVERTIME(PayrollInputItem.OVERTIME_MIN, true),
        /** 근로기준법 제56조 제3항: 야간근로 = 가산율만(NIGHT_PREMIUM_RATE). 시간 자체 임금은 소정·연장·휴일 쪽에서 준다. */
        NIGHT(PayrollInputItem.NIGHT_MIN, false),
        /** 근로기준법 제56조 제2항 제1호: 휴일근로 기준시간 이내 = 100% + HOLIDAY_PREMIUM_RATE. */
        HOLIDAY(PayrollInputItem.HOLIDAY_MIN, true),
        /** 근로기준법 제56조 제2항 제2호: 휴일근로 기준시간 초과 = 100% + HOLIDAY_EXCESS_PREMIUM_RATE. */
        HOLIDAY_EXCESS(PayrollInputItem.HOLIDAY_EXCESS_MIN, true),
        /**
         * 근로기준법 제57조: 보상휴가 기한 경과 미사용분. 원장 분에 이미 제56조 가산이 반영돼 있어(설계 4.1 3단계,
         * CompLeaveCalculator) 가산을 다시 곱하지 않는다 = 100%.
         */
        COMP_LEAVE_EXPIRED(PayrollInputItem.COMP_LEAVE_EXPIRED_MIN, true),
        /**
         * 연차 미사용 수당(#426): 원장 일수 × 1일 임금. 근로기준법 제60조 제5항(통상임금 또는 평균임금, 법인 설정
         * PAY_ANNUAL_LEAVE_DAILY_WAGE). 가산 없음 = 100%. 가산율(legal_rate)이 없어도 계산한다.
         */
        ANNUAL_LEAVE_UNUSED(PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY, true);

        final PayrollInputItem input;
        final boolean includesBase;

        Premium(PayrollInputItem input, boolean includesBase) {
            this.input = input;
            this.includesBase = includesBase;
        }
    }

    /** 지급 항목 하나(그 귀속월에 적용되는 pay_item 버전). */
    record Item(String code, String name, CalcMethod method, String formula, Premium premium,
                boolean ordinaryWage, String taxType, String nontaxKind, boolean prorate, boolean payDuringLeave) {
        Item(String code, String name, CalcMethod method, String formula, Premium premium,
                boolean ordinaryWage, String taxType, String nontaxKind, boolean prorate) {
            this(code, name, method, formula, premium, ordinaryWage, taxType, nontaxKind, prorate, false);
        }
    }

    /**
     * 가산율(legal_rate, 퍼센트). premiumApplies 가 false 면(legal_scope OVERTIME_PREMIUM 미적용 규모) 가산율을 0 으로 본다
     * — 근로기준법 제11조·시행령 제7조 별표 1.
     */
    record Rates(BigDecimal overtimePct, BigDecimal nightPct, BigDecimal holidayPct, BigDecimal holidayExcessPct,
                 boolean premiumApplies) {

        BigDecimal pct(Premium p) {
            if (!premiumApplies) {
                return BigDecimal.ZERO;
            }
            return switch (p) {
                case OVERTIME -> overtimePct;
                case NIGHT -> nightPct;
                case HOLIDAY -> holidayPct;
                case HOLIDAY_EXCESS -> holidayExcessPct;
                case COMP_LEAVE_EXPIRED, ANNUAL_LEAVE_UNUSED -> BigDecimal.ZERO;
            };
        }
    }

    /** 원장 행 하나. 금액 행은 amount, 수량 행은 quantity / quantityDen(분·건은 분모 1, 연차 일수는 분수 — V141). */
    record Ledger(long inputId, Long amount, Long quantity, long quantityDen, boolean carryRequest, boolean retro) {
        Ledger(long inputId, Long amount, Long quantity, long quantityDen) {
            this(inputId, amount, quantity, quantityDen, false, false);
        }

        Ledger(long inputId, Long amount, Long quantity) {
            this(inputId, amount, quantity, 1L);
        }
    }

    /** 연차 미사용 수당 1일 임금 방식(법인 설정 PAY_ANNUAL_LEAVE_DAILY_WAGE: 1 = 통상임금, 2 = 평균임금). */
    enum DailyWage { ORDINARY, AVERAGE }

    /**
     * 평균임금 1일분(AverageWageService, 근로기준법 제2조 제1항 제6호) — 제2조 제2항 통상임금 비교 전 값. problem 이 있으면
     * 계산하지 못한 것(확인 필요)이라 연차 미사용 수당을 보류한다.
     */
    record AverageDaily(BigDecimal daily, String basis, String problem) {
    }

    /** 일할 비율 = 지급 일수 ÷ 기준 일수(방식은 법인 설정, 설계 4.3). paidDays == baseDays 면 일할하지 않는다. */
    record Proration(int paidDays, int baseDays, String basis, int unpaidDays, int unknownDays,
                     List<LeaveRate> leaveRates) {

        Proration(int paidDays, int baseDays, String basis, int unpaidDays, int unknownDays) {
            this(paidDays, baseDays, basis, unpaidDays, unknownDays, List.of());
        }

        Proration withLeaveRates(List<LeaveRate> rates) {
            return new Proration(paidDays, baseDays, basis, unpaidDays, unknownDays, List.copyOf(rates));
        }

        List<LeaveRate> ratesFor(String itemCode) {
            return leaveRates.stream().filter(r -> r.itemCode().equals(itemCode)).toList();
        }

        // 입퇴사와 휴직을 독립적으로 적용한다. 계산식도 같은 비율을 한 번만 적용한다.
        Proration forItem(Item item) {
            if (item.prorate() && !item.payDuringLeave()) return this;
            if (item.prorate()) {
                return new Proration(paidDays + unpaidDays + unknownDays, baseDays, basis, 0, 0);
            }
            if (item.payDuringLeave() || unpaidDays == 0) return full(baseDays);
            return new Proration(baseDays - unpaidDays, baseDays, "달력 일수", unpaidDays, 0);
        }

        static Proration full(int days) {
            return new Proration(days, days, "", 0, 0);
        }

        /**
         * 달력 일수 방식(설계 4.3 ①): 그 달 달력 일수 중 재직 일수(입사일·퇴사일 포함)에서 무급 휴직 일수를 뺀 날.
         * 퇴사일은 재직 마지막 날로 본다(pay_run_target.retire_date 와 같은 뜻).
         */
        static Proration calendarDays(java.time.YearMonth month, java.time.LocalDate hire, java.time.LocalDate retire,
                                      int unpaidLeaveDays) {
            return calendarDays(month, hire, retire, unpaidLeaveDays, 0);
        }

        static Proration calendarDays(java.time.YearMonth month, java.time.LocalDate hire, java.time.LocalDate retire,
                                      int unpaidLeaveDays, int unknownDays) {
            java.time.LocalDate first = month.atDay(1);
            java.time.LocalDate last = month.atEndOfMonth();
            java.time.LocalDate from = hire != null && hire.isAfter(first) ? hire : first;
            java.time.LocalDate to = retire != null && retire.isBefore(last) ? retire : last;
            int employed = from.isAfter(to) ? 0 : (int) java.time.temporal.ChronoUnit.DAYS.between(from, to) + 1;
            int unpaid = Math.min(employed, Math.max(0, unpaidLeaveDays));
            int paid = employed - unpaid - unknownDays;
            StringBuilder basis = new StringBuilder("달력 일수");
            if (!from.equals(first)) {
                basis.append(", 입사 ").append(from);
            }
            if (!to.equals(last)) {
                basis.append(", 퇴사 ").append(to);
            }

            return new Proration(paid, month.lengthOfMonth(), basis.toString(), unpaid, unknownDays);
        }

        String description() {
            return basis + (unpaidDays == 0 ? "" : ", 무급 휴직 " + unpaidDays + "일")
                    + (unknownDays == 0 ? "" : ", 유급 여부 미확인 " + unknownDays + "일");
        }

        boolean partial() {
            return paidDays != baseDays;
        }
    }

    /**
     * 휴직 종류별 지급률(#571, 법인 설정 pay_leave_rate — 법정 수치가 아닌 회사 정책). 그 달 leaveTypeCode 휴직 일수 중 이 규칙이
     * 적용되는 days 일은 itemCode 항목을 월 금액 × ratePct% 로 지급한다. unpaid = #494 에서 무급(육아휴직)으로 본 날.
     */
    record LeaveRate(String itemCode, String leaveTypeCode, String leaveTypeName, BigDecimal ratePct, int days,
                     boolean unpaid) {

        /** #494 처리(Proration.forItem)에서 이 날들이 이미 전액 지급 일수에 들어 있었는지. */
        boolean countedAsPaid(Item item) {
            return item.payDuringLeave() || (!item.prorate() && !unpaid);
        }
    }

    /** 비과세 한도(종류별). limitWon == null 이고 missing 이 아니면 한도 없음. used = 같은 한도 기간에 이미 쓴 비과세 금액. */
    record NontaxLimit(Long limitWon, boolean missing, long used) {
    }

    /** 사원 한 명의 계산 입력. monthlyWage 는 WAGE 항목 금액(없으면 null), monthlyStdMinutes 는 통상임금 산정 월 기준시간(분). */
    /**
     * dailyStdMinutes 는 1일 소정근로시간(분, 일급 통상임금용), dailyWage 는 연차 미사용 수당 1일 임금 방식(없으면 null =
     * 설정 없음), averageDaily 는 평균임금 방식일 때 서비스가 구한 평균임금 1일분.
     */
    record EmpInput(long empId, Long monthlyWage, String wageBasis, Map<String, Long> fixedAmounts,
                    Map<String, List<Ledger>> ledger, Proration proration, Long monthlyStdMinutes,
                    Long dailyStdMinutes, DailyWage dailyWage, AverageDaily averageDaily) {

        EmpInput(long empId, Long monthlyWage, String wageBasis, Map<String, Long> fixedAmounts,
                 Map<String, List<Ledger>> ledger, Proration proration, Long monthlyStdMinutes) {
            this(empId, monthlyWage, wageBasis, fixedAmounts, ledger, proration, monthlyStdMinutes, null, null, null);
        }
    }

    record Line(String code, String name, long amount, Long quantity, String basis, List<Long> inputIds,
                long taxable, long nontax) {
    }

    record Warning(String itemCode, String code, String message) {

        /** 경고가 아닌 확인 사항(경고 수에 넣지 않고 화면에 따로 보인다). */
        boolean note() {
            return isNote(code);
        }
    }

    /**
     * 확인 사항 코드(2026-12-27 사용자 요청: 입력 없음은 경고로 띄우지 않고 나중에 따로 확인). INPUT_EMPTY = 그 달 원장 입력이 없어
     * 0으로 본 항목. 근태 마감은 0분인 시간을 원장에 넣지 않으므로(PayrollInputWriter: 0 이면 행 없음) 입력 없음이 곧 0인 경우가 많다.
     * 근태 월이 마감되지 않은 정기 차수는 점검(ATTENDANCE_OPEN)이 막는다. STABILITY_TIER_MISSING(2026-12-28) = 고용안정·직업능력개발
     * 보험료 구간 미설정으로 고용보험 회사 부담에서 그 부분만 뺐다는 안내(사원 지급액과 무관).
     */
    static final Set<String> NOTE_CODES = Set.of("ITEM_EXCLUDED", "INPUT_EMPTY", "STABILITY_TIER_MISSING", "RATE_OVERRIDE_USED", "UNPAID_LEAVE_MONTH",
            "ITEM_ADJUSTED");

    static boolean isNote(String code) {
        return NOTE_CODES.contains(code);
    }

    /**
     * 상여 지급 규칙(V150, 2026-12-27): 그 달 원장 입력이 없는 원장 금액(INPUT) 항목에 월 임금(WAGE 금액) × 지급률을 넣는다.
     * 원장 입력(수기·업로드)이 있으면 규칙보다 입력이 먼저다.
     */
    record Bonus(String ruleName, BigDecimal ratePct) {
    }

    record Result(long empId, List<Line> lines, List<Warning> warnings, long gross, long taxable, long nontax) {
    }

    static Result calculate(List<Item> items, EmpInput emp, Rates rates, Map<String, NontaxLimit> limits) {
        return calculate(items, emp, rates, limits, false);
    }

    static Result calculate(List<Item> items, EmpInput emp, Rates rates, Map<String, NontaxLimit> limits,
            boolean carry) {
        return calculate(items, emp, rates, limits, carry, Map.of());
    }

    static Result calculate(List<Item> items, EmpInput emp, Rates rates, Map<String, NontaxLimit> limits,
            boolean carry, Map<String, Bonus> bonuses) {
        return calculate(items, emp, rates, limits, carry, bonuses, Map.of());
    }

    static Result calculate(List<Item> items, EmpInput emp, Rates rates, Map<String, NontaxLimit> limits,
            boolean carry, Map<String, Bonus> bonuses, Map<String, PayItemRules.Decision> decisions) {
        return new Run(items, emp, rates, limits, bonuses, decisions).run(carry);
    }

    static boolean excluded(Map<String, PayItemRules.Decision> decisions, String code) {
        var decision = decisions.get(code);
        return decision != null && decision.excluded();
    }

    static void warnExcluded(String code, Formula formula, Map<String, PayItemRules.Decision> decisions,
                             List<Warning> warnings) {
        for (String variable : formula.variables()) {
            String ref;
            if (variable.startsWith(FormulaVariable.INPUT_PREFIX)) ref = variable.substring(FormulaVariable.INPUT_PREFIX.length());
            else if (variable.startsWith(FormulaVariable.ITEM_PREFIX)) ref = variable.substring(FormulaVariable.ITEM_PREFIX.length());
            else continue;
            if (excluded(decisions, ref)) {
                warnings.add(new Warning(code, "EXCLUDED_REFERENCE", "제외된 항목 " + variable + "을 0으로 계산했어요"));
            }
        }
    }

    private static final class Run {
        private final List<Item> items;
        private final EmpInput emp;
        private final Rates rates;
        private final Map<String, NontaxLimit> limits;
        private final Map<String, BigDecimal> fullAmount = new HashMap<>();
        private final Map<String, Line> lines = new LinkedHashMap<>();
        private final List<Warning> warnings = new ArrayList<>();
        private final Set<String> failed = new HashSet<>();
        /** 입력이 없어 0으로 본 항목(라인 없이 ITEM_ 참조는 0). */
        private final Set<String> zeroed = new HashSet<>();
        private final Map<String, Bonus> bonuses;
        private BigDecimal ordinaryMonthly;
        private BigDecimal ordinaryHourly;

        private final Map<String, PayItemRules.Decision> decisions;

        Run(List<Item> items, EmpInput emp, Rates rates, Map<String, NontaxLimit> limits, Map<String, Bonus> bonuses,
                Map<String, PayItemRules.Decision> decisions) {
            this.decisions = decisions;
            this.items = items;
            this.emp = emp;
            this.rates = rates;
            this.limits = limits;
            this.bonuses = bonuses == null ? Map.of() : bonuses;
        }

        Result run(boolean carry) {
            Map<String, Formula> compiled = new LinkedHashMap<>();
            Map<String, Item> byCode = new LinkedHashMap<>();
            for (Item it : items) {
                byCode.put(it.code(), it);
                if (it.method() == CalcMethod.FORMULA && !decisions.containsKey(it.code())) {
                    try {
                        compiled.put(it.code(), Formula.compile(it.formula(), FormulaVariable.Unit.WON));
                    } catch (FormulaException e) {
                        fail(it, "FORMULA_INVALID", "계산식 오류: " + e.getMessage());
                    }
                } else {
                    // 식이 아닌 항목도 ITEM_ 참조 대상이라 순서 계산에 넣는다(참조 없음 = 먼저 계산).
                    compiled.put(it.code(), Formula.compile("0", FormulaVariable.Unit.WON));
                }
            }
            List<String> order;
            try {
                order = FormulaItemOrder.order(compiled);
            } catch (FormulaException e) {
                warnings.add(new Warning(null, "ORDER_INVALID", "항목 계산 순서를 정할 수 없어요: " + e.getMessage()));
                return result();
            }
            Set<String> needsOrdinary = needsOrdinary(order, byCode, compiled);
            // 1차: 통상임금이 필요 없는 항목(고정 급여·수당, 근태를 읽지 않는 식)
            for (String code : order) {
                Item it = byCode.get(code);
                if (it != null && !failed.contains(code) && !needsOrdinary.contains(code)) {
                    compute(it, compiled.get(code));
                }
            }
            List<String> ordinaryFailed = computeOrdinary(byCode, needsOrdinary);
            // 2차: 통상임금을 쓰는 항목(가산수당 등)
            for (String code : order) {
                Item it = byCode.get(code);
                if (it != null && !failed.contains(code) && needsOrdinary.contains(code)) {
                    if (!ordinaryFailed.isEmpty()) {
                        // 통상임금 구성 항목이 빠진 합계로 통상시급을 내면 과소 지급이 정상 결과로 남는다 → 계산 보류
                        fail(it, "SOURCE_MISSING", "이 항목 값의 출처가 없어요: 통상임금 포함 항목 "
                                + String.join(", ", ordinaryFailed) + " 을(를) 계산하지 못해 통상임금을 낼 수 없어요");
                        continue;
                    }
                    compute(it, compiled.get(code));
                }
            }
            if (carry) {
                // 통상임금 산정에 쓴 월급·고정수당 등은 과거 퇴직자에게 다시 지급하지 않는다.
                lines.keySet().removeIf(code -> byCode.get(code).premium() != Premium.ANNUAL_LEAVE_UNUSED);
                warnings.removeIf(w -> w.itemCode() != null && byCode.containsKey(w.itemCode())
                        && byCode.get(w.itemCode()).premium() != Premium.ANNUAL_LEAVE_UNUSED);
                // 같은 항목의 수기 입력은 제외하고 양식 승인 지급과 취소 정산을 복원한다.
                for (Item it : items) {
                    if (it.method() == CalcMethod.INPUT && !decisions.containsKey(it.code())) {
                        List<Ledger> settlements = rows(it.code()).stream().filter(Ledger::carryRequest).toList();
                        if (!settlements.isEmpty()) {
                            inputAmount(it, settlements);
                        }
                    }
                }
            }
            splitNontax(byCode);
            return result();
        }

        private Set<String> needsOrdinary(List<String> order, Map<String, Item> byCode, Map<String, Formula> compiled) {
            Set<String> needs = new HashSet<>();
            for (String code : order) {
                Item it = byCode.get(code);
                if (it == null) {
                    continue;
                }
                boolean need = it.method() == CalcMethod.PREMIUM;
                if (it.method() == CalcMethod.FORMULA && compiled.containsKey(code) && !failed.contains(code)) {
                    Formula f = compiled.get(code);
                    need = f.variables().contains(FormulaVariable.ORDINARY_MONTHLY_WAGE.name())
                            || f.variables().contains(FormulaVariable.ORDINARY_HOURLY_WAGE.name())
                            || f.itemRefs().stream().anyMatch(needs::contains);
                }
                if (need) {
                    needs.add(code);
                    if (it.ordinaryWage()) {
                        fail(it, "ORDINARY_CYCLE", "통상임금 항목이 통상임금으로 계산돼요. 통상임금 포함을 끄거나 식을 고쳐 주세요");
                    }
                }
            }
            return needs;
        }

        /**
         * 통상임금(월) = 통상임금 포함 항목의 일할 전 월 금액 합계, 통상시급 = 월 통상임금 ÷ 월 기준시간.
         * 근로기준법 시행령 제6조(통상임금). 월 기준시간은 법인 설정에서 받는다(이슈 #417).
         * 통상임금 포함 항목 중 계산에 실패한 항목이 있으면 그 코드 목록을 돌려주고 통상임금을 확정하지 않는다
         * (빠진 합계로 가산수당을 내면 과소 지급이 정상 결과로 저장된다).
         */
        private List<String> computeOrdinary(Map<String, Item> byCode, Set<String> needsOrdinary) {
            if (needsOrdinary.isEmpty()) {
                return List.of();
            }
            List<String> missing = new ArrayList<>();
            BigDecimal sum = BigDecimal.ZERO;
            for (Item it : byCode.values()) {
                if (!it.ordinaryWage()) {
                    continue;
                }
                if (failed.contains(it.code())) {
                    missing.add(it.code());
                } else if (fullAmount.containsKey(it.code())) {
                    sum = sum.add(fullAmount.get(it.code()));
                }
            }
            if (!missing.isEmpty()) {
                return missing;
            }
            ordinaryMonthly = sum;
            if (emp.monthlyStdMinutes() != null && emp.monthlyStdMinutes() > 0) {
                ordinaryHourly = sum.multiply(SIXTY).divide(BigDecimal.valueOf(emp.monthlyStdMinutes()), SCALE,
                        RoundingMode.HALF_UP);
            }
            return List.of();
        }

        private void inputAmount(Item it, List<Ledger> rows) {
            long sum = 0;
            long current = 0;
            for (Ledger r : rows) {
                long amount = r.amount() == null ? 0 : r.amount();
                sum += amount;
                if (!r.retro()) current += amount;
            }
            // 근로기준법 시행령 제6조: 지급월 통상임금과 이를 참조하는 식에는 당월분만 넣는다.
            fullAmount.put(it.code(), BigDecimal.valueOf(current));
            // 원장 금액은 이미 원 단위로 입력된 값이라 일할하지 않는다(입력한 사람이 그 달 금액으로 넣음).
            put(it, BigDecimal.valueOf(sum), null, "원장 " + rows.size() + "건 합계", ids(rows), RoundingMode.UNNECESSARY);
        }

        private void compute(Item it, Formula formula) {
            var decision = decisions.get(it.code());
            if (decision != null) {
                if (decision.excluded()) {
                    zeroed.add(it.code());
                    warnings.add(new Warning(it.code(), "ITEM_EXCLUDED", it.name() + " · " + decision.basis()));
                } else {
                    put(it, BigDecimal.valueOf(decision.amount()), null, decision.basis(), List.of(), RoundingMode.UNNECESSARY);
                }
                return;
            }
            switch (it.method()) {
                case WAGE -> {
                    if (emp.monthlyWage() == null) {
                        fail(it, "SOURCE_MISSING", "이 항목 값의 출처가 없어요: 귀속월에 적용되는 임금 이력이 없어요");
                        return;
                    }
                    prorated(it, BigDecimal.valueOf(emp.monthlyWage()), null, emp.wageBasis(), List.of());
                }
                case FIXED -> {
                    Long amount = emp.fixedAmounts().get(it.code());
                    if (amount != null) {
                        prorated(it, BigDecimal.valueOf(amount), null, "사원 고정 수당", List.of());
                    }
                }
                case INPUT -> {
                    List<Ledger> rows = rows(it.code());
                    if (!rows.isEmpty()) {
                        inputAmount(it, rows);
                    } else if (bonuses.containsKey(it.code())) {
                        bonus(it, bonuses.get(it.code()));
                    } else {
                        empty(it, "그 달 입력이 없어 0원으로 봤어요");
                    }
                }
                case FORMULA -> formula(it, formula);
                case PREMIUM -> premium(it);
            }
        }

        private void premium(Item it) {
            Premium p = it.premium();
            if (p == Premium.ANNUAL_LEAVE_UNUSED) {
                annualLeave(it);
                return;
            }
            if (rows(p.input.name()).isEmpty()) {
                empty(it, "그 달 " + p.input.label() + " 입력이 없어 0으로 봤어요");
                return;
            }
            if (rates == null) {
                // 값을 지어내지 않는다: 가산율(legal_rate)·상시근로자 수(법인 설정)가 없으면 0 대신 이 항목만 보류한다.
                fail(it, "RATE_MISSING", "가산수당 기준(법령 가산율 또는 회사 설정의 상시근로자 수)이 없어 이 항목을 계산하지 않았어요");
                return;
            }
            List<Ledger> rows = rows(p.input.name());
            if (ordinaryHourly == null) {
                fail(it, "STD_HOURS_MISSING", "통상임금 산정 월 기준시간이 없어 통상시급을 낼 수 없어요");
                return;
            }
            long minutes = 0;
            for (Ledger r : rows) {
                minutes += r.quantity() == null ? 0 : r.quantity();
            }
            BigDecimal pct = (p.includesBase ? HUNDRED : BigDecimal.ZERO).add(rates.pct(p));
            // 분 ÷ 60 × 통상시급(= 월 통상임금 × 60 ÷ 월 기준분, 시행령 제6조 제2항 제4호) × (100% + 가산율)
            // = 월 통상임금 × 분 × 배율 ÷ (월 기준분 × 100). 시급을 먼저 나누면 순환소수 오차가 남으므로 곱셈을 모두 마친 뒤
            // 나눗셈 한 번으로 계산한다(설계 4.2, legal-fixtures payroll-overtime-premium.csv fractional_hourly).
            BigDecimal raw = ordinaryMonthly.multiply(BigDecimal.valueOf(minutes)).multiply(pct)
                    .divide(BigDecimal.valueOf(emp.monthlyStdMinutes()).multiply(HUNDRED), SCALE, RoundingMode.HALF_UP);
            String basis = minutes + "분 ÷ 60 × 통상시급 " + plain(ordinaryHourly.setScale(2, RoundingMode.HALF_UP))
                    + "원(월 통상임금 " + plain(ordinaryMonthly) + "원 ÷ " + plain(BigDecimal.valueOf(emp.monthlyStdMinutes())
                    .divide(SIXTY, 2, RoundingMode.HALF_UP)) + "시간) × " + plain(pct) + "%";
            // 원 미만 올림: 제56조는 가산한 금액 "이상"을 지급하라고 정하므로 원 미만을 버려 법정 금액보다 적게 주지 않는다.
            put(it, raw, minutes, basis, ids(rows), RoundingMode.CEILING);
        }

        /**
         * 연차 미사용 수당(#426) = 원장 일수 × 1일 임금. 근로기준법 제60조 제5항: 통상임금 또는 평균임금(법인 설정).
         * <ul>
         *   <li>통상임금: 1일 통상임금 = 통상시급 × 1일 소정근로시간(시행령 제6조 제2항 제2호·제4호)
         *       = 월 통상임금 × 1일 기준분 ÷ 월 기준분.</li>
         *   <li>평균임금: 평균임금 1일분(제2조 제1항 제6호). 제2조 제2항: 통상임금보다 적으면 통상임금을 평균임금으로 한다 —
         *       그래서 이 방식도 1일 통상임금이 있어야 한다.</li>
         * </ul>
         * 일수는 분수(회계연도 비례분·반일)라 행마다 분모를 맞춰 정확히 더하고, 곱셈을 모두 마친 뒤 나눗셈 한 번(설계 4.2).
         * 원 미만 올림: 제60조 제5항의 임금보다 적게 주지 않도록(가산수당과 같은 처리).
         */
        private void annualLeave(Item it) {
            List<Ledger> rows = rows(it.premium().input.name());
            if (rows.isEmpty()) {
                empty(it, "그 달 연차 미사용 일수 입력이 없어 0으로 봤어요");
                return;
            }
            if (emp.dailyWage() == null) {
                fail(it, "SETTING_MISSING", "연차 미사용 수당 1일 임금(통상임금/평균임금) 법인 설정이 없어 계산하지 않았어요");
                return;
            }
            if (ordinaryMonthly == null || emp.monthlyStdMinutes() == null || emp.monthlyStdMinutes() <= 0
                    || emp.dailyStdMinutes() == null || emp.dailyStdMinutes() <= 0) {
                fail(it, "STD_HOURS_MISSING", "통상임금 산정 월 기준시간 또는 1일 소정근로시간 설정이 없어 1일 통상임금을 낼 수 없어요");
                return;
            }
            // 일수 합계 = num / den (분모의 최소공배수로 맞춘 정확한 분수)
            java.math.BigInteger den = java.math.BigInteger.ONE;
            for (Ledger r : rows) {
                java.math.BigInteger d = java.math.BigInteger.valueOf(Math.max(1L, r.quantityDen()));
                den = den.divide(den.gcd(d)).multiply(d);
            }
            java.math.BigInteger num = java.math.BigInteger.ZERO;
            for (Ledger r : rows) {
                long q = r.quantity() == null ? 0 : r.quantity();
                java.math.BigInteger d = java.math.BigInteger.valueOf(Math.max(1L, r.quantityDen()));
                num = num.add(java.math.BigInteger.valueOf(q).multiply(den.divide(d)));
            }
            BigDecimal days = new BigDecimal(num).divide(new BigDecimal(den), SCALE, RoundingMode.HALF_UP);
            String daysText = plain(days.setScale(4, RoundingMode.HALF_UP)) + "일";
            BigDecimal stdMonthly = BigDecimal.valueOf(emp.monthlyStdMinutes());
            BigDecimal stdDaily = BigDecimal.valueOf(emp.dailyStdMinutes());
            // 1일 통상임금(분수 그대로) = 월 통상임금 × 1일 기준분 ÷ 월 기준분
            BigDecimal ordinaryDailyNum = ordinaryMonthly.multiply(stdDaily);
            String ordinaryText = "1일 통상임금 " + plain(ordinaryDailyNum.divide(stdMonthly, 2, RoundingMode.HALF_UP))
                    + "원(월 통상임금 " + plain(ordinaryMonthly) + "원 × " + plain(stdDaily.divide(SIXTY, 2, RoundingMode.HALF_UP))
                    + "시간 ÷ " + plain(stdMonthly.divide(SIXTY, 2, RoundingMode.HALF_UP)) + "시간)";
            BigDecimal raw;
            String basis;
            if (emp.dailyWage() == DailyWage.ORDINARY) {
                raw = ordinaryDailyNum.multiply(new BigDecimal(num))
                        .divide(stdMonthly.multiply(new BigDecimal(den)), SCALE, RoundingMode.HALF_UP);
                basis = daysText + " × " + ordinaryText;
            } else {
                AverageDaily avg = emp.averageDaily();
                if (avg == null || avg.problem() != null || avg.daily() == null) {
                    fail(it, "AVERAGE_WAGE_UNAVAILABLE", "평균임금을 계산하지 못해 연차 미사용 수당을 보류했어요"
                            + (avg == null || avg.problem() == null ? "" : ": " + avg.problem()));
                    return;
                }
                // 제2조 제2항 비교: 평균임금 × 월 기준분 < 월 통상임금 × 1일 기준분 이면 통상임금(나눗셈 없이 비교)
                boolean ordinaryApplied = avg.daily().multiply(stdMonthly).compareTo(ordinaryDailyNum) < 0;
                if (ordinaryApplied) {
                    raw = ordinaryDailyNum.multiply(new BigDecimal(num))
                            .divide(stdMonthly.multiply(new BigDecimal(den)), SCALE, RoundingMode.HALF_UP);
                    basis = daysText + " × " + ordinaryText + " — 평균임금 " + plain(avg.daily().setScale(2,
                            RoundingMode.HALF_UP)) + "원이 통상임금보다 적어 통상임금 적용(근로기준법 제2조 제2항)";
                } else {
                    raw = avg.daily().multiply(new BigDecimal(num))
                            .divide(new BigDecimal(den), SCALE, RoundingMode.HALF_UP);
                    basis = daysText + " × 1일 평균임금 " + plain(avg.daily().setScale(2, RoundingMode.HALF_UP)) + "원("
                            + avg.basis() + ")";
                }
            }
            put(it, raw, null, basis, ids(rows), RoundingMode.CEILING);
        }

        /**
         * 식 항목. ITEM_ 참조는 두 경로로 읽는다: 일할 전 월 금액(fullAmount)으로 낸 값이 이 항목의 월 금액(통상임금 합산용)이고,
         * 입퇴사 일할, 무급 휴직 또는 해당 항목의 휴직 지급률이 있으면 월 금액에 항목별 비율을 한 번만 곱한다. 그 밖에는 참조 항목의 실제 지급액(Line)으로
         * 지급액을 낸다. 이미 일할된 지급액을 읽고 다시 일할하면 비율이 두 번 적용된다(이슈 #417 리뷰).
         */
        private void formula(Item it, Formula f) {
            warnExcluded(it.code(), f, decisions, warnings);
            Proration pr = emp.proration();
            boolean useMonthly = it.prorate() || pr.unpaidDays() > 0 || !pr.partial() || !pr.ratesFor(it.code()).isEmpty();
            FormulaResult full;
            FormulaResult r;
            try {
                full = f.evaluate(FormulaVariables.of(List.of(payrollProvider(), inputProvider(), itemProvider(true))));
                r = useMonthly ? full
                        : f.evaluate(FormulaVariables.of(List.of(payrollProvider(), inputProvider(), itemProvider(false))));
            } catch (FormulaException e) {
                String code = e.code() == FormulaException.Code.VARIABLE_UNAVAILABLE ? "SOURCE_MISSING" : "FORMULA_FAILED";
                String msg = code.equals("SOURCE_MISSING") ? "이 항목 값의 출처가 없어요: " + e.getMessage() : e.getMessage();
                fail(it, code, msg);
                return;
            }
            List<Long> ids = new ArrayList<>();
            for (String v : f.variables()) {
                if (v.startsWith(FormulaVariable.INPUT_PREFIX)) {
                    String ref = v.substring(FormulaVariable.INPUT_PREFIX.length());
                    if (!excluded(decisions, ref)) ids.addAll(ids(rows(ref)));
                }
            }
            StringBuilder basis = new StringBuilder(f.source());
            if (!r.variables().isEmpty()) {
                basis.append(" (");
                r.variables().forEach((k, v) -> basis.append(k).append('=').append(plain(v)).append(", "));
                basis.setLength(basis.length() - 2);
                basis.append(')');
            }
            // 식 결과는 원 정수로 검사됨(Formula: 원 단위 처리는 식에 floor·round 로 명시, 공통 2.3).
            if (useMonthly) {
                prorated(it, full.value(), null, basis.toString(), ids);
            } else {
                fullAmount.put(it.code(), full.value());
                put(it, r.value(), null, basis.toString(), ids, RoundingMode.DOWN);
            }
        }

        private FormulaVariableProvider payrollProvider() {
            return provider(FormulaVariable.Source.PAYROLL, name -> {
                if (FormulaVariable.ORDINARY_MONTHLY_WAGE.name().equals(name)) {
                    return Optional.ofNullable(ordinaryMonthly);
                }
                if (FormulaVariable.ORDINARY_HOURLY_WAGE.name().equals(name)) {
                    return Optional.ofNullable(ordinaryHourly);
                }
                return Optional.empty();
            });
        }

        private FormulaVariableProvider inputProvider() {
            return provider(FormulaVariable.Source.PAYROLL_INPUT, name -> {
                if (!name.startsWith(FormulaVariable.INPUT_PREFIX)) {
                    return Optional.empty();
                }
                String ref = name.substring(FormulaVariable.INPUT_PREFIX.length());
                if (excluded(decisions, ref)) return Optional.of(BigDecimal.ZERO);
                List<Ledger> rows = rows(ref);
                if (rows.isEmpty()) {
                    return Optional.empty();
                }
                BigDecimal sum = BigDecimal.ZERO;
                for (Ledger r : rows) {
                    if (r.amount() != null) {
                        sum = sum.add(BigDecimal.valueOf(r.amount()));
                    } else if (r.quantity() != null) {
                        // 분수 수량(연차 일수)은 분자 ÷ 분모. 분모 1 이면 정수 그대로.
                        sum = sum.add(r.quantityDen() <= 1 ? BigDecimal.valueOf(r.quantity())
                                : BigDecimal.valueOf(r.quantity()).divide(BigDecimal.valueOf(r.quantityDen()), SCALE,
                                        RoundingMode.HALF_UP));
                    }
                }
                return Optional.of(sum);
            });
        }

        /** full = true 면 참조 항목의 일할 전 월 금액, false 면 실제 지급액. 계산 못 한 항목은 출처 없음. */
        private FormulaVariableProvider itemProvider(boolean full) {
            return provider(FormulaVariable.Source.PAYROLL_ITEM, name -> {
                if (!name.startsWith(FormulaVariable.ITEM_PREFIX)) {
                    return Optional.empty();
                }
                String ref = name.substring(FormulaVariable.ITEM_PREFIX.length());
                Line l = lines.get(ref);
                if (l == null) {
                    return zeroed.contains(ref) ? Optional.of(BigDecimal.ZERO) : Optional.empty();
                }
                return full ? Optional.ofNullable(fullAmount.get(ref)) : Optional.of(BigDecimal.valueOf(l.amount()));
            });
        }

        private static FormulaVariableProvider provider(FormulaVariable.Source source,
                                                        java.util.function.Function<String, Optional<BigDecimal>> fn) {
            return new FormulaVariableProvider() {
                @Override
                public FormulaVariable.Source source() {
                    return source;
                }

                @Override
                public Optional<BigDecimal> value(String name) {
                    return fn.apply(name);
                }
            };
        }

        /**
         * 일할 대상 항목이면 월 금액 × 지급 일수 ÷ 기준 일수. 원 미만은 버린다: 일할은 법정 산식이 없는 회사 계산이고(설계 4.3 D5),
         * 원 단위 처리는 곱셈·나눗셈을 마친 뒤 한 번만 한다(설계 4.2).
         */
        private void prorated(Item it, BigDecimal monthly, Long quantity, String basis, List<Long> inputIds) {
            fullAmount.put(it.code(), monthly);
            Proration pr = emp.proration().forItem(it);
            List<LeaveRate> rates = emp.proration().ratesFor(it.code());
            if (!rates.isEmpty()) {
                // 설계 11.2 3단계(#571): 입퇴사 일할·#494 휴직 처리 뒤, 규칙이 있는 휴직 일수만 지급률로 바꾼다.
                // 지급 일수 = #494 지급 일수 − (그 휴직 일수가 전액으로 들어 있었으면 그 일수) + 휴직 일수 × 지급률.
                // 통상임금 합산(fullAmount)은 월 금액 그대로다(일할과 같은 지급 일수 처리). 원 미만은 곱셈·나눗셈을 마친 뒤 한 번만 버린다.
                BigDecimal days = BigDecimal.valueOf(pr.paidDays());
                StringBuilder text = new StringBuilder();
                for (LeaveRate r : rates) {
                    BigDecimal d = BigDecimal.valueOf(r.days());
                    if (r.countedAsPaid(it)) days = days.subtract(d);
                    days = days.add(d.multiply(r.ratePct()).divide(HUNDRED));
                    text.append(", 휴직 지급률 ").append(r.leaveTypeName()).append(' ').append(r.days()).append("일 × ")
                            .append(plain(r.ratePct())).append('%');
                }
                BigDecimal raw = monthly.multiply(days).divide(BigDecimal.valueOf(pr.baseDays()), SCALE, RoundingMode.HALF_UP);
                String desc = pr.description().isEmpty() ? text.substring(2) : pr.description() + text;
                put(it, raw, quantity, basis + " × " + plain(days) + "/" + pr.baseDays() + "일(" + desc + ")",
                        inputIds, RoundingMode.DOWN);
                return;
            }
            if (pr.partial()) {
                BigDecimal raw = monthly.multiply(BigDecimal.valueOf(pr.paidDays()))
                        .divide(BigDecimal.valueOf(pr.baseDays()), SCALE, RoundingMode.HALF_UP);
                put(it, raw, quantity, basis + " × " + pr.paidDays() + "/" + pr.baseDays() + "일(" + pr.description() + ")",
                        inputIds, RoundingMode.DOWN);
            } else {
                put(it, monthly, quantity, basis, inputIds, RoundingMode.DOWN);
            }
        }

        private void put(Item it, BigDecimal raw, Long quantity, String basis, List<Long> inputIds, RoundingMode mode) {
            long amount = raw.setScale(0, mode).longValueExact();
            fullAmount.putIfAbsent(it.code(), BigDecimal.valueOf(amount));
            lines.put(it.code(), new Line(it.code(), it.name(), amount, quantity, basis, inputIds, amount, 0));
        }

        /**
         * 과세·비과세 나누기(설계 4.1 5단계). 비과세 종류별 한도(legal_rate, 소득세법 시행령 — 종류마다 payroll_nontax_kind.legal_basis)
         * 까지만 비과세, 초과분은 과세. 같은 종류 여러 항목은 항목 순서대로 한도를 나눠 쓴다. 한도 값이 없으면 전액 과세로 두고 경고한다.
         */
        private void splitNontax(Map<String, Item> byCode) {
            Map<String, Long> remain = new HashMap<>();
            for (Line l : new ArrayList<>(lines.values())) {
                Item it = byCode.get(l.code());
                if (!"NONTAX".equals(it.taxType()) || it.nontaxKind() == null) {
                    continue;
                }
                // 소급 원장 금액은 원래 귀속월에서 판정했다. 같은 코드의 당월 입력만 한도를 쓴다(#511).
                long current = l.amount();
                if (it.method() == CalcMethod.INPUT && !l.inputIds().isEmpty()) {
                    long retro = rows(it.code()).stream().filter(Ledger::retro).mapToLong(Ledger::amount).sum();
                    current -= retro;
                    if (retro != 0 && current == 0) continue;
                }
                NontaxLimit lim = limits.get(it.nontaxKind());
                if (lim == null || lim.missing()) {
                    warnings.add(new Warning(it.code(), "NONTAX_LIMIT_MISSING",
                            "비과세 한도 기준값이 없어 전액 과세로 계산했어요: " + it.nontaxKind()));
                    continue;
                }
                long nontax;
                if (lim.limitWon() == null) {
                    nontax = current;
                } else {
                    long left = remain.computeIfAbsent(it.nontaxKind(), k -> Math.max(0, lim.limitWon() - lim.used()));
                    nontax = Math.min(left, Math.max(0, current));
                    remain.put(it.nontaxKind(), left - nontax);
                }
                lines.put(l.code(), new Line(l.code(), l.name(), l.amount(), l.quantity(), l.basis(), l.inputIds(),
                        l.amount() - nontax, nontax));
            }
        }

        private List<Ledger> rows(String code) {
            List<Ledger> rows = emp.ledger().get(code);
            return rows == null ? List.of() : rows;
        }

        private static List<Long> ids(List<Ledger> rows) {
            List<Long> ids = new ArrayList<>();
            for (Ledger r : rows) {
                ids.add(r.inputId());
            }
            return ids;
        }

        /** 입력이 없어 0으로 본다: 지급 라인은 만들지 않고 확인 사항만 남긴다(통상임금 합계·ITEM_ 참조는 0). */
        private void empty(Item it, String message) {
            zeroed.add(it.code());
            fullAmount.put(it.code(), BigDecimal.ZERO);
            warnings.add(new Warning(it.code(), "INPUT_EMPTY", message));
        }

        /** 상여 규칙: 월 임금 × 지급률, 원 미만 절사(회사 정함 — 법정 산식 없음). 일할하지 않는다. */
        private void bonus(Item it, Bonus b) {
            if (emp.monthlyWage() == null) {
                fail(it, "SOURCE_MISSING", "상여 규칙 '" + b.ruleName() + "'의 기준인 월 임금 이력이 없어요");
                return;
            }
            BigDecimal raw = BigDecimal.valueOf(emp.monthlyWage()).multiply(b.ratePct()).divide(HUNDRED, SCALE,
                    RoundingMode.HALF_UP);
            put(it, raw, null, "상여 규칙 '" + b.ruleName() + "': 월 임금 " + emp.monthlyWage() + "원 × "
                    + plain(b.ratePct()) + "%(원 미만 절사)", List.of(), RoundingMode.DOWN);
        }

        private void fail(Item it, String code, String message) {
            failed.add(it.code());
            warnings.add(new Warning(it.code(), code, message));
        }

        private Result result() {
            long gross = 0;
            long taxable = 0;
            long nontax = 0;
            for (Line l : lines.values()) {
                gross += l.amount();
                taxable += l.taxable();
                nontax += l.nontax();
            }
            return new Result(emp.empId(), List.copyOf(lines.values()), List.copyOf(warnings), gross, taxable, nontax);
        }

        private static String plain(BigDecimal v) {
            return v.stripTrailingZeros().toPlainString();
        }
    }
}
