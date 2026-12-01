package com.glassehr.legalrate;

import java.time.LocalDate;

/**
 * 규모별 적용 기준 조회 실패. 기준이 없을 때 조용히 "적용함/안 함"으로 판정하지 않도록 예외로 알린다.
 */
public class LegalScopeException extends RuntimeException {

    public enum Reason {
        /** 조회일에 유효한 행이 없음 (시드 누락 또는 기간 공백) */
        NOT_FOUND,
        /** 조회일에 유효한 행이 2건 이상 (기간 겹침 데이터 오류) */
        OVERLAPPING
    }

    private final Reason reason;
    private final LegalScopeKey key;
    private final LocalDate asOfDate;

    LegalScopeException(Reason reason, LegalScopeKey key, LocalDate asOfDate, int count) {
        super("legal_scope " + reason + ": key=" + key + ", asOfDate=" + asOfDate + ", rows=" + count);
        this.reason = reason;
        this.key = key;
        this.asOfDate = asOfDate;
    }

    public Reason reason() {
        return reason;
    }

    public LegalScopeKey key() {
        return key;
    }

    public LocalDate asOfDate() {
        return asOfDate;
    }
}
