package com.glassehr.attendance;

import com.glassehr.legalrate.LegalScope;
import com.glassehr.legalrate.LegalScopeKey;
import java.time.LocalDate;
import java.util.Objects;
import org.springframework.stereotype.Component;

/**
 * 근로기준법 제55조 제2항(관공서 공휴일을 유급휴일로 보장)이 그 날짜에 그 법인(사업)에 적용되는지 판정한다.
 *
 * <p>제55조 제2항은 법률 제15513호 부칙 제1조제4항에 따라 상시근로자 수별로 시행일이 다르다. 적용 최소 상시근로자 수와
 * 시행일은 규모별 법령 적용 기준표 legal_scope {@link LegalScopeKey#PUBLIC_HOLIDAY_PAID}(#170)에서 읽고,
 * 그 법인의 그 날짜 상시근로자 수(법인 설정, #131·#171)와 비교한다({@link LegalScope#applies}).
 * 기준이 없으면 {@link com.glassehr.legalrate.LegalScopeException}, 상시근로자 수가 없으면
 * {@link com.glassehr.tenant.EnterSettingMissingException} — 둘 다 409, 기본값으로 유급 판정을 하지 않는다.
 */
@Component
public class PublicHolidayPaidRule {

    private final LegalScope scope;

    public PublicHolidayPaidRule(LegalScope scope) {
        this.scope = scope;
    }

    /** 근로기준법 제55조 제2항·부칙: 그 날짜에 그 법인에 공휴일 유급휴일 보장이 적용되면 true. */
    public boolean appliesOn(String enterCd, LocalDate date) {
        Objects.requireNonNull(date, "date");
        return scope.applies(LegalScopeKey.PUBLIC_HOLIDAY_PAID, enterCd, date);
    }
}
