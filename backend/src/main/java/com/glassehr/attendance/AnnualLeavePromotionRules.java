package com.glassehr.attendance;

import java.time.LocalDate;
import java.util.Objects;

/**
 * 연차 유급휴가 사용 촉진 통지 기한 계산(근로기준법 제61조). 순수 함수. 기준값은 {@link Rates}(legal_rate)에서 받는다.
 *
 * <p>근거(law.go.kr 현행 조문 확인 2026-12-09, 근로기준법 제61조, 법률 제17185호 부칙 제1조·제2조):
 * <ul>
 *   <li>제61조 제1항 제1호: 사용기간이 끝나기 {@code ANNUAL_LEAVE_PROMO_1ST_BEFORE_MONTHS}개월 전을 기준으로
 *       {@code ANNUAL_LEAVE_PROMO_1ST_WINDOW_DAYS}일 이내에 미사용 일수를 알려 사용 시기를 정해 통보하도록 서면 촉구.</li>
 *   <li>제61조 제1항 제2호·제2항 제2호: 근로자가 촉구를 받은 때부터 {@code ANNUAL_LEAVE_PROMO_EMPLOYEE_REPLY_DAYS}일 이내에
 *       통보하지 않으면 사용기간이 끝나기 {@code ANNUAL_LEAVE_PROMO_2ND_BEFORE_MONTHS}개월 전까지 사용 시기를 정해 서면 통보.</li>
 *   <li>제61조 제2항(계속근로 1년 미만, 제60조 제2항 발생분): 최초 1년이 끝나기 {@code ANNUAL_LEAVE_PROMO_U1Y_1ST_BEFORE_MONTHS}개월
 *       전 기준 10일 이내 촉구, {@code ANNUAL_LEAVE_PROMO_U1Y_2ND_BEFORE_MONTHS}개월 전까지 지정 통보. 다만 촉구 후 발생한 휴가는
 *       {@code ANNUAL_LEAVE_PROMO_U1Y_1ST_LATE_BEFORE_MONTHS}개월 전 기준 {@code ANNUAL_LEAVE_PROMO_U1Y_1ST_LATE_WINDOW_DAYS}일 이내 촉구,
 *       {@code ANNUAL_LEAVE_PROMO_U1Y_2ND_LATE_BEFORE_DAYS}일 전까지 지정 통보(각 호 단서).</li>
 *   <li>부칙 제2조: 제61조 제2항은 2020-03-31 이후 발생한 휴가부터. U1Y 기준값의 적용시작일이 곧 그 경계라
 *       그 전 발생분은 값이 없어 촉진 대상이 아니다({@link AnnualLeavePromotionLegalRates}).</li>
 * </ul>
 *
 * <p>기간 계산(tests/legal-fixtures/README.md 연차 사용 촉진 계약, 민법 제157조·제159조·제160조):
 * "끝나기 N개월 전"은 사용기간 마지막 날 다음 날(소멸일)에서 역으로 N개월(대응일이 없으면 그 달 말일, 제160조 제3항).
 * "기준으로 10일 이내"는 기준일을 첫째 날로 포함한다. "N개월(N일) 전까지"는 그 기준일 전날까지다.
 * 근로자 회신 10일은 통지를 받은 날을 빼고 다음 날부터 세어(제157조 본문) 열째 날 말일에 끝난다(제159조).
 */
public final class AnnualLeavePromotionRules {

    private AnnualLeavePromotionRules() {
    }

    /** 근로자 구분(fixture 열 {@code 근로자구분}). */
    public enum WorkerType { ONE_YEAR_OR_MORE, UNDER_ONE_YEAR }

    /**
     * 기한 규칙 묶음. {@code UNDER_ONE_YEAR_LATE}는 제61조 제2항 각 호 단서(최초 촉구 후 발생한 1년 미만 발생분).
     */
    public enum Track { ONE_YEAR_OR_MORE, UNDER_ONE_YEAR, UNDER_ONE_YEAR_LATE }

