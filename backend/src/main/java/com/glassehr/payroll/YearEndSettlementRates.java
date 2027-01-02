package com.glassehr.payroll;

import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalRateUnit;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.springframework.stereotype.Component;

/**
 * 연말정산 기준판 조회(#562, docs/year-end-settlement-design.md 0번).
 *
 * <p>귀속연도별 공제 요건·한도·세율(YE_* 항목)은 코드에 쓰지 않고 legal_rate 에서 읽는다
 * (seed/legal_rate_year_end_2026.sql, 출처는 docs/legal-rate-seed-sources.md). 연도마다 코드를 복제하지 않고
 * 귀속연도의 과세기간 종료일을 조회일로 써서 그 해 기준판을 고른다. 값이 없거나 단위가 다르면
 * {@link com.glassehr.legalrate.LegalRateException}, 단위가 다르면 {@link IllegalStateException}
 * — 다른 연도 값이나 기본값으로 대신하지 않는다.
 */
@Component
public class YearEndSettlementRates {

    private final LegalRateService legalRates;

    public YearEndSettlementRates(LegalRateService legalRates) {
        this.legalRates = legalRates;
    }

    /**
     * 소득세법 제5조제1항: 과세기간은 1월 1일부터 12월 31일까지. 연말정산(제137조제1항)은 그 해 과세기간의
     * 근로소득을 정산하므로 기준판 조회일은 귀속연도 12월 31일이다(중도 퇴사자도 같은 귀속연도 기준판).
     */
    public static LocalDate basisDate(int attributionYear) {
        return LocalDate.of(attributionYear, 12, 31);
    }

    /** 귀속연도 기준판 한 행. 단위 검사 없이 행 그대로. */
    public LegalRateRow row(String itemCode, int attributionYear) {
        return legalRates.getEffective(itemCode, basisDate(attributionYear));
    }

    /** 원 단위 금액(WON) 기준값. 금액은 정수 원만 허용한다. */
    public long won(String itemCode, int attributionYear) {
        return checked(itemCode, attributionYear, LegalRateUnit.WON).rateValue().longValueExact();
    }

    /** 퍼센트(PERCENT) 기준값. 비율이 필요하면 {@link LegalRateRow#toRatio()}와 같이 소수점만 옮긴다. */
    public BigDecimal percent(String itemCode, int attributionYear) {
        return checked(itemCode, attributionYear, LegalRateUnit.PERCENT).rateValue();
    }

    /** 나이·인원·월수·연수 같은 개수(COUNT) 기준값. */
    public int count(String itemCode, int attributionYear) {
        return checked(itemCode, attributionYear, LegalRateUnit.COUNT).rateValue().intValueExact();
    }

    /**
     * 소득세법 제137조제4항: 연말정산 추가 납부세액이 YE_INSTALLMENT_MIN_ADDITIONAL_TAX_WON 을 <b>초과</b>하면
     * 다음 해 2월~4월(YE_INSTALLMENT_MAX_MONTHS 개월) 급여에서 나누어 원천징수할 수 있다. 같거나 적으면 대상 아님.
     * 환급·0원도 대상 아님.
     */
    public boolean installmentEligible(int attributionYear, long additionalTaxWon) {
        return additionalTaxWon > won("YE_INSTALLMENT_MIN_ADDITIONAL_TAX_WON", attributionYear);
    }

    /** 소득세법 제137조제4항: 분납할 수 있는 최대 월수. */
    public int installmentMaxMonths(int attributionYear) {
        return count("YE_INSTALLMENT_MAX_MONTHS", attributionYear);
    }

    private LegalRateRow checked(String itemCode, int attributionYear, String unit) {
        LocalDate asOf = basisDate(attributionYear);
        LegalRateRow row = legalRates.getEffective(itemCode, asOf);
        if (!unit.equals(row.unit())) {
            throw new IllegalStateException("연말정산 기준값 단위가 달라요: itemCode=" + itemCode + ", asOfDate=" + asOf
                    + ", 기대=" + unit + ", 실제=" + row.unit());
        }
        return row;
    }
}
