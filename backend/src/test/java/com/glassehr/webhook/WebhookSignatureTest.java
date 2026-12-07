package com.glassehr.webhook;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 웹훅 서명 검증 예제(#204). 받는 쪽은 {@link WebhookSignature#verify} 와 같은 순서로 검증한다(docs/webhook-guide.md).
 */
class WebhookSignatureTest {

    private static final String SECRET = "whsec_test-only-secret";
    private static final String BODY = "{\"id\":\"e1\",\"type\":\"employee.updated\",\"data\":{\"id\":7,\"empId\":7,"
            + "\"changedFields\":[\"address\"]}}";
    private static final long T = 1_796_259_600L;

    @Test
    void 서명_헤더는_t와_v1_HMAC_SHA256_16진수다() {
        String header = WebhookSignature.header(SECRET, T, BODY);
        assertThat(header).matches("t=1796259600,v1=[0-9a-f]{64}");
        assertThat(header).endsWith(WebhookSignature.hmacHex(SECRET, T + "." + BODY));
    }

    @Test
    void HMAC_SHA256_표준_벡터와_같다() {
        // RFC 4231 테스트 케이스 2
        assertThat(WebhookSignature.hmacHex("Jefe", "what do ya want for nothing?"))
                .isEqualTo("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843");
    }

    @Test
    void 받는_쪽_검증_예제() {
        String header = WebhookSignature.header(SECRET, T, BODY);
        // 같은 비밀값·본문, 허용 시간(5분) 안이면 통과
        assertThat(WebhookSignature.verify(SECRET, header, BODY, T + 60, 300)).isTrue();
        // 본문이 바뀌면 실패
        assertThat(WebhookSignature.verify(SECRET, header, BODY.replace("address", "name"), T, 300)).isFalse();
        // 다른 비밀값이면 실패
        assertThat(WebhookSignature.verify("whsec_other", header, BODY, T, 300)).isFalse();
        // 허용 시간을 넘기면(재생 공격) 실패
        assertThat(WebhookSignature.verify(SECRET, header, BODY, T + 301, 300)).isFalse();
        // 형식이 틀리면 실패
        assertThat(WebhookSignature.verify(SECRET, "v1=abc", BODY, T, 300)).isFalse();
        assertThat(WebhookSignature.verify(SECRET, "t=x,v1=abc", BODY, T, 300)).isFalse();
        assertThat(WebhookSignature.verify(SECRET, null, BODY, T, 300)).isFalse();
    }
}
