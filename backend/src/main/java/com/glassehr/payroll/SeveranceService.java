package com.glassehr.payroll;

import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Service;

/** 퇴직급여 법정 하한 계산(#425). 입사일 포함, 마지막 근무일 다음 날(퇴직일) 제외. */
@Service
public class SeveranceService {
    private final LegalRateService rates;

    public SeveranceService(LegalRateService rates) {
        this.rates = rates;
    }

    /** 전 직원 공통 취업규칙으로 제외가 확인된 사적 휴직만 받는다. 평균임금 제외 목록과 별개다. */
    public record ExcludedPrivateLeave(LocalDate from, LocalDate to) {}

    public record ServicePeriod(long days, boolean eligible) {}

    /** 주당 시간이 전 기간 일정한 경우. 근로자퇴직급여 보장법 제4조제1항 단서. */
    public ServicePeriod servicePeriod(LocalDate hire, LocalDate retirement, BigDecimal weeklyHours,
            List<ExcludedPrivateLeave> excluded) {
        return servicePeriodMinutes(hire, retirement, weeklyHours == null ? null
                : weeklyHours.multiply(BigDecimal.valueOf(60)), excluded);
    }

    ServicePeriod servicePeriodMinutes(LocalDate hire, LocalDate retirement, BigDecimal weeklyMinutes,
            List<ExcludedPrivateLeave> excluded) {
        if (hire == null || retirement == null || !hire.isBefore(retirement)
                || weeklyMinutes == null || weeklyMinutes.signum() < 0 || excluded == null
                || excluded.stream().anyMatch(p -> p == null || p.from() == null || p.to() == null)) {
            throw PayrollInputException.badRequest("계속근로기간과 주 소정근로시간을 확인해 주세요.");
        }
        // 남녀고용평등법 제19조제4항: 육아휴직은 근속에 산입. 사적 휴직은 고용노동부 1350 답변 1000321566.
        long days = ChronoUnit.DAYS.between(hire, retirement);
        LocalDate next = hire;
        for (var leave : excluded.stream().sorted(Comparator.comparing(ExcludedPrivateLeave::from)).toList()) {
            if (leave.from().isBefore(next) || leave.to().isBefore(leave.from()) || !leave.to().isBefore(retirement)) {
                throw PayrollInputException.badRequest("사적 휴직 기간이 겹치거나 재직 범위를 벗어났습니다.");
            }
            next = leave.to().plusDays(1);
            days -= ChronoUnit.DAYS.between(leave.from(), next);
        }
        // 민법 제160조: 역년으로 판정한다. 마지막 달에 대응일이 없으면 그 달 말일까지 근로해야 한다.
        int years = rate("SEVERANCE_MIN_SERVICE_YEARS", "YEARS", retirement).intValueExact();
        LocalDate anniversary = hire.plusYears(years);
        if (anniversary.getDayOfMonth() != hire.getDayOfMonth()) {
            anniversary = anniversary.plusDays(1);
        }
        BigDecimal minimum = rate("SEVERANCE_MIN_WEEKLY_HOURS", "HOURS", retirement);
        return new ServicePeriod(days, days >= ChronoUnit.DAYS.between(hire, anniversary)
                && weeklyMinutes.compareTo(minimum.multiply(BigDecimal.valueOf(60))) >= 0);
    }

    /** 근로기준법 제2조제1항제6호·제2항. 평균임금의 표시용 소수 일액으로 역산하지 않는다. */
    public long severance(LocalDate retirement, ServicePeriod service, AverageWageCalculator.Result wage) {
        if (!service.eligible()) {
            return 0;
        }
        if (wage == null || wage.needsReview() || wage.totalDays() <= 0 || wage.ordinaryDaily() == null
                || wage.ordinaryDaily().signum() < 0 || wage.wageTotal().signum() < 0) {
            throw PayrollInputException.badRequest("평균임금 산정 내역을 확인해 주세요.");
        }
        BigDecimal days = BigDecimal.valueOf(wage.totalDays());
        BigDecimal total = wage.wageTotal().max(wage.ordinaryDaily().multiply(days));
        return prorate(retirement, service.days(), total, days);
    }

    // 근로자퇴직급여 보장법 제8조제1항, 고용노동부 퇴직금 계산 예제 다: 일액 × 법정일수 × 재직일수 / 일할 분모.
    long prorate(LocalDate retirement, long serviceDays, BigDecimal total, BigDecimal wageDays) {
        BigDecimal statutoryDays = rate("SEVERANCE_DAYS_PER_YEAR", "DAYS", retirement);
        BigDecimal divisor = rate("SEVERANCE_PRORATION_DAYS", "DAYS", retirement);
        return minimumWon(total.multiply(statutoryDays).multiply(BigDecimal.valueOf(serviceDays)),
                wageDays.multiply(divisor));
    }

    /** 근로자퇴직급여 보장법 제20조제1항(구 제13조제1호가목). 가입자의 퇴직연도 잔여기간도 기간 임금만 사용. */
    public long contribution(LocalDate from, LocalDate to, long periodWages) {
        return contribution(from, to, periodWages, false);
    }

    /** 퇴직으로 확정된 잔여기간은 연간 부담금과 같이 최종 올림한다. 중간 납입액에는 적용하지 않는다. */
    public long contribution(LocalDate from, LocalDate to, long periodWages, boolean finalSettlement) {
        if (from == null || to == null || to.isBefore(from) || periodWages < 0) {
            throw PayrollInputException.badRequest("부담기간과 임금총액을 확인해 주세요.");
        }
        BigDecimal wages = BigDecimal.valueOf(periodWages);
        BigDecimal denominator = rate("DC_CONTRIBUTION_DENOMINATOR", "COUNT", to);
        // 근로자퇴직급여 보장법 제20조제1항: 연간 하한을 만족하는 최소 정수 원으로 마지막에 한 번 올림(#524).
        if (finalSettlement || from.plusYears(1).equals(to.plusDays(1))) {
            return minimumWon(wages, denominator);
        }
        return exactWon(wages, denominator);
    }

    private BigDecimal rate(String key, String unit, LocalDate day) {
        return rates.findEffective(key, day).filter(row -> unit.equals(row.unit()))
                .map(LegalRateRow::rateValue)
                .filter(value -> value.signum() > 0 && value.stripTrailingZeros().scale() <= 0
                        && value.compareTo(BigDecimal.valueOf(Integer.MAX_VALUE)) <= 0)
                .orElseThrow(() -> PayrollInputException.conflict("적용 가능한 퇴직급여 기준값이 없습니다. " + key));
    }

    // 확정 전 중간 납입액의 끝수 처리는 별도 확인이 필요하다.
    private static long exactWon(BigDecimal numerator, BigDecimal denominator) {
        BigDecimal[] parts = numerator.divideAndRemainder(denominator);
        if (parts[1].signum() != 0) {
            throw PayrollInputException.conflict("퇴직급여 원 미만 처리 기준 확인이 필요합니다.");
        }
        return parts[0].longValueExact();
    }

    // 근로자퇴직급여 보장법 제8조제1항·제15조·제20조제1항 하한 보장. #425 사람 결정으로 최종 원만 올림.
    private static long minimumWon(BigDecimal numerator, BigDecimal denominator) {
        try {
            return numerator.divide(denominator, 0, RoundingMode.CEILING).longValueExact();
        } catch (ArithmeticException ex) {
            throw PayrollInputException.badRequest("퇴직급여 계산 범위를 초과했습니다.");
        }
    }
}
