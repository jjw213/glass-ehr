package com.glassehr.legalrate;

/**
 * 규모별 법령 적용 기준표(legal_scope, V055)의 조항 키. 로직이 "이 조항이 이 법인에 적용되는가"를 묻는 단위다.
 * 키 목록은 V055 의 legal_scope_item 등록과 같아야 한다(LegalScopeKeyRegistrationTest).
 * 적용 최소 상시근로자 수·시행일·근거 조문은 코드에 두지 않고 legal_scope 행에서 읽는다.
 */
public enum LegalScopeKey {
    OVERTIME_PREMIUM,
    ANNUAL_LEAVE,
    DISMISSAL_JUSTIFICATION,
    DISMISSAL_WRITTEN_NOTICE,
    PUBLIC_HOLIDAY_PAID,
    WEEKLY_OVERTIME_LIMIT,
    RECRUITMENT_PROCEDURE
}
