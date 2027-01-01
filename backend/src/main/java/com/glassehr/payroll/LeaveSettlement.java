package com.glassehr.payroll;

import com.glassehr.payroll.PayCalcEngine.Warning;
import com.glassehr.payroll.PayCalcStore.InsuranceRow;
import com.glassehr.payroll.SocialInsuranceCalculator.Kind;
import com.glassehr.payroll.SocialInsuranceCalculator.MissingRateException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/** #494 월별 발생과 반영을 구분한다. 이전 차수에서 확정한 잔액만 이월한다. */
final class LeaveSettlement {
    record Leave(long empId, long id, String insurance, LocalDate start, LocalDate end, boolean parental,
            LocalDate requestDate) {
        // 국민건강보험법 시행규칙 제50조제3·4항 및 국민연금법 제91조제1항제1호·시행령 제61조.
        // 1일 현재 유예·예외 처리가 유효한 월. 종료일은 복직 전날이다.
        boolean covers(YearMonth month) {
            return !start.isAfter(month.atDay(1)) && (end == null || !end.isBefore(month.atDay(1)));
        }
    }

    record Prior(long empId, long id, String insurance, String payer, long balance, int number, int count, long scheduled) {}
    record Movement(Leave leave, String insurance, String payer, long principal, long applied, long notice,
            long input, int number, int count, long scheduled, long balance) {}
    record Result(List<InsuranceRow> rows, List<Movement> movements, Set<String> appliedNotices) {}

    // 국민건강보험법 시행규칙 제50조제6·7항 및 보건복지부령 제1202호 부칙 제2조. 신청일 기준.
    static int count(long balance, long monthly, long requested, Function<String, Optional<BigDecimal>> rates) {
        if (requested <= 1 || monthly <= 0) return 1;
        long multiple = rate(rates, "NHI_LEAVE_INSTALLMENT_MIN_MULTIPLE");
        if (balance / monthly < multiple) return 1;
        return Math.toIntExact(Math.min(Math.min(requested, balance / monthly),
                rate(rates, "NHI_LEAVE_INSTALLMENT_MAX_COUNT")));
    }

    private static long rate(Function<String, Optional<BigDecimal>> rates, String key) {
        return rates.apply(key).orElseThrow(() -> new MissingRateException(key)).longValueExact();
    }

