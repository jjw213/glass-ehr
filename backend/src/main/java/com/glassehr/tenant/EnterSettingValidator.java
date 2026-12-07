package com.glassehr.tenant;

import java.time.LocalDate;

/**
 * 법인 설정 값을 저장하기 전에 법령 요건을 확인하는 검사(#161). 예: 기본 보상 방식을 보상휴가로 바꾸려면
 * 근로기준법 제57조의 서면합의가 있어야 한다. 허용하지 않으면 {@link EnterSettingService.SettingException}(422 등)을 던진다.
 */
public interface EnterSettingValidator {

    void validate(String enterCd, EnterSettingKey key, LocalDate effectiveFrom, int value);
}
