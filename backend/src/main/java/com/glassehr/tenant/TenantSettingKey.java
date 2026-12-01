package com.glassehr.tenant;

import java.util.Arrays;
import java.util.Optional;

/**
 * 고객사 설정 키(#172, docs/saas-design.md 3장: 로그인 잠금처럼 고객사 단위로 정하는 설정). 법정 수치가 아니라 운영 설정이다.
 * 값은 tenant 의 열({@link #column}, V056)에 두고, NULL 이면 서버 설정값(application.yml)을 기본값으로 쓴다.
 * 범위(min·max)는 입력 검증용 운영 한계이고 법령 기준이 아니다.
 */
public enum TenantSettingKey {
    /** 연속 비밀번호 실패 허용 횟수. 이 횟수가 되면 잠근다(glassehr.auth.max-failed-attempts). */
    AUTH_MAX_FAILED_ATTEMPTS("auth_max_failed_attempts", "로그인 실패 허용 횟수", "회", 3, 10),
    /** 잠금 시간(분, glassehr.auth.lock-duration). */
    AUTH_LOCK_MINUTES("auth_lock_minutes", "로그인 잠금 시간", "분", 1, 1440);

    /** tenant 열 이름. SQL 에 그대로 넣으므로 이 enum 상수에서만 온다(요청 값으로 만들지 않는다). */
    final String column;
    final String label;
    final String unit;
    final int min;
    final int max;

    TenantSettingKey(String column, String label, String unit, int min, int max) {
        this.column = column;
        this.label = label;
        this.unit = unit;
        this.min = min;
        this.max = max;
    }

    boolean inRange(long value) {
        return value >= min && value <= max;
    }

    static Optional<TenantSettingKey> parse(String name) {
        return Arrays.stream(values()).filter(k -> k.name().equals(name)).findFirst();
    }
}
