package com.glassehr.tenant;

import static org.mockito.Mockito.mock;

import java.time.Clock;
import java.util.EnumMap;
import java.util.Map;

/** 단위 테스트용: 법인 값이 하나도 없고 기본값만 있는 설정 서비스(#131). */
public final class EnterSettingTestSupport {

    private EnterSettingTestSupport() {
    }

    /** 주어진 키는 그 값, 나머지 키는 application.yml 기본값과 같은 값. 상시근로자 수는 기본값이 없다(#171). */
    public static EnterSettingService defaults(Map<EnterSettingKey, Integer> values) {
        return withRepo(mock(EnterSettingRepository.class), values);
    }

    /** 법인 값은 주어진 (mock) 저장소에서 읽고, 없으면 기본값(#172: 법인마다 다른 값 테스트용). */
    public static EnterSettingService withRepo(EnterSettingRepository repo, Map<EnterSettingKey, Integer> values) {
        Map<EnterSettingKey, Integer> m = new EnumMap<>(EnterSettingKey.class);
        m.put(EnterSettingKey.CONTRACT_EXPIRY_ALERT_DAYS, 30);
        m.put(EnterSettingKey.CONTRACT_FIXED_TERM_LIMIT_ALERT_DAYS, 30);
        m.put(EnterSettingKey.AGREEMENT_EXPIRY_ALERT_DAYS, 30);
        m.put(EnterSettingKey.WEEKLY_HOURS_WARN_REMAIN_MINUTES, 240);
        m.put(EnterSettingKey.APPOINTMENT_CANCEL_REASON_REQUIRED, 1);
        m.put(EnterSettingKey.AGREEMENT_MAX_FILE_MB, 10);
        m.put(EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD, 0);
        m.put(EnterSettingKey.OVERTIME_COMP_EMP_CHOICE, 0);
        m.put(EnterSettingKey.COMP_LEAVE_VALID_DAYS, 365);
        m.put(EnterSettingKey.PASSWORD_MIN_LENGTH, 8);
        m.put(EnterSettingKey.CONTRACT_EDELIVERY_REMIND_MAX, 3);
        m.put(EnterSettingKey.WEEK_START_DAY, 1);
        m.put(EnterSettingKey.WEEK_START_TRANSITION, 0);
        m.put(EnterSettingKey.OVERTIME_REQUEST_TIMING, 0);
        m.put(EnterSettingKey.OVERTIME_POST_DEADLINE_DAYS, 7);
        m.put(EnterSettingKey.OVERTIME_POST_NO_RECORD, 0);
        m.put(EnterSettingKey.OVERTIME_POST_APPROVAL_LINE, 0);
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_PUNCH_CONFLICT, 0);
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_OVERTIME_APPROVAL, 0);
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_DEEMED, 0);
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_DEDUCT, 0);
        m.put(EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_SHORTAGE, 0);
        m.putAll(values);
        // 기본 mock 저장소는 findEffective 에 Optional.empty() 를 돌려준다 = 법인 값 없음 → 기본값.
        return new EnterSettingService(repo, m, Clock.systemUTC());
    }
}
