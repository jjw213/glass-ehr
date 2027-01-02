package com.glassehr.payroll;

import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalRateUnit;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import org.springframework.stereotype.Component;

/**
 * 수기 지급 원장(#561) 거주자 일용·사업·기타소득의 원천징수 소득세·지방소득세. 요율·기준값은 모두 legal_rate 에서 지급일 기준으로
 * 읽는다(seed/legal_rate_withholding_manual_income.sql, 정답 tests/legal-fixtures/withholding-manual-income.csv).
 * 중간 값은 정확한 분수(BigDecimal)로 두고, 소액부징수 판정 뒤 마지막에 한 번만 10원 미만을 버린다.
 */
@Component
public class WithholdingManualTax {

    static final String DAILY_DEDUCTION = "WHT_DAILY_EARNED_DEDUCTION_PER_DAY";
    static final String DAILY_RATE = "WHT_DAILY_EARNED_TAX_RATE";
    static final String DAILY_CREDIT = "WHT_DAILY_EARNED_TAX_CREDIT_RATE";
    static final String BUSINESS_RATE = "WHT_BUSINESS_INCOME_RATE";
    static final String OTHER_RATE = "WHT_OTHER_INCOME_RATE";
    static final String OTHER_EXPENSE_RATE = "WHT_OTHER_INCOME_NECESSARY_EXPENSE_RATE";
    static final String OTHER_MIN_TAXABLE = "WHT_OTHER_INCOME_MIN_TAXABLE";
    static final String SMALL_EXEMPT = "WHT_SMALL_AMOUNT_EXEMPT";
    static final String LOCAL_RATE = "WHT_LOCAL_INCOME_TAX_RATE";

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal TEN = BigDecimal.TEN;

    private final LegalRateService rates;

    public WithholdingManualTax(LegalRateService rates) {
        this.rates = rates;
    }

    /**
     * 계산 입력. taxable = 지급액 - 비과세액. workDays 는 일용만, actualExpense·expenseDeemed 는 기타소득만 쓴다.
     * expenseDeemed = 소득세법 시행령 제87조 필요경비 의제 대상(일시 강연료 등) 여부.
     */
    public record In(String kind, LocalDate payDate, long taxable, Integer workDays, long actualExpense,
            boolean expenseDeemed) {
    }

    /** necessaryExpense = 기타소득에 실제로 뺀 필요경비(의제액이 원 미만 끝수면 버린 표시값). */
    public record Out(long incomeTax, long localTax, long necessaryExpense) {
    }

    public Out compute(In in) {
        LocalDate d = in.payDate();
        BigDecimal taxable = BigDecimal.valueOf(in.taxable());
        BigDecimal exact;
        long expense = 0;
        switch (in.kind()) {
            case "DAILY" -> {
                // 소득세법 제47조제2항: 일용근로자 근로소득공제는 1일 한도액(legal_rate)×근로일수
                BigDecimal base = taxable.subtract(value(DAILY_DEDUCTION, LegalRateUnit.WON, d)
                        .multiply(BigDecimal.valueOf(in.workDays()))).max(BigDecimal.ZERO);
                // 소득세법 제129조제1항제4호 단서·제134조제3항: 일용근로소득 원천징수세율
                // 소득세법 제59조제3항: 산출세액에서 근로소득세액공제율만큼 뺀다
                exact = base.multiply(value(DAILY_RATE, LegalRateUnit.PERCENT, d)).divide(HUNDRED)
                        .multiply(HUNDRED.subtract(value(DAILY_CREDIT, LegalRateUnit.PERCENT, d))).divide(HUNDRED);
            }
            case "BUSINESS" -> {
                // 소득세법 제129조제1항제3호 본문: 원천징수대상 사업소득 세율(법률 제22151호 부칙: 2027-01-01 변경)
                exact = taxable.multiply(value(BUSINESS_RATE, LegalRateUnit.PERCENT, d)).divide(HUNDRED);
                if (exact.signum() > 0 && exact.compareTo(value(SMALL_EXEMPT, LegalRateUnit.WON, d)) < 0) {
                    // 소득세법 제86조제1호: 소액부징수의 제외 대상(인적용역 사업소득 등)은 legal_rate·정답 fixture 에 아직 없다.
                    throw PayrollInputException.badRequest(
                            "사업소득 세액이 소액부징수 기준 미만이에요. 제외 대상 여부가 아직 확인되지 않아 등록할 수 없어요.");
                }
            }
            case "OTHER" -> {
                // 소득세법 제21조·시행령 제87조: 의제 대상이면 지급액×필요경비율과 실제 경비 중 큰 금액을 뺀다
                BigDecimal actual = BigDecimal.valueOf(in.actualExpense());
                BigDecimal exp = in.expenseDeemed()
                        ? actual.max(taxable.multiply(value(OTHER_EXPENSE_RATE, LegalRateUnit.PERCENT, d)).divide(HUNDRED))
                        : actual;
                exp = exp.min(taxable);
                expense = exp.setScale(0, RoundingMode.DOWN).longValueExact();
                BigDecimal income = taxable.subtract(exp);
                // 소득세법 제84조제3호: 기타소득금액이 건별 기준값 이하이면 과세하지 않는다
                if (income.compareTo(value(OTHER_MIN_TAXABLE, LegalRateUnit.WON, d)) <= 0) {
                    return new Out(0, 0, expense);
                }
                // 소득세법 제129조제1항제6호라목: 기타소득 원천징수세율
                exact = income.multiply(value(OTHER_RATE, LegalRateUnit.PERCENT, d)).divide(HUNDRED);
            }
            default -> throw PayrollInputException.badRequest("알 수 없는 소득 구분이에요.");
        }
        // 소득세법 제86조제1호: 원천징수세액이 기준값 미만이면 징수하지 않는다
        if (exact.compareTo(value(SMALL_EXEMPT, LegalRateUnit.WON, d)) < 0) {
            return new Out(0, 0, expense);
        }
        // 국고금 관리법 제47조제1항: 국세 10원 미만 끝수는 버린다
        long incomeTax = floor10(exact);
        // 지방세법 제103조의13제1항: 특별징수 지방소득세 = 징수 소득세×비율.
        // 지방회계법 제55조: 10원 미만 끝수는 버린다(2027-01-02 저장소 주인 결정, PR #588)
        long localTax = floor10(BigDecimal.valueOf(incomeTax).multiply(value(LOCAL_RATE, LegalRateUnit.PERCENT, d))
                .divide(HUNDRED));
        return new Out(incomeTax, localTax, expense);
    }

    private static long floor10(BigDecimal v) {
        return v.divide(TEN, 0, RoundingMode.DOWN).multiply(TEN).longValueExact();
    }

    private BigDecimal value(String code, String unit, LocalDate d) {
        LegalRateRow row;
        try {
            row = rates.getEffective(code, d);
        } catch (LegalRateException e) {
            throw PayrollInputException.badRequest("지급일 " + d + "에 적용할 법정 기준값(" + code + ")이 없어요.");
        }
        if (!unit.equals(row.unit())) {
            throw new IllegalStateException("legal_rate 단위가 맞지 않아요: " + code);
        }
        return row.rateValue();
    }
}
