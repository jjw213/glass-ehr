package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeavePromotionRules.Rates;
import com.glassehr.attendance.AnnualLeavePromotionRules.Track;
import com.glassehr.legalrate.LegalRateItem;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 연차 사용 촉진 기준값(근로기준법 제61조)을 legal_rate 에서 발생일 기준으로 읽는다(docs/legal-rate-design.md 조회 계약).
 * 값이 없으면 {@link com.glassehr.legalrate.LegalRateException} — 기본값을 쓰지 않는다.
 *
 * <p>1년 미만 트랙(제61조 제2항)은 법률 제17185호 부칙 제2조에 따라 2020-03-31 이후 발생한 휴가에만 적용된다.
 * 시드는 그 항목 값을 이 날부터 넣으므로, 발생일이 그 항목의 최초 적용시작일보다 앞서면 촉진 대상이 아니다(빈 값).
 */
@Component
public class AnnualLeavePromotionLegalRates {

    private final LegalRateService legalRates;

    public AnnualLeavePromotionLegalRates(LegalRateService legalRates) {
        this.legalRates = legalRates;
    }

    /** 1년 미만 트랙 규정이 그 발생일에 시행 중인지(부칙 제2조). */
    public boolean underOneYearApplies(LocalDate grantDate) {
        Objects.requireNonNull(grantDate, "grantDate");
        return legalRates.firstEffectiveFrom(LegalRateItem.ANNUAL_LEAVE_PROMO_U1Y_1ST_BEFORE_MONTHS.code())
                .map(from -> !grantDate.isBefore(from))
                .orElse(false);
    }

    /** 1년 미만 발생분의 최초 촉구 기준 개월(촉구 후 발생분 구분용, 제61조 제2항 제1호). */
    public int underOneYearFirstBeforeMonths(LocalDate grantDate) {
        return whole(LegalRateItem.ANNUAL_LEAVE_PROMO_U1Y_1ST_BEFORE_MONTHS, grantDate);
    }

    /**
     * 트랙의 기준값. 1년 미만 트랙인데 발생일에 제61조 제2항이 시행 전이면 빈 값.
     *
     * @param grantDate 발생일(묶음의 가장 이른 발생일)
     */
    public Optional<Rates> ratesFor(Track track, LocalDate grantDate) {
        Objects.requireNonNull(track, "track");
        Objects.requireNonNull(grantDate, "grantDate");
        // 근로기준법 제61조 제1항 제2호·제2항 제2호: 촉구를 받은 때부터 10일 이내 근로자 통보
        int reply = whole(LegalRateItem.ANNUAL_LEAVE_PROMO_EMPLOYEE_REPLY_DAYS, grantDate);
        return switch (track) {
            // 제61조 제1항 제1호·제2호: 6개월 전 기준 10일 이내 촉구, 2개월 전까지 지정 통보
            case ONE_YEAR_OR_MORE -> Optional.of(new Rates(
                    whole(LegalRateItem.ANNUAL_LEAVE_PROMO_1ST_BEFORE_MONTHS, grantDate),
                    whole(LegalRateItem.ANNUAL_LEAVE_PROMO_1ST_WINDOW_DAYS, grantDate), reply,
                    whole(LegalRateItem.ANNUAL_LEAVE_PROMO_2ND_BEFORE_MONTHS, grantDate), null));
            // 제61조 제2항 제1호 본문(3개월 전 기준 10일 이내)·제2호 본문(1개월 전까지)
            case UNDER_ONE_YEAR -> underOneYearApplies(grantDate) ? Optional.of(new Rates(
                    underOneYearFirstBeforeMonths(grantDate),
                    whole(LegalRateItem.ANNUAL_LEAVE_PROMO_1ST_WINDOW_DAYS, grantDate), reply,
                    whole(LegalRateItem.ANNUAL_LEAVE_PROMO_U1Y_2ND_BEFORE_MONTHS, grantDate), null))
                    : Optional.empty();
            // 제61조 제2항 제1호 단서(1개월 전 기준 5일 이내)·제2호 단서(10일 전까지)
            case UNDER_ONE_YEAR_LATE -> underOneYearApplies(grantDate) ? Optional.of(new Rates(
                    whole(LegalRateItem.ANNUAL_LEAVE_PROMO_U1Y_1ST_LATE_BEFORE_MONTHS, grantDate),
                    whole(LegalRateItem.ANNUAL_LEAVE_PROMO_U1Y_1ST_LATE_WINDOW_DAYS, grantDate), reply,
                    null, whole(LegalRateItem.ANNUAL_LEAVE_PROMO_U1Y_2ND_LATE_BEFORE_DAYS, grantDate)))
                    : Optional.empty();
        };
    }

    /**
     * 발생분 하나의 트랙. 1년 미만 발생분이 제61조 제2항 시행 전에 생겼으면 빈 값(촉진 대상 아님, 부칙 제2조).
     *
     * @param useEndDate 사용기간 마지막 날
     */
    public Optional<Track> trackOf(AnnualLeavePromotionRules.WorkerType type, LocalDate grantDate, LocalDate useEndDate) {
        Objects.requireNonNull(type, "type");
        if (type == AnnualLeavePromotionRules.WorkerType.ONE_YEAR_OR_MORE) {
            return Optional.of(Track.ONE_YEAR_OR_MORE);
        }
        if (!underOneYearApplies(grantDate)) {
            return Optional.empty();
        }
        // 제61조 제2항 각 호 단서: 최초 촉구 후 발생한 휴가
        return Optional.of(AnnualLeavePromotionRules.isLateAccrual(grantDate, useEndDate,
                underOneYearFirstBeforeMonths(grantDate)) ? Track.UNDER_ONE_YEAR_LATE : Track.UNDER_ONE_YEAR);
    }

    /**
     * 한 묶음(같은 사용기간·트랙)의 통지 기한. 트랙은 마지막 발생일로 정하고 기준값은 첫 발생일 기준으로 읽는다.
     * 촉진 대상이 아니면 빈 값.
     */
    public Optional<AnnualLeavePromotionRules.Schedule> schedule(AnnualLeavePromotionRules.WorkerType type,
            LocalDate firstGrantDate, LocalDate lastGrantDate, LocalDate useEndDate) {
        return trackOf(type, lastGrantDate, useEndDate).flatMap(track -> scheduleOf(track, firstGrantDate, useEndDate));
    }

    /** 트랙을 이미 아는 묶음의 통지 기한. 기준값은 grantDate(첫 발생일) 기준. */
    public Optional<AnnualLeavePromotionRules.Schedule> scheduleOf(Track track, LocalDate grantDate,
            LocalDate useEndDate) {
        return ratesFor(track, grantDate).map(r -> AnnualLeavePromotionRules.schedule(track, useEndDate, r));
    }

    private int whole(LegalRateItem item, LocalDate date) {
        LegalRateRow row = legalRates.getEffective(item, date);
        try {
            return row.rateValue().intValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalStateException("기준값은 정수여야 해요: " + row.itemCode() + " " + row.effectiveFrom());
        }
    }
}
