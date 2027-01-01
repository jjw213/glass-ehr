package com.glassehr.payroll;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * 근로소득 원천징수 세액 순수 계산(#419, docs/payroll-design.md 4.1의 7·8). DB·Spring 없음 — 표 조회와 기준값은 호출자가 넘긴다.
 * 수치는 모두 간이세액표(pay_income_tax_table)·legal_rate 에서 읽은 값이고 이 클래스에는 법정 수치가 없다.
 *
 * <p>매월분 순서(근거 docs/legal-rate-seed-sources.md #419 절, 정답 tests/legal-fixtures/payroll-income-tax.csv):
 * <ol>
 *   <li>간이세액표 세액: 소득세법 시행령 별표 2 제6호. 월급여액(비과세 제외)이 속한 구간 [이상, 미만) × 공제대상 가족 수 열.
 *       표 상한(1,000만원 정액 행)을 넘으면 같은 호의 산식: 1,000만원 행의 해당 가족 세액 + 구간 가산액
 *       + (월급여 − 구간 하한) × (계수) × 세율. 구간은 하한 초과·다음 하한 이하.</li>
 *   <li>자녀 공제: 같은 별표 제3호가~다목. 공제대상 자녀(8세 이상 20세 이하) 1명·2명 정액, 2명 초과 1명당 추가. 공제 뒤 0 미만은 0.</li>
 *   <li>자녀 공제 대상은 같은 별표 제3호의 "공제대상가족 중" 자녀이므로 자녀 수가 공제대상 가족 수보다 많으면 계산하지 않는다.</li>
 *   <li>원천징수 비율: 소득세법 시행령 제194조제1항 — 본문은 간이세액표 세액 그대로(비율을 곱하지 않음), 근로자가 신청한
 *       경우에만 legal_rate 선택지(INCOME_TAX_WITHHOLDING_RATIO_*) 중 하나를 곱한다. 미신청 사원에 쓰는 별도 기본 비율 값은 없다.</li>
 *   <li>끝수: 국고금 관리법 제47조제1항 — 국고금 10원 미만 버림(INCOME_TAX_TRUNCATE_UNIT).</li>
 *   <li>소액부징수: 소득세법 제86조제1호 — 원천징수 세액이 기준(INCOME_TAX_SMALL_AMOUNT_EXEMPT) 미만이면 징수하지 않는다.</li>
 *   <li>지방소득세: 지방세법 제103조의13제1항 — 원천징수 소득세의 10%(LOCAL_INCOME_TAX_RATE). 끝수는 지방회계법 제55조 본문이
 *       10원 미만을 버릴 수 있게 하므로 국세와 같이 버린다(LOCAL_INCOME_TAX_OPTIONAL_TRUNCATE_UNIT, docs/DECISIONS.md #419).</li>
 * </ol>
 */
public final class IncomeTaxCalculator {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private IncomeTaxCalculator() {
    }

    /** 간이세액표 한 버전 조회. 월급여(원, 소수 가능 — 상여 월할액)가 [income_from, income_to) 인 행의 세액. */
    public interface Table {
        Optional<Long> tax(BigDecimal monthlyIncome, int familyCount);

        /** 표의 가족 수 열 최대값(최소는 1). */
        int maxFamily();
    }

    /** 별표 2 제6호 표 상한 초과 산식 한 구간: 하한(초과)·가산액·세율(%)·계수(%, 없으면 null). */
    public record OverTier(long from, long add, BigDecimal ratePct, BigDecimal factorPct) {
    }

    /** 지급일 기준 legal_rate 값 묶음. */
    public record Params(List<OverTier> overTiers, long childOne, long childTwo, long childExtra,
            Set<Integer> ratioOptions, long smallAmountExempt, long truncateUnit, BigDecimal localRatePct,
            long localTruncateUnit) {
    }

    public record Tax(long incomeTax, long localTax, String basis) {
    }

    /** legal_rate 키 접두어(seed/legal_rate_income_tax.sql). 선택 비율 키는 이 접두어 + 비율이다. */
    public static final String RATIO_KEY_PREFIX = "INCOME_TAX_WITHHOLDING_RATIO_";

    /**
     * 지급일에 유효한 legal_rate 값으로 Params 를 만든다. 값이 없으면 {@link TaxInputException}(TAX_RATE_MISSING).
     * 표 상한 초과 구간은 INCOME_TAX_TABLE_OVER_1.. 을 FROM 이 없는 번호까지 읽는다(계수 FACTOR 는 구간에 따라 없음).
     */
    public static Params params(Function<String, Optional<BigDecimal>> rate, Collection<String> ratioKeys) {
        List<OverTier> tiers = new ArrayList<>();
        for (int i = 1;; i++) {
            String k = "INCOME_TAX_TABLE_OVER_" + i + "_";
            Optional<BigDecimal> from = rate.apply(k + "FROM");
            if (from.isEmpty()) {
                break;
            }
            tiers.add(new OverTier(from.get().longValueExact(), won(rate, k + "ADD"), need(rate, k + "RATE"),
                    rate.apply(k + "FACTOR").orElse(null)));
        }
        if (tiers.isEmpty()) {
            throw missing("INCOME_TAX_TABLE_OVER_1_FROM");
        }
        Set<Integer> ratios = new TreeSet<>();
        for (String key : ratioKeys) {
            rate.apply(key).ifPresent(v -> ratios.add(v.intValueExact()));
        }
        if (ratios.isEmpty()) {
            throw missing(RATIO_KEY_PREFIX + "*");
        }
        return new Params(tiers, won(rate, "INCOME_TAX_CHILD_DEDUCTION_ONE"), won(rate, "INCOME_TAX_CHILD_DEDUCTION_TWO"),
                won(rate, "INCOME_TAX_CHILD_DEDUCTION_EXTRA"), ratios, won(rate, "INCOME_TAX_SMALL_AMOUNT_EXEMPT"),
                won(rate, "INCOME_TAX_TRUNCATE_UNIT"), need(rate, "LOCAL_INCOME_TAX_RATE"),
                won(rate, "LOCAL_INCOME_TAX_OPTIONAL_TRUNCATE_UNIT"));
    }

    private static BigDecimal need(Function<String, Optional<BigDecimal>> rate, String key) {
        return rate.apply(key).orElseThrow(() -> missing(key));
    }

    private static long won(Function<String, Optional<BigDecimal>> rate, String key) {
        return need(rate, key).longValueExact();
    }

    private static TaxInputException missing(String key) {
        return new TaxInputException("TAX_RATE_MISSING", "소득세 기준값(" + key + ")이 지급일에 없어요");
    }

    /** 계산할 수 없는 입력(가족 수 범위 밖, 표에 없는 구간, 선택지에 없는 비율). 호출자가 경고로 바꾼다. */
    public static final class TaxInputException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String code;

        TaxInputException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /** 매월분 근로소득세·지방소득세. ratioPct 가 null 이면 신청 비율 없음 = 간이세액표 세액 그대로(시행령 제194조제1항 본문). */
    public static Tax monthly(Table table, Params p, BigDecimal taxableMonthly, int familyCount, int childCount,
            Integer ratioPct) {
        BigDecimal base = tableTax(table, p, taxableMonthly, familyCount);
        checkChildren(familyCount, childCount);
        long child = childDeduction(p, childCount);
        // 별표 2 제3호: 자녀 공제 뒤 0 미만이면 0.
        BigDecimal afterChild = base.subtract(BigDecimal.valueOf(child)).max(BigDecimal.ZERO);
        long income = truncate(applyRatio(p, afterChild, ratioPct), p.truncateUnit());
        boolean exempt = income < p.smallAmountExempt();
        if (exempt) {
            income = 0; // 소득세법 제86조제1호: 소액부징수
        }
        long local = local(p, income);
        String basis = "간이세액표 " + base.setScale(0, RoundingMode.DOWN).toPlainString() + "원(가족 " + familyCount
                + "명)" + (child > 0 ? " − 자녀 공제 " + child + "원(" + childCount + "명)" : "")
                + (ratioPct != null ? " × " + ratioPct + "%" : "")
                + (exempt ? ", 소액부징수" : "") + ", 지방소득세 " + p.localRatePct().stripTrailingZeros().toPlainString()
                + "%";
        return new Tax(income, local, basis);
    }

    /**
     * 상여 지급대상기간 말 지급분의 추가 소득세(소득세법 제136조제1항제1호~제3호, 시행령 제195조제1항).
     * 기간 월평균 급여(기간 정기 과세급여 합계 + 상여) ÷ 기간 월수로 매월분 세액을 구해 기간 월수를 곱하고,
     * 그 기간에 이미 원천징수한 세액(가산세 제외)을 뺀다. 소액부징수는 이 추가세액에 적용한다.
     */
    public static Tax bonusAtPeriodEnd(Table table, Params p, long bonus, long regularTaxableInPeriod,
            int periodMonths, long alreadyWithheld, int familyCount, int childCount, Integer ratioPct) {
        if (periodMonths < 1) {
            throw new TaxInputException("BONUS_PERIOD_INVALID", "상여 지급대상기간 월수가 1 이상이어야 해요");
        }
        BigDecimal avg = BigDecimal.valueOf(regularTaxableInPeriod + bonus)
                .divide(BigDecimal.valueOf(periodMonths), 10, RoundingMode.DOWN);
        Tax perMonth = monthlyBeforeExempt(table, p, avg, familyCount, childCount, ratioPct);
        long extra = perMonth.incomeTax() * periodMonths - alreadyWithheld;
        if (extra < p.smallAmountExempt()) {
            extra = 0; // 소득세법 제86조제1호(차감 결과가 기준 미만·음수면 징수하지 않음)
        }
        return new Tax(extra, local(p, extra), "상여 기간 " + periodMonths + "개월 월평균 세액 " + perMonth.incomeTax()
                + "원 × " + periodMonths + " − 기납부 " + alreadyWithheld + "원");
    }

    /**
     * 상여 금액·지급대상기간이 미리 정해진 경우의 매월 징수(소득세법 시행규칙 제91조제3항, 회사 선택).
     * 매월 정기 과세급여에 상여 월할액(상여 ÷ 기간 월수)을 더한 금액의 매월분 전체 세액.
     */
    public static Tax bonusMonthlySpread(Table table, Params p, long bonus, long regularTaxableMonthly,
            int periodMonths, int familyCount, int childCount, Integer ratioPct) {
        if (periodMonths < 1) {
            throw new TaxInputException("BONUS_PERIOD_INVALID", "상여 지급대상기간 월수가 1 이상이어야 해요");
        }
        BigDecimal monthly = BigDecimal.valueOf(regularTaxableMonthly)
                .add(BigDecimal.valueOf(bonus).divide(BigDecimal.valueOf(periodMonths), 10, RoundingMode.DOWN));
        return monthly(table, p, monthly, familyCount, childCount, ratioPct);
    }

    // ---- 외국인근로자 단일세율(#570, docs/legal-rate-seed-sources.md #570 절) ----

    public static final String FLAT_RATE_KEY = "INCOME_TAX_FOREIGN_FLAT_RATE";
    public static final String FLAT_MAX_YEARS_KEY = "INCOME_TAX_FOREIGN_FLAT_MAX_YEARS";
    /** 값은 달력일 YYYYMMDD 정수(COUNT 단위, 그날 포함). */
    public static final String FLAT_DEADLINE_KEY = "INCOME_TAX_FOREIGN_FLAT_START_DEADLINE";

    /** 소득이 속한 날에 유효한 단일세율 기준값(부칙 제43조 등: 시행 전 발생 소득은 종전 규정이라 지급일이 아니라 귀속일로 읽는다). */
    /**
     * periodFrom 은 적용 기간 요건의 시행일(INCOME_TAX_FOREIGN_FLAT_MAX_YEARS 의 가장 이른 적용시작일, 법률 제12173호 부칙 제1조
     * 2014-01-01). 모르면 null(경과조치 판단 없이 최초 근로일을 기산일로 쓴다).
     */
    public record FlatRule(BigDecimal ratePct, int maxYears, LocalDate startDeadline, LocalDate periodFrom) {
    }

    /** legal_rate 에서 단일세율 기준값을 읽는다. 하나라도 없으면 TAX_RATE_MISSING(그 날짜의 특례 근거가 확인되지 않음). */
    public static FlatRule flatRule(Function<String, Optional<BigDecimal>> rate, LocalDate periodFrom) {
        BigDecimal deadline = need(rate, FLAT_DEADLINE_KEY);
        LocalDate day;
        try {
            day = LocalDate.parse(deadline.toBigIntegerExact().toString(), DateTimeFormatter.BASIC_ISO_DATE);
        } catch (ArithmeticException | DateTimeParseException e) {
            throw new TaxInputException("TAX_RATE_INVALID", "소득세 기준값(" + FLAT_DEADLINE_KEY + ")이 날짜(YYYYMMDD)가 아니에요");
        }
        return new FlatRule(need(rate, FLAT_RATE_KEY), need(rate, FLAT_MAX_YEARS_KEY).intValueExact(), day, periodFrom);
    }

    /**
     * 적용 기간 기산일. 기본은 국내 최초 근로일. 최초 근로일이 기간 요건 시행일(periodFrom) 전이면 법률 제12173호 부칙 제59조
     * 경과조치에 따라 국세청 「외국인 근로자 연말정산」 문답 4·5(기획재정부 소득세제과-135, 2023-02-21)대로 시행일 당시 계속
     * 근무 중이면 시행일, 그 전에 출국했다가 시행일 이후 다시 근무했으면 시행일 이후 최초 재입국 근무일(reentryWorkDate).
     */
    public static LocalDate flatPeriodStart(FlatRule rule, LocalDate firstWorkDate, LocalDate reentryWorkDate) {
        if (rule.periodFrom() == null || !firstWorkDate.isBefore(rule.periodFrom())) {
            return firstWorkDate;
        }
        return reentryWorkDate != null ? reentryWorkDate : rule.periodFrom();
    }

    /**
     * 조세특례제한법 제18조의2제2항 본문: 국내 최초 근로일이 개시 시한(그날 포함) 이전이고, 소득이 속한 과세기간이 적용 기간
     * 기산일(flatPeriodStart)부터 적용 기간(년) 이내에 끝나야 한다. 과세기간은 소득세법 제5조제1항의 1월 1일~12월 31일.
     * 적용 가능하면 null, 아니면 사유. 요건을 넘긴 신청의 처리는 국세청 해석 확인 전까지 보류(2027-01-01 저장소 주인 답) —
     * 호출자가 간이세액표로 바꾸지 않는다.
     */
    public static String flatIneligible(FlatRule rule, LocalDate firstWorkDate, LocalDate reentryWorkDate,
            LocalDate incomeDay) {
        if (firstWorkDate.isAfter(incomeDay)) {
            return "국내 최초 근로일(" + firstWorkDate + ")이 소득 귀속일(" + incomeDay + ") 뒤예요";
        }
        if (firstWorkDate.isAfter(rule.startDeadline())) {
            return "국내 최초 근로일(" + firstWorkDate + ")이 근로 개시 시한(" + rule.startDeadline() + ")을 지났어요";
        }
        LocalDate start = flatPeriodStart(rule, firstWorkDate, reentryWorkDate);
        if (start.isAfter(incomeDay)) {
            return "재입국 근무일(" + start + ")이 소득 귀속일(" + incomeDay + ") 뒤예요";
        }
        LocalDate periodEnd = LocalDate.of(incomeDay.getYear(), 12, 31);
        LocalDate lastDay = start.plusYears(rule.maxYears()).minusDays(1);
        if (periodEnd.isAfter(lastDay)) {
            return incomeDay.getYear() + "년 과세기간이 기산일(" + start + ")부터 " + rule.maxYears() + "년(" + lastDay
                    + "까지) 안에 끝나지 않아요";
        }
        return null;
    }

    /**
     * 단일세율 원천징수(조세특례제한법 제18조의2제2항·제4항). 과세표준은 같은 조 제3항에 따라 비과세를 배제한 근로소득
     * (시행령 제16조의2제5항의 비과세 유지분은 호출자가 뺀다). 세율을 곱한 뒤 국고금 관리법 제47조제1항 10원 미만 버림
     * (INCOME_TAX_TRUNCATE_UNIT), 소득세법 제86조제1호 소액부징수, 지방세법 제103조의13제1항 지방소득세(특례 적용 후 소득세 × 요율).
     */
    public static Tax foreignFlat(Params p, FlatRule rule, long base) {
        long income = truncate(BigDecimal.valueOf(base).multiply(rule.ratePct()).divide(HUNDRED), p.truncateUnit());
        boolean exempt = income < p.smallAmountExempt();
        if (exempt) {
            income = 0; // 소득세법 제86조제1호: 소액부징수
        }
        String basis = String.format("외국인근로자 단일세율 특례(조세특례제한법 제18조의2제2항) 과세표준 %,d원(비과세 배제) × %s%%",
                base, rule.ratePct().stripTrailingZeros().toPlainString()) + (exempt ? ", 소액부징수" : "")
                + ", 지방소득세 " + p.localRatePct().stripTrailingZeros().toPlainString() + "%";
        return new Tax(income, local(p, income), basis);
    }

    // ---- 내부 ----

    private static Tax monthlyBeforeExempt(Table table, Params p, BigDecimal taxable, int family, int children,
            Integer ratioPct) {
        BigDecimal base = tableTax(table, p, taxable, family);
        checkChildren(family, children);
        BigDecimal after = base.subtract(BigDecimal.valueOf(childDeduction(p, children))).max(BigDecimal.ZERO);
        long income = truncate(applyRatio(p, after, ratioPct), p.truncateUnit());
        return new Tax(income, 0, "");
    }

    // 소득세법 시행령 제194조제1항 본문: 미선택은 간이세액표 세액 그대로이므로 명시한 동일 비율과 구분하지 않는다.
    static int effectiveRatioPct(Integer ratioPct) {
        return ratioPct == null ? HUNDRED.intValueExact() : ratioPct;
    }

    /**
     * 소득세법 시행령 제194조제1항: 본문은 간이세액표 세액 그대로, 근로자가 신청한 경우에만 선택 비율을 곱한다.
     * 신청 비율은 지급일의 legal_rate 선택지에 있어야 한다.
     */
    private static BigDecimal applyRatio(Params p, BigDecimal amount, Integer ratioPct) {
        if (ratioPct == null) {
            return amount;
        }
        if (!p.ratioOptions().contains(ratioPct)) {
            throw new TaxInputException("TAX_RATIO_INVALID", "원천징수 비율 " + ratioPct + "%는 법령 선택지에 없어요");
        }
        return amount.multiply(BigDecimal.valueOf(ratioPct)).divide(HUNDRED);
    }

    /** 별표 2 제3호: 공제 자녀는 "공제대상가족 중" 자녀라 공제대상 가족 수를 넘을 수 없다. */
    private static void checkChildren(int family, int children) {
        if (children > family) {
            throw new TaxInputException("TAX_CHILD_EXCEEDS_FAMILY",
                    "자녀 수 " + children + "명이 공제대상 가족 수 " + family + "명보다 많아요");
        }
    }

    /** 별표 2 제6호 세액(자녀 공제·비율 전). 표 상한 초과는 산식. */
    static BigDecimal tableTax(Table table, Params p, BigDecimal taxable, int family) {
        if (family < 1 || family > table.maxFamily()) {
            throw new TaxInputException("TAX_FAMILY_OUT_OF_RANGE",
                    "공제대상 가족 수 " + family + "명은 간이세액표 열(1~" + table.maxFamily() + "명) 밖이에요");
        }
        List<OverTier> tiers = p.overTiers();
        if (!tiers.isEmpty() && taxable.compareTo(BigDecimal.valueOf(tiers.get(0).from())) > 0) {
            OverTier tier = tiers.get(0);
            for (OverTier t : tiers) {
                if (taxable.compareTo(BigDecimal.valueOf(t.from())) > 0) {
                    tier = t; // 하한 초과 ~ 다음 하한 이하
                }
            }
            BigDecimal top = BigDecimal.valueOf(tableRow(table, BigDecimal.valueOf(tiers.get(0).from()), family));
            BigDecimal over = taxable.subtract(BigDecimal.valueOf(tier.from()));
            if (tier.factorPct() != null) {
                over = over.multiply(tier.factorPct()).divide(HUNDRED);
            }
            return top.add(BigDecimal.valueOf(tier.add())).add(over.multiply(tier.ratePct()).divide(HUNDRED));
        }
        return BigDecimal.valueOf(tableRow(table, taxable, family));
    }

    private static long tableRow(Table table, BigDecimal taxable, int family) {
        return table.tax(taxable, family).orElseThrow(() -> new TaxInputException("TAX_TABLE_NO_ROW",
                "간이세액표에 이 월급여 구간이 없어요(표 최저 구간 미만이거나 표 데이터 없음)"));
    }

    /** 별표 2 제3호가~다목: 1명·2명 정액, 2명 초과 1명당 추가. */
    static long childDeduction(Params p, int children) {
        if (children <= 0) {
            return 0;
        }
        if (children == 1) {
            return p.childOne();
        }
        return p.childTwo() + (long) (children - 2) * p.childExtra();
    }

    private static long local(Params p, long incomeTax) {
        // 지방세법 제103조의13제1항: 소득세 × 요율. 지방회계법 제55조 본문: 10원 미만 버림.
        return truncate(BigDecimal.valueOf(incomeTax).multiply(p.localRatePct()).divide(HUNDRED),
                p.localTruncateUnit());
    }

    private static long truncate(BigDecimal v, long unit) {
        BigDecimal u = BigDecimal.valueOf(unit);
        return v.divide(u, 0, RoundingMode.DOWN).multiply(u).longValueExact();
    }
}
