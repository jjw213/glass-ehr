package com.glassehr.payroll;

import com.glassehr.attendance.HolidayService;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalRateUnit;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 4대보험 휴직 처리의 신청·신고 기한(#493). 일수·지정일은 legal_rate(seed/legal_rate_insurance_leave.sql)에서
 * 사유 발생일(휴직 처리 시작일) 기준으로 읽는다. 정답: tests/legal-fixtures/payroll/insurance_leave_report_deadline.csv.
 *
 * <ul>
 * <li>국민연금 납부예외: 국민연금법 제91조제1항제1호·시행령 제61조제1항·시행규칙 제41조제1항 — 사유 발생일이 속한 달의
 *     다음 달 N일(다음 달 1일을 1로 센 순번). 지정일이 휴일인 경우는 법령 데이터에 수록되지 않아 넘기지 않는다(미확인).</li>
 * <li>건강보험 납입고지 유예: 국민건강보험법 제79조제5항·시행규칙 제50조제1항 — 사유 발생일부터 N일.</li>
 * <li>고용·산재 근로자 휴직 등 신고: 고용산재보험료징수법 제16조의10제5항·시행령 제19조의7제7항·시행규칙 제16조의9제1항
 *     — 사유 발생일부터 N일.</li>
 * </ul>
 * 일 단위 기간은 행정기본법 제6조제1항·민법 제157조로 초일을 빼고(휴직은 근무일 중 발생으로 본다 — fixture 사례 기준),
 * 말일이 토요일·공휴일이면 민법 제161조로 다음 날로 넘긴다. 공휴일은 관공서의 공휴일에 관한 규정 제2조(일요일 포함)와
 * 법인 휴일 달력의 법정·대체공휴일을 쓴다.
 */
@Component
public class InsuranceLeaveReportDeadline {

    static final String NPS_ITEM = "NPS_PAYMENT_EXCEPTION_REPORT_NEXT_MONTH_DAY";
    static final String NHI_ITEM = "NHI_LEAVE_DEFERMENT_REPORT_DAYS";
    static final String EI_IA_ITEM = "EI_IA_LEAVE_REPORT_DAYS";
    /** 말일 이월을 찾을 때 볼 공휴일 범위(연휴가 이보다 길 수 없다). */
    private static final int ROLL_WINDOW_DAYS = 31;

    private final LegalRateService rates;
    private final HolidayService holidays;

    public InsuranceLeaveReportDeadline(LegalRateService rates, HolidayService holidays) {
        this.rates = rates;
        this.holidays = holidays;
    }

    public LocalDate today() {
        return holidays.today();
    }

    /** 신고 기한(그날까지 포함). 그 발생일에 적용할 법령 데이터가 없으면(수록 시작일 전 등) 비어 있다. */
    public Optional<LocalDate> deadline(String enterCd, String insurance, LocalDate occurred) {
        String item = itemOf(insurance);
        Optional<LegalRateRow> row = rates.findEffective(item, occurred);
        if (row.isEmpty()) {
            return Optional.empty();
        }
        int n = row.get().rateValue().intValueExact();
        if (NPS_ITEM.equals(item)) {
            requireUnit(row.get(), LegalRateUnit.COUNT);
            return Optional.of(nextMonthDay(occurred, n));
        }
        requireUnit(row.get(), LegalRateUnit.DAYS);
        LocalDate end = occurred.plusDays(n);
        return Optional.of(adjust(enterCd, end));
    }

    LocalDate adjust(String enterCd, LocalDate end) {
        return rollOver(end, holidays.statutoryHolidayDates(enterCd, end, end.plusDays(ROLL_WINDOW_DAYS)));
    }

    static String itemOf(String insurance) {
        return switch (insurance) {
            case "NATIONAL_PENSION" -> NPS_ITEM;
            case "HEALTH" -> NHI_ITEM;
            case "EMPLOYMENT", "INDUSTRIAL_ACCIDENT" -> EI_IA_ITEM;
            default -> throw new IllegalArgumentException("보험 종류를 알 수 없어요: " + insurance);
        };
    }

    /** 국민연금 시행규칙 제41조제1항: 사유 발생일이 속한 달의 다음 달 nth 일(다음 달 1일이 1). */
    static LocalDate nextMonthDay(LocalDate occurred, int nth) {
        return occurred.withDayOfMonth(1).plusMonths(1).plusDays(nth - 1L);
    }

    /** 민법 제161조: 말일이 토요일 또는 공휴일(일요일 포함, 관공서의 공휴일에 관한 규정 제2조)이면 그다음 날 만료. */
    static LocalDate rollOver(LocalDate end, Set<LocalDate> publicHolidays) {
        LocalDate d = end;
        while (d.getDayOfWeek() == DayOfWeek.SATURDAY || d.getDayOfWeek() == DayOfWeek.SUNDAY
                || publicHolidays.contains(d)) {
            d = d.plusDays(1);
        }
        return d;
    }

    private static void requireUnit(LegalRateRow row, String unit) {
        if (!unit.equals(row.unit())) {
            throw new IllegalStateException("legal_rate 단위가 달라요: " + row.itemCode() + " " + row.unit());
        }
    }
}