    /**
     * 한 트랙의 기준값. 2차 기한은 개월({@code secondBeforeMonths}) 또는 일({@code secondBeforeDays}) 중 하나만 쓴다.
     */
    public record Rates(int firstBeforeMonths, int firstWindowDays, int replyDays,
                        Integer secondBeforeMonths, Integer secondBeforeDays) {
        public Rates {
            if (firstBeforeMonths <= 0 || firstWindowDays <= 0 || replyDays <= 0
                    || (secondBeforeMonths == null) == (secondBeforeDays == null)
                    || (secondBeforeMonths != null && secondBeforeMonths <= 0)
                    || (secondBeforeDays != null && secondBeforeDays <= 0)) {
                throw new IllegalArgumentException("연차 사용 촉진 기준값이 올바르지 않아요: " + this);
            }
        }
    }

    /** 통지 기한. 날짜는 모두 양끝 포함. */
    public record Schedule(Track track, LocalDate useEndDate, LocalDate firstNoticeFrom, LocalDate firstNoticeTo,
                           LocalDate secondNoticeDeadline, int replyDays) {
        public Schedule {
            Objects.requireNonNull(track, "track");
            Objects.requireNonNull(useEndDate, "useEndDate");
            Objects.requireNonNull(firstNoticeFrom, "firstNoticeFrom");
            Objects.requireNonNull(firstNoticeTo, "firstNoticeTo");
            Objects.requireNonNull(secondNoticeDeadline, "secondNoticeDeadline");
        }

        /**
         * 근로자의 사용 시기 통보 마감일. 받은 날 불산입(민법 제157조), 열째 날 말일 만료(제159조).
         * 근로기준법 제61조 제1항 제2호: "촉구를 받은 때부터 10일 이내".
         */
        public LocalDate replyDeadline(LocalDate receivedDate) {
            Objects.requireNonNull(receivedDate, "receivedDate");
            return receivedDate.plusDays(replyDays);
        }
    }

    /** 소멸일(사용기간 마지막 날 다음 날)에서 역으로 N개월. 대응일이 없으면 그 달 말일(민법 제160조 제3항). */
    static LocalDate monthsBeforeExpiry(LocalDate useEndDate, int months) {
        return useEndDate.plusDays(1).minusMonths(months);
    }

    /**
     * 기한 계산.
     *
     * @param useEndDate 사용기간 마지막 날(소멸일 전날, annual_leave_ledger.last_usable_date)
     */
    public static Schedule schedule(Track track, LocalDate useEndDate, Rates rates) {
        Objects.requireNonNull(track, "track");
        Objects.requireNonNull(useEndDate, "useEndDate");
        Objects.requireNonNull(rates, "rates");
        LocalDate expiry = useEndDate.plusDays(1);
        // 제61조 제1항 제1호·제2항 제1호: "N개월 전을 기준으로 M일 이내" — 기준일 포함 M일
        LocalDate firstFrom = monthsBeforeExpiry(useEndDate, rates.firstBeforeMonths());
        LocalDate firstTo = firstFrom.plusDays(rates.firstWindowDays() - 1L);
        // 제61조 제1항 제2호·제2항 제2호: "N개월(N일) 전까지" — 그 기준일 전날까지
        LocalDate secondBase = rates.secondBeforeMonths() != null
                ? expiry.minusMonths(rates.secondBeforeMonths())
                : expiry.minusDays(rates.secondBeforeDays());
        return new Schedule(track, useEndDate, firstFrom, firstTo, secondBase.minusDays(1), rates.replyDays());
    }

    /**
     * 1년 미만 발생분이 최초 촉구 후 발생한 것(제61조 제2항 각 호 단서)인지. 최초 촉구 가능 기간 시작일 다음 날 이후에 발생하면
     * 촉구 후 발생분으로 본다(촉구 기간 시작일에 발생한 분은 그 촉구에 포함할 수 있다 — legal-fixtures 9일·2일 사례).
     */
    public static boolean isLateAccrual(LocalDate grantDate, LocalDate useEndDate, int u1yFirstBeforeMonths) {
        return grantDate.isAfter(monthsBeforeExpiry(useEndDate, u1yFirstBeforeMonths));
    }
}
