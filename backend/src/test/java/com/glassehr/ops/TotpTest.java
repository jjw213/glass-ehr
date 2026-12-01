package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** TOTP(RFC 6238) 계산(#176). 정답은 RFC 6238 부록 B 의 SHA1 시험 벡터(8자리)다. */
class TotpTest {

    /** RFC 6238 부록 B 시험 키(ASCII "12345678901234567890"). */
    private static final byte[] RFC_KEY = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    private static String eight(long unixSeconds) {
        return String.format("%08d", Totp.truncated(RFC_KEY, unixSeconds / 30) % 100_000_000);
    }

    @Test
    void RFC_6238_부록_B_SHA1_시험_벡터와_같다() {
        assertThat(eight(59)).isEqualTo("94287082");
        assertThat(eight(1111111109)).isEqualTo("07081804");
        assertThat(eight(1111111111)).isEqualTo("14050471");
        assertThat(eight(1234567890)).isEqualTo("89005924");
        assertThat(eight(2000000000)).isEqualTo("69279037");
        assertThat(eight(20000000000L)).isEqualTo("65353130");
    }

    @Test
    void Base32_왕복과_6자리_코드() {
        String secret = Totp.base32(RFC_KEY);
        assertThat(secret).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertThat(Totp.base32Decode(secret)).isEqualTo(RFC_KEY);
        // 6자리는 8자리 값의 아래 6자리(앞자리 0 유지)
        assertThat(Totp.code(secret, 59 / 30)).isEqualTo("287082");
        assertThat(Totp.code(secret, 1111111109 / 30)).isEqualTo("081804");
        assertThat(Totp.newSecret()).matches("[A-Z2-7]{32}");
    }

    @Test
    void 앞뒤_한_단계까지만_받고_이미_쓴_단계는_거부한다() {
        String s = Totp.newSecret();
        long now = Totp.stepOf(1_700_000_000_000L);
        assertThat(Totp.matchStep(s, Totp.code(s, now), now, Long.MIN_VALUE)).isEqualTo(now);
        assertThat(Totp.matchStep(s, Totp.code(s, now - 1), now, Long.MIN_VALUE)).isEqualTo(now - 1);
        assertThat(Totp.matchStep(s, Totp.code(s, now + 1), now, Long.MIN_VALUE)).isEqualTo(now + 1);
        String old = Totp.code(s, now - 2);
        if (!old.equals(Totp.code(s, now - 1)) && !old.equals(Totp.code(s, now)) && !old.equals(Totp.code(s, now + 1))) {
            assertThat(Totp.matchStep(s, old, now, Long.MIN_VALUE)).isEqualTo(-1);
        }
        // 재사용: 이미 now 단계를 썼으면 같은 코드는 거부
        assertThat(Totp.matchStep(s, Totp.code(s, now), now, now)).isEqualTo(-1);
        // 형식 오류
        assertThat(Totp.matchStep(s, null, now, Long.MIN_VALUE)).isEqualTo(-1);
        assertThat(Totp.matchStep(s, "", now, Long.MIN_VALUE)).isEqualTo(-1);
        assertThat(Totp.matchStep(s, "12345", now, Long.MIN_VALUE)).isEqualTo(-1);
        assertThat(Totp.matchStep(s, "abcdef", now, Long.MIN_VALUE)).isEqualTo(-1);
    }

    @Test
    void otpauth_URI() {
        assertThat(Totp.otpauthUri("Glass HR 운영자", "ops1", "ABC"))
                .startsWith("otpauth://totp/Glass%20HR%20")
                .contains("%3Aops1?secret=ABC&issuer=Glass%20HR%20")
                .endsWith("&algorithm=SHA1&digits=6&period=30");
    }
}