    static Result calculate(PayRunStore.Target target, YearMonth month, long pay, List<Leave> leaves,
            List<Prior> prior, List<PayEmpInfoStore.Insurance> history, List<InsuranceRow> rows,
            Map<String, long[]> notices, long requested, BiFunction<String, LocalDate, Optional<BigDecimal>> rates,
            List<Warning> warnings) {
        Map<String, InsuranceRow> out = new LinkedHashMap<>();
        rows.forEach(r -> out.put(r.insurance(), r));
        List<Movement> movements = new ArrayList<>();
        boolean retiring = target.retireDate() != null && !target.retireDate().isAfter(month.atEndOfMonth());
        Map<String, Long> remainingNotice = new LinkedHashMap<>();
        Map<String, Long> remainingInput = new LinkedHashMap<>();
        notices.forEach((code, n) -> remainingNotice.put(code, n.length > 2 ? n[2] : 0L));
        rows.forEach(r -> remainingInput.put(r.insurance(), Math.max(0, r.settleAmount())));
        boolean employmentReported = leaves.stream().anyMatch(l -> "EMPLOYMENT".equals(l.insurance())
                && l.covers(month) && (l.end() == null || !l.end().isBefore(month.atEndOfMonth())));
        // 고용산재보험료징수법 제16조제1항·제16조의4제3호, 시행령 제19조의4제1호.
        // 한 달 전체 휴직 신고 시 월별 부과는 없지만 회사 지급 보수의 원천공제는 유지한다.
        if (employmentReported) {
            out.computeIfPresent("EMPLOYMENT", (code, r) -> new InsuranceRow(r.empId(), code, r.baseApplied(),
                    r.premium(), r.settleAmount(), r.employeeAmount(), 0, r.exempt(),
                    r.basisText() + " · 휴직 월별 부과 없음, 지급 보수 원천공제"));
        }
        for (Leave leave : leaves) {
            if ("NATIONAL_PENSION".equals(leave.insurance()) && leave.covers(month)) {
                // 국민연금법 제91조제1항제1호. 승인된 납부예외는 정산 채무를 만들지 않는다.
                out.put(leave.insurance(), zero(target.empId(), leave.insurance(), out.get(leave.insurance()), "납부예외"));
            }
            if (!"HEALTH".equals(leave.insurance())) continue;
            boolean accrue = leave.covers(month);
            boolean returned = leave.end() != null && leave.end().isBefore(month.atEndOfMonth());
            var health = history.stream().filter(i -> "HEALTH".equals(i.insurance())).toList();
            var before = PayCalcService.insuranceStatus(health, YearMonth.from(leave.start()).minusMonths(1));
            var current = PayCalcService.insuranceStatus(health, month);
            int installments = 1;
            for (Kind kind : List.of(Kind.HEALTH, Kind.LONG_TERM_CARE)) {
                String code = kind.name();
                var old = prior.stream().filter(p -> p.id() == leave.id() && p.insurance().equals(code)).toList();
                if (!accrue && old.isEmpty()) continue;
                InsuranceRow row = out.get(code);
                long employee = 0, employer = 0;
                if (accrue) {
                    row = zero(target.empId(), code, row, "납입고지 유예");
                    out.put(code, row);
                    if (before == null || before.base() == null) {
                        warnings.add(new Warning(null, "LEAVE_BASE_MISSING", kind.label() + " 휴직 전월 보수월액 확인 필요"));
                        continue;
                    }
                    try {
                        var premium = SocialInsuranceCalculator.deferred(kind, before.base(), returned ? 0 : pay,
                                leave.parental(), leave.start(), leave.end(), k -> rates.apply(k, month.atEndOfMonth()));
                        employee = premium.employee();
                        employer = premium.employer();
                    } catch (MissingRateException e) {
                        warnings.add(new Warning(null, "LEAVE_RATE_MISSING", e.getMessage()));
                        continue;
                    }
                }
                if (row == null) row = zero(target.empId(), code, null, "복직 정산");
                long included = remainingNotice.getOrDefault(code, 0L);
                long extra = 0, company = 0;
                for (String payer : List.of("EMPLOYEE", "EMPLOYER")) {
                    boolean worker = "EMPLOYEE".equals(payer);
                    Prior prev = old.stream().filter(p -> p.payer().equals(payer)).findFirst()
                            .orElse(new Prior(target.empId(), leave.id(), code, payer, 0, 0, 0, 0));
                    long principal = worker ? employee : employer;
                    long balance = prev.balance() + principal;
                    if (balance == 0) continue;
                    int number = prev.number();
                    int count = prev.count();
                    long scheduled = prev.scheduled();
                    long applied = 0;
                    // #534 퇴직월 자동 정산은 미확인. 고지서에 명시된 근로자 휴직 정산분만 대사한다.
                    if (retiring) {
                        if (worker) applied = Math.min(balance, included);
                        // 회차가 특정되지 않은 퇴직 고지를 직전 회차의 두 번째 납부로 연결하지 않는다.
                        if (applied > 0) {
                            number = 0;
                            count = 0;
                            scheduled = 0;
                        }
                    } else if (returned && pay <= 0) {
                        // 과세 급여가 없어도 고지로 실제 공제하는 근로자 정산분은 잔액에서 차감한다.
                        if (worker) applied = Math.min(balance, included);
                    } else if (returned) {
                        if (count == 0) {
                            if (kind == Kind.HEALTH && worker && requested > 1 && leave.requestDate() != null
                                    && !leave.requestDate().isAfter(month.atEndOfMonth())) {
                                try {
                                    if (current == null || current.base() == null) {
                                        throw PayrollInputException.conflict("복직 보수월액을 확인해 주세요");
                                    }
                                    var normal = SocialInsuranceCalculator.calculate(Kind.HEALTH, month,
                                            new SocialInsuranceCalculator.Person(current.base(), current.acquire(),
                                                    current.loss(), null, null, null),
                                            k -> rates.apply(k, month.atEndOfMonth()), null);
                                    installments = count(balance, normal.employee(), requested, k -> rates.apply(k, leave.requestDate()));
                                } catch (MissingRateException e) {
                                    throw PayrollInputException.conflict(e.getMessage());
                                }
                            }
                            count = installments;
                            // 시행규칙 제50조제7항, 국민건강보험법 제107조·국고금 관리법 제47조.
                            // #529 승인 기준으로 부담별 절사 차액은 첫 회에만 합산한다.
                            scheduled = balance;
                            if (count > 1) {
                                try {
                                    long unit = rate(k -> rates.apply(k, month.atEndOfMonth()), code + "_PREMIUM_TRUNC_UNIT");
                                    scheduled = balance / count / unit * unit;
                                } catch (MissingRateException e) {
                                    throw PayrollInputException.conflict(e.getMessage());
                                }
                                if (kind == Kind.LONG_TERM_CARE
                                        && scheduled < (worker ? row.premium() : row.employerAmount())) {
                                    // #534 분납 승인 여부가 불명확하면 다음 달에도 임의로 재개하지 않는다.
                                    scheduled = 0;
                                }
                            }
                        }
                        if (scheduled == 0) {
                            if (worker) applied = Math.min(balance, included);
                            warnings.add(new Warning(null, "LEAVE_SPLIT_CHECK", kind.label()
                                    + (worker ? " 근로자" : " 사업주") + " 분납 승인·하한 확인 필요"));
                        } else {
                            applied = number == 0 ? balance - scheduled * (count - 1) : Math.min(balance, scheduled);
                            // 예정액을 초과해 고지로 공제한 근로자 정산분도 이월 잔액에서 차감한다.
                            if (worker) applied = Math.max(applied, Math.min(balance, included));
                            number++;
                        }
                    }
                    long inNotice = worker ? Math.min(applied, included) : 0;
                    long input = worker ? remainingInput.getOrDefault(code, 0L) : 0;
                    long inInput = Math.min(applied - inNotice, Math.max(0, input - inNotice));
                    if (worker) {
                        remainingNotice.put(code, included - inNotice);
                        remainingInput.put(code, Math.max(0, input - applied));
                    }
                    movements.add(new Movement(leave, code, payer, principal, applied, inNotice, inInput,
                            number, count, scheduled, balance - applied));
                    if (balance > applied && (worker || retiring || (count > 0 && scheduled == 0))) {
                        warnings.add(new Warning(null, "LEAVE_BALANCE", kind.label()
                                + (worker ? " 근로자" : " 사업주") + (retiring ? " 퇴직 정산 확인 필요." : "")
                                + " 미정산 유예액 " + won(balance - applied)));
                    }
                    if (worker) {
                        extra = applied - inNotice - inInput;
                        if (principal > 0) warnings.add(new Warning(null, "LEAVE_ACCRUED", kind.label() + " 유예 적립 " + won(principal)));
                        if (applied > 0) warnings.add(new Warning(null, "LEAVE_SETTLE", kind.label()
                                + (retiring ? " 퇴직 고지 포함 정산 " : " 복직 정산 예정 ") + won(applied)));
                    } else company = applied;
                }
                out.put(code, new InsuranceRow(target.empId(), code, row.baseApplied(), row.premium(),
                        row.settleAmount() + extra, row.employeeAmount() + extra, row.employerAmount() + company,
                        row.exempt(), row.basisText() + (extra > 0 ? " · 복직 정산" : "")));
            }
        }
        Set<String> appliedNotices = new HashSet<>();
        notices.forEach((code, notice) -> {
            InsuranceRow row = out.get(code);
            if (employmentReported && "EMPLOYMENT".equals(code) && row != null
                    && notice[0] == 0 && notice[1] == 0) return;
            appliedNotices.add(code);
            long included = notice.length > 2 ? notice[2] : 0;
            long settle = row == null ? 0 : row.settleAmount();
            InsuranceRow original = rows.stream().filter(r -> r.insurance().equals(code)).findFirst().orElse(null);
            if (original != null) settle -= Math.min(Math.max(0, original.settleAmount()), included);
            // 정기분이 일치해도 대사할 수 없는 고지 정산분이 있으면 담당자에게 알린다.
            if (row == null || row.premium() != notice[0] - included || row.employerAmount() != notice[1]
                    || remainingNotice.getOrDefault(code, 0L) > 0) {
                warnings.add(new Warning(null, "LEAVE_NOTICE_DIFF", code + " 계산액과 고지액 차이. 공단 고지 금액을 적용했어요"));
            }
            out.put(code, new InsuranceRow(target.empId(), code, 0, notice[0], settle, notice[0] + settle,
                    notice[1], false, "공단 고지 금액 우선"));
        });
        return new Result(List.copyOf(out.values()), movements, Set.copyOf(appliedNotices));
    }

    private static String won(long amount) {
        return String.format(Locale.KOREA, "%,d원", amount);
    }

    private static InsuranceRow zero(long empId, String code, InsuranceRow row, String basis) {
        long settle = row == null ? 0 : row.settleAmount();
        return new InsuranceRow(empId, code, 0, 0, settle, settle, 0, false, basis);
    }
}
