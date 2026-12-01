package com.glassehr.ops;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * TOTP(RFC 6238, HMAC-SHA1·30초·6자리) — 운영자 로그인 2단계 인증(#176). 인증 앱(Google Authenticator 등) 기본값과 같다.
 * 비밀키는 Base32(RFC 4648, 패딩 없음) 문자열로 저장·전달한다.
 */
public final class Totp {

    /** 시간 단계(초). */
    static final int STEP_SECONDS = 30;
    private static final int DIGITS = 6;
    private static final int MOD = 1_000_000;
    /** 비밀키 길이(바이트). RFC 4226 권장 160비트. Base32 로 32자. */
    private static final int SECRET_BYTES = 20;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    private static final SecureRandom RANDOM = new SecureRandom();

    private Totp() {
    }

    /** 새 무작위 비밀키(Base32 32자). */
    public static String newSecret() {
        byte[] b = new byte[SECRET_BYTES];
        RANDOM.nextBytes(b);
        return base32(b);
    }

    /** 유닉스 시각(밀리초)의 시간 단계. */
    public static long stepOf(long epochMillis) {
        return Math.floorDiv(epochMillis / 1000L, STEP_SECONDS);
    }

    /** 그 시간 단계의 6자리 코드(앞자리 0 포함). */
    public static String code(String base32Secret, long step) {
        return String.format("%0" + DIGITS + "d", truncated(base32Decode(base32Secret), step) % MOD);
    }

    /** RFC 4226 5.3 동적 잘라내기 결과(31비트). 자릿수를 바꾼 RFC 시험 벡터 확인용으로 패키지 공개. */
    static int truncated(byte[] key, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int off = h[h.length - 1] & 0x0f;
            return ((h[off] & 0x7f) << 24) | ((h[off + 1] & 0xff) << 16) | ((h[off + 2] & 0xff) << 8) | (h[off + 3] & 0xff);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA1 을 쓸 수 없어요", e);
        }
    }

    /**
     * 코드가 맞는 시간 단계. 시계 차이를 위해 앞뒤 한 단계까지 받는다. 맞지 않거나 형식이 틀리면 -1.
     * {@code afterStep} 이하 단계는 이미 쓴 코드라 받지 않는다(재사용 방지).
     */
    public static long matchStep(String base32Secret, String code, long nowStep, long afterStep) {
        if (code == null || !code.matches("\\d{" + DIGITS + "}")) {
            return -1;
        }
        for (long s = nowStep - 1; s <= nowStep + 1; s++) {
            if (s > afterStep && java.security.MessageDigest.isEqual(code(base32Secret, s).getBytes(),
                    code.getBytes())) {
                return s;
            }
        }
        return -1;
    }

    /** 인증 앱 등록용 otpauth URI(Key Uri Format). */
    public static String otpauthUri(String issuer, String account, String base32Secret) {
        String label = java.net.URLEncoder.encode(issuer + ":" + account, java.nio.charset.StandardCharsets.UTF_8)
                .replace("+", "%20");
        String iss = java.net.URLEncoder.encode(issuer, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20");
        return "otpauth://totp/" + label + "?secret=" + base32Secret + "&issuer=" + iss
                + "&algorithm=SHA1&digits=" + DIGITS + "&period=" + STEP_SECONDS;
    }

    static String base32(byte[] data) {
        StringBuilder sb = new StringBuilder();
        int buffer = 0;
        int bits = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xff);
            bits += 8;
            while (bits >= 5) {
                sb.append(ALPHABET.charAt((buffer >> (bits - 5)) & 31));
                bits -= 5;
            }
        }
        if (bits > 0) {
            sb.append(ALPHABET.charAt((buffer << (5 - bits)) & 31));
        }
        return sb.toString();
    }

    static byte[] base32Decode(String s) {
        String in = s.replace("=", "").toUpperCase();
        ByteBuffer out = ByteBuffer.allocate(in.length() * 5 / 8);
        int buffer = 0;
        int bits = 0;
        for (char c : in.toCharArray()) {
            int v = ALPHABET.indexOf(c);
            if (v < 0) {
                throw new IllegalArgumentException("Base32 가 아닌 문자가 있어요");
            }
            buffer = (buffer << 5) | v;
            bits += 5;
            if (bits >= 8) {
                out.put((byte) (buffer >> (bits - 8)));
                bits -= 8;
            }
        }
        return out.array();
    }
}
