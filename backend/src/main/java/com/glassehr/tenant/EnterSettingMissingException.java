package com.glassehr.tenant;

import java.time.LocalDate;

/**
 * 기본값이 없는 법인 설정(상시근로자 수, #171)이 그 날짜에 등록되어 있지 않다. 기본값으로 판정하지 않고 409 로 막는다.
 */
public class EnterSettingMissingException extends RuntimeException {

    private final EnterSettingKey key;
    private final LocalDate date;

    EnterSettingMissingException(EnterSettingKey key, LocalDate date) {
        super(key.label + "이(가) " + date + " 기준으로 등록되어 있지 않아 판정할 수 없어요. 회사 설정에서 적용 시작일이 "
                + date + " 또는 그 전인 " + key.label + "을(를) 등록해 주세요");
        this.key = key;
        this.date = date;
    }

    public EnterSettingKey key() {
        return key;
    }

    public LocalDate date() {
        return date;
    }
}
