package com.glassehr.webhook;

import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 웹훅 HMAC 서명(#204). 헤더 {@value #HEADER}: {@code t=<유닉스 초>,v1=<16진수 HMAC-SHA256(비밀값, t + "." + 본문)>}.
 * 받는 쪽 검증 방법은 docs/webhook-guide.md 와 {@link #verify} 가 예제다(WebhookSignatureTest).
 */
public final class WebhookSignature {

    public static final String HEADER = "X-GlassHR-Signature";
    private static final String ALG = "HmacSHA256";

    private WebhookSignature() {
    }

    /** 서명 헤더 값. */
    public static String header(String secret, long epochSeconds, String body) {
        return "t=" + epochSeconds + ",v1=" + hmacHex(secret, epochSeconds + "." + body);
    }

    /**
     * 받는 쪽 검증 예제: 헤더의 t 가 지금과 toleranceSeconds 안이고 v1 이 같으면 참(재생 공격 방지).
     * 비교는 상수 시간({@link MessageDigest#isEqual}).
     */
    public static boolean verify(String secret, String headerValue, String body, long nowEpochSeconds,
            long toleranceSeconds) {
        if (headerValue == null || secret == null || body == null) {
            return false;
        }
        Long t = null;
        String v1 = null;
        for (String part : headerValue.split(",")) {
            String p = part.strip();
            if (p.startsWith("t=")) {
                try {
                    t = Long.parseLong(p.substring(2));
                } catch (NumberFormatException e) {
                    return false;
                }
            } else if (p.startsWith("v1=")) {
                v1 = p.substring(3);
            }
        }
        if (t == null || v1 == null || Math.abs(nowEpochSeconds - t) > toleranceSeconds) {
            return false;
        }
        byte[] expected = hmacHex(secret, t + "." + body).getBytes(StandardCharsets.US_ASCII);
        return MessageDigest.isEqual(expected, v1.getBytes(StandardCharsets.US_ASCII));
    }

    static String hmacHex(String secret, String message) {
        try {
            Mac mac = Mac.getInstance(ALG);
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), ALG));
            return HexFormat.of().formatHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException | InvalidKeyException e) {
            throw new IllegalStateException(e);
        }
    }
}
