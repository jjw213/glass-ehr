package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.tenant.EnterSettingTestSupport;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 비밀번호 규칙(#255): 최소 8자(법인 설정으로 올림), UTF-8 72바이트 이하, 아이디와 같으면 거부. */
class PasswordPolicyTest {

    @Test
    void 기본_최소_8자_7자는_거부_8자는_허용() {
        assertThat(PasswordPolicy.violation("abcdef1", 8, "hr1")).contains("8자 이상");
        assertThat(PasswordPolicy.violation("abcdef12", 8, "hr1")).isNull();
    }

    @Test
    void UTF8_72바이트를_넘으면_한글이_섞여도_거부() {
        // 한글 24자 = 72바이트는 허용, 한글 24자 + 영문 1자 = 73바이트는 거부(글자 수로는 25자).
        String ko24 = "가".repeat(24);
        assertThat(ko24.getBytes(StandardCharsets.UTF_8)).hasSize(72);
        assertThat(PasswordPolicy.violation(ko24, 8, "hr1")).isNull();
        assertThat(PasswordPolicy.violation(ko24 + "a", 8, "hr1")).contains("72바이트");
        // 영문 60자 + 한글 5자 = 75바이트(65자)도 거부.
        assertThat(PasswordPolicy.violation("a".repeat(60) + "비밀번호다", 8, "hr1")).isNotNull();
        assertThat(PasswordPolicy.violation("a".repeat(72), 8, "hr1")).isNull();
        assertThat(PasswordPolicy.violation("a".repeat(73), 8, "hr1")).isNotNull();
    }

    @Test
    void 로그인_아이디와_같은_값은_거부() {
        assertThat(PasswordPolicy.violation("hr-manager", 8, "hr-manager")).isEqualTo(PasswordPolicy.SAME_AS_LOGIN_ID);
        assertThat(PasswordPolicy.violation("HR-Manager", 8, "hr-manager")).isEqualTo(PasswordPolicy.SAME_AS_LOGIN_ID);
        assertThat(PasswordPolicy.violation("hr-manager1", 8, "hr-manager")).isNull();
    }

    @Test
    void 법인_최소_길이가_10이면_9자는_거부_10자는_허용() {
        PasswordPolicy policy = new PasswordPolicy(
                EnterSettingTestSupport.defaults(Map.of(EnterSettingKey.PASSWORD_MIN_LENGTH, 10)));
        int min = policy.minLength("C001");
        assertThat(min).isEqualTo(10);
        assertThat(PasswordPolicy.violation("abcdefg12", min, "hr1")).contains("10자 이상");
        assertThat(PasswordPolicy.violation("abcdefg123", min, "hr1")).isNull();
    }

    @Test
    void 법인_설정이_없으면_최소_8자() {
        PasswordPolicy policy = new PasswordPolicy(EnterSettingTestSupport.defaults(Map.of()));
        assertThat(policy.minLength("C001")).isEqualTo(PasswordPolicy.DEFAULT_MIN_LENGTH).isEqualTo(8);
    }

    @Test
    void 법인_설정에_최소_길이_7은_저장하지_않는다() {
        EnterSettingService settings = EnterSettingTestSupport.defaults(Map.of());
        assertThatThrownBy(() -> settings.update("C001", "PASSWORD_MIN_LENGTH",
                new EnterSettingService.UpdateRequest(LocalDate.of(2027, 1, 1), BigDecimal.valueOf(7)), "admin1"))
                .isInstanceOf(EnterSettingService.SettingException.class).hasMessageContaining("8~64");
        assertThatThrownBy(() -> settings.update("C001", "PASSWORD_MIN_LENGTH",
                new EnterSettingService.UpdateRequest(LocalDate.of(2027, 1, 1), BigDecimal.valueOf(65)), "admin1"))
                .isInstanceOf(EnterSettingService.SettingException.class);
    }
}
