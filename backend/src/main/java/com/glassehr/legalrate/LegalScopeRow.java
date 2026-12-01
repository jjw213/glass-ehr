package com.glassehr.legalrate;

import java.time.LocalDate;
import java.util.Objects;

/**
 * legal_scope 한 행. 기간은 {@code [effectiveFrom, effectiveTo)}이며 {@code effectiveTo == null}이면 종료일 미정이다.
 * 상시근로자 수가 {@code minHeadcount} 이상인 사업(법인)에 그 기간 동안 조항이 적용된다.
 */
public record LegalScopeRow(
        String scopeKey,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        int minHeadcount,
        String lawName,
        String lawArticle,
        String legalBasis,
        String sourceUrl) {

    public LegalScopeRow {
        Objects.requireNonNull(scopeKey, "scopeKey");
        Objects.requireNonNull(effectiveFrom, "effectiveFrom");
    }

    /** 조회일이 이 행의 반개구간 {@code [effectiveFrom, effectiveTo)}에 들어가는지. */
    public boolean isEffectiveOn(LocalDate asOfDate) {
        Objects.requireNonNull(asOfDate, "asOfDate");
        return !asOfDate.isBefore(effectiveFrom)
                && (effectiveTo == null || asOfDate.isBefore(effectiveTo));
    }
}
