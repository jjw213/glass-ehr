package com.glassehr.auth;

import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;

/**
 * 고객사 계정 비밀번호 규칙 한 곳(#255, 저장소 주인 결정 2026-12-07). 법정 수치가 아니라 운영 규칙이다.
 * <ul>
 *   <li>최소 길이: 법인 설정 {@link EnterSettingKey#PASSWORD_MIN_LENGTH}(8~64, 없으면 기본 8). 법인이 없는 곳(체험 신청,
 *       새 법인의 첫 관리자)은 {@link #DEFAULT_MIN_LENGTH}.</li>
 *   <li>최대: UTF-8 {@link #MAX_BYTES}바이트. BCrypt 는 앞 72바이트만 쓰고, Spring Security 6.3+ 는 그보다 길면 해시를
 *       거부(IllegalArgumentException → 500)하므로 글자 수가 아니라 바이트로 센다(한글은 글자당 3바이트).</li>
 *   <li>로그인 아이디와 같은 값은 받지 않는다. 현재 비밀번호와 같은 값은 변경 서비스가 해시로 비교해 거부한다.</li>
 * </ul>
 * 운영자 계정(ops, 12자 이상)은 고객사 계정이 아니라 따로 둔다(OpsAccountService).
 */
@Component
public class PasswordPolicy {

    /** 최소 길이 기본값이자 법인 설정의 하한. 이보다 낮게 저장할 수 없다(EnterSettingKey 범위). */
    public static final int DEFAULT_MIN_LENGTH = 8;
    /** BCrypt 입력 한도(바이트). */
    public static final int MAX_BYTES = 72;
    public static final String SAME_AS_CURRENT = "현재 비밀번호와 다른 비밀번호를 입력해 주세요";
    public static final String SAME_AS_LOGIN_ID = "아이디와 같은 비밀번호는 쓸 수 없어요";

    private final EnterSettingService settings;

    public PasswordPolicy(EnterSettingService settings) {
        this.settings = settings;
    }

    /** 그 법인에 오늘 적용되는 최소 길이. */
    public int minLength(String enterCd) {
        return settings.valueToday(enterCd, EnterSettingKey.PASSWORD_MIN_LENGTH);
    }

    /**
     * 규칙에 맞지 않으면 화면에 그대로 보여 줄 안내 문구, 맞으면 null.
     *
     * @param minLength 최소 글자 수(유니코드 코드포인트 기준)
     * @param loginId   그 비밀번호를 쓸 로그인 아이디(null 이면 비교하지 않음)
     */
    public static String violation(String password, int minLength, String loginId) {
        if (password == null || password.codePointCount(0, password.length()) < minLength
                || password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return ruleText(minLength) + "로 입력해 주세요";
        }
        if (loginId != null && password.equalsIgnoreCase(loginId.strip())) {
            return SAME_AS_LOGIN_ID;
        }
        return null;
    }

    /** 규칙 안내("비밀번호는 8자 이상, 72바이트(영문·숫자 72자, 한글 24자) 이하"). */
    public static String ruleText(int minLength) {
        return "비밀번호는 " + minLength + "자 이상, " + MAX_BYTES + "바이트(영문·숫자 " + MAX_BYTES + "자, 한글 "
                + (MAX_BYTES / 3) + "자) 이하";
    }
}
