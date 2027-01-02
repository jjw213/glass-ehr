package com.glassehr.payroll;

import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalRateUnit;
import java.time.LocalDate;
import java.time.Month;
import java.time.YearMonth;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 원천세 신고·납부 기한, 반기 납부 자격, 근로소득(비일용) 간이지급명세서 제출 기한(#553, docs/withholding-design.md 5장 1번).
 * 기준값은 legal_rate(seed/legal_rate_withholding_filing.sql)에서 적용일별로 읽는다. 근거·미확인 범위:
 * docs/legal-rate-seed-sources.md #553. 정답: tests/legal-fixtures/payroll/withholding_filing_deadline.csv,
 * withholding_semiannual_eligibility.csv, simplified_payment_statement_deadline.csv.
 *
 * <p>모든 기한은 달력 기한이다. 휴일 순연·개별 연장은 법령 데이터로 확인되지 않아 넣지 않는다(미확인).
 * 자료별 보존 기간·기산일도 법령 데이터에 없어(미확인) 이 부품에 두지 않는다.
 */
@Component
public class WithholdingFilingRules {

    static final String MONTHLY_DAY_ITEM = "WHT_FILING_MONTHLY_NEXT_MONTH_DAY";
    static final String SEMIANNUAL_DAY_ITEM = "WHT_FILING_SEMIANNUAL_NEXT_MONTH_DAY";
    static final String SEMIANNUAL_MAX_HEADCOUNT_ITEM = "WHT_SEMIANNUAL_MAX_HEADCOUNT";
    static final String STMT_PERIOD_MONTHS_ITEM = "SIMPLIFIED_PAY_STMT_EARNED_PERIOD_MONTHS";

    /** 원천세 신고 주기. 반기는 소득세법 제128조제2항의 승인·지정을 받은 경우에만 쓴다. */
    public enum Cycle { MONTHLY, SEMIANNUAL }

    private final LegalRateService rates;

    public WithholdingFilingRules(LegalRateService rates) {
        this.rates = rates;
    }

    /**
     * 원천세 신고·납부 기한(그날까지 포함). 적용할 법령 데이터가 없으면 비어 있다.
     * <ul>
     * <li>월별: 소득세법 제128조제1항·시행령 제185조제1항 — 징수일이 속하는 달의 다음 달 N일.</li>
     * <li>반기: 소득세법 제128조제2항·시행령 제185조제1항 — 징수일이 속하는 반기(1~6월, 7~12월) 마지막 달의 다음 달 N일.</li>
     * </ul>
     */
    public Optional<LocalDate> filingDeadline(Cycle cycle, LocalDate collected) {
        String item = cycle == Cycle.MONTHLY ? MONTHLY_DAY_ITEM : SEMIANNUAL_DAY_ITEM;
        Optional<Integer> day = count(item, collected);
        if (day.isEmpty()) {
            return Optional.empty();
        }
        YearMonth last = YearMonth.from(collected);
        if (cycle == Cycle.SEMIANNUAL) {
            last = YearMonth.of(collected.getYear(), collected.getMonthValue() <= 6 ? Month.JUNE : Month.DECEMBER);
        }
        return Optional.of(last.plusMonths(1).atDay(day.get()));
    }

    /**
     * 반기 납부 자격. 소득세법 시행령 제186조제1항제1호·제2항·제4항: 직전 연도 1~12월 말 상시고용인원 평균이 N명 이하이고
     * 금융·보험업이 아니며 관할 세무서장의 승인·지정(승인 의제 포함)을 받은 원천징수의무자. 적용할 법령 데이터가 없으면 비어 있다.
     * 신규 사업자·종교단체(제1항제2호) 판정은 법령 데이터에 사례가 없어 다루지 않는다.
     */
    public Optional<Boolean> semiannualEligible(LocalDate asOf, int priorYearAvgMonthEndHeadcount,
            boolean financeOrInsurance, boolean approved) {
        return count(SEMIANNUAL_MAX_HEADCOUNT_ITEM, asOf)
                .map(max -> priorYearAvgMonthEndHeadcount <= max && !financeOrInsurance && approved);
    }

    /**
     * 간이지급명세서에 적을 지급월. 소득세법 제135조제1항·제164조의3제1항: 1~11월분 근로소득을 그 과세기간 12월 31일까지
     * 지급하지 않으면 12월 31일에 지급한 것으로 본다(미지급이면 {@code paid} 는 null). 12월분 미지급(같은 조 제2항)은
     * 법령 데이터에 사례가 없어 다루지 않는다(미확인).
     */
    public static YearMonth statementPayMonth(YearMonth earned, LocalDate paid) {
        LocalDate yearEnd = LocalDate.of(earned.getYear(), Month.DECEMBER, 31);
        if (earned.getMonth() != Month.DECEMBER && (paid == null || paid.isAfter(yearEnd))) {
            return YearMonth.from(yearEnd);
        }
        if (paid == null) {
            throw new IllegalArgumentException("12월분 미지급 근로소득의 지급 의제는 확인되지 않았어요(미확인): " + earned);
        }
        return YearMonth.from(paid);
    }

    /**
     * 근로소득 간이지급명세서 제출 기한. 소득세법 제164조의3제1항제1호·법률 제19196호 부칙(법률 제21221호 개정):
     * 지급월이 속하는 제출 단위(1월부터 N개월씩)의 마지막 달의 다음 달 말일. N은 지급일 기준 적용값(2026년 지급분 반기,
     * 2027-01-01 이후 지급분 월별 — legal_rate). 적용할 법령 데이터가 없으면 비어 있다.
     */
    public Optional<LocalDate> statementDeadline(YearMonth payMonth) {
        return statementPeriod(payMonth)
                .map(p -> p[1].plusMonths(1).atEndOfMonth());
    }

    /**
     * 지급월이 속하는 근로소득 간이지급명세서 제출 단위 [첫 달, 마지막 달]. 소득세법 제164조의3제1항제1호·법률 제19196호 부칙
     * (법률 제21221호 개정): 1월부터 N개월씩(2026년 지급분 N=6 반기, 2027-01-01 이후 지급분 N=1 월별 — legal_rate).
     * 적용할 법령 데이터가 없으면 비어 있다.
     */
    public Optional<YearMonth[]> statementPeriod(YearMonth payMonth) {
        Optional<Integer> months = count(STMT_PERIOD_MONTHS_ITEM, payMonth.atDay(1));
        if (months.isEmpty()) {
            return Optional.empty();
        }
        int n = months.get();
        if (n <= 0 || 12 % n != 0) {
            throw new IllegalStateException("간이지급명세서 제출 단위가 1년을 나누지 않아요: " + n);
        }
        int lastMonth = ((payMonth.getMonthValue() - 1) / n + 1) * n;
        YearMonth last = YearMonth.of(payMonth.getYear(), lastMonth);
        return Optional.of(new YearMonth[] {last.minusMonths(n - 1L), last});
    }

    /**
     * 휴업·폐업·해산한 경우의 간이지급명세서 제출 기한. 소득세법 제164조의3제1항 각 호 외의 부분: 휴업일·폐업일·해산일이
     * 속하는 달의 다음 달 말일(정기 기한이 더 이르면 정기 기한). 월별 제출(단위 1개월) 기간의 사유만 확인되어 있다.
     * 반기 제출 기간(2026년)의 사유는 종전 규정과 국세청 안내의 기준이 달라 미확인으로 남겨 비어 있다.
     */
    public Optional<LocalDate> statementDeadlineOnClosure(YearMonth payMonth, LocalDate closedOn) {
        Optional<Integer> months = count(STMT_PERIOD_MONTHS_ITEM, closedOn);
        if (months.isEmpty() || months.get() != 1) {
            return Optional.empty();
        }
        LocalDate closure = YearMonth.from(closedOn).plusMonths(1).atEndOfMonth();
        return statementDeadline(payMonth).map(regular -> regular.isBefore(closure) ? regular : closure);
    }

    private Optional<Integer> count(String item, LocalDate asOf) {
        Optional<LegalRateRow> row = rates.findEffective(item, asOf);
        row.ifPresent(r -> {
            if (!LegalRateUnit.COUNT.equals(r.unit())) {
                throw new IllegalStateException("legal_rate 단위가 달라요: " + r.itemCode() + " " + r.unit());
            }
        });
        return row.map(r -> r.rateValue().intValueExact());
    }
}
