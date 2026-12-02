package com.glassehr.trial;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 무료체험 신청서(#178) 입력 정리·검사. DB·스프링 없이 검사만 해서 단위 테스트로 확인한다.
 *
 * <p>개인정보 수집·이용 동의(개인정보 보호법 제15조 제1항 제1호·제2항)는 화면이 항목·목적·보유기간을 보여 주고
 * {@link #CONSENT_VERSION} 판을 보냈을 때만 받는다. 판이 다르면(화면이 옛 안내를 보여 줌) 받지 않는다.
 */
public record TrialForm(String companyName, String contactName, String email, String phone, String headcountBand,
        String password, Boolean privacyConsent, String consentVersion) {

    /** 화면의 동의 안내 판. 안내 문구(항목·목적·보유기간)를 바꾸면 이 값도 화면과 함께 바꾼다. */
    public static final String CONSENT_VERSION = "2026-12-02";

    static final int MAX_COMPANY = 100;
    static final int MAX_CONTACT = 50;
    static final int MAX_EMAIL = 254;
    static final int MIN_PASSWORD = 8;
    /** BCrypt 입력 한도(바이트). EnterCompanyAdminService 와 같다. */
    static final int MAX_PASSWORD_BYTES = 72;

    private static final Pattern EMAIL = Pattern.compile("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$");
    /** 숫자와 하이픈, 숫자 9~11자리(유선·휴대전화). */
    private static final Pattern PHONE = Pattern.compile("^[0-9-]+$");

    /**
     * 상시근로자 수 구간 → 체험 법인의 상시근로자 수 설정값(구간 하한). 규모별 법령 적용 판정에 쓰는 값이라
     * 체험 고객사가 회사 설정에서 실제 인원으로 고친다(화면 안내).
     */
    public static final Map<String, Integer> BAND_HEADCOUNT = Map.of(
            "5_29", 5, "30_99", 30, "100_299", 100, "300_999", 300, "1000_PLUS", 1000);

    /** 입력 문제. 메시지는 화면에 그대로 보여 준다. */
    public static class InvalidException extends RuntimeException {
        public InvalidException(String msg) {
            super(msg);
        }
    }

    /** 앞뒤 공백을 지우고 이메일은 소문자로, 연락처는 그대로 정리한 사본. */
    public TrialForm normalized() {
        return new TrialForm(strip(companyName), strip(contactName),
                email == null ? "" : email.strip().toLowerCase(Locale.ROOT), strip(phone), strip(headcountBand),
                password == null ? "" : password, privacyConsent, strip(consentVersion));
    }

    /** {@link #normalized()} 한 값을 검사한다. 문제가 있으면 {@link InvalidException}. */
    public void validate() {
        if (!Boolean.TRUE.equals(privacyConsent) || !CONSENT_VERSION.equals(consentVersion)) {
            throw new InvalidException("개인정보 수집·이용에 동의해 주세요");
        }
        if (companyName.isEmpty() || companyName.length() > MAX_COMPANY) {
            throw new InvalidException("회사 이름은 1~" + MAX_COMPANY + "자로 입력해 주세요");
        }
        if (contactName.isEmpty() || contactName.length() > MAX_CONTACT) {
            throw new InvalidException("담당자 이름은 1~" + MAX_CONTACT + "자로 입력해 주세요");
        }
        if (email.length() > MAX_EMAIL || !EMAIL.matcher(email).matches()) {
            throw new InvalidException("이메일 형식이 맞지 않아요");
        }
        String digits = phone.replace("-", "");
        if (!PHONE.matcher(phone).matches() || phone.length() > 20 || digits.length() < 9 || digits.length() > 11) {
            throw new InvalidException("연락처는 숫자 9~11자리로 입력해 주세요");
        }
        if (!BAND_HEADCOUNT.containsKey(headcountBand)) {
            throw new InvalidException("상시근로자 수 구간을 골라 주세요");
        }
        if (password.length() < MIN_PASSWORD
                || password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            throw new InvalidException("비밀번호는 " + MIN_PASSWORD + "자 이상, " + MAX_PASSWORD_BYTES
                    + "바이트(영문·숫자 " + MAX_PASSWORD_BYTES + "자, 한글 24자) 이하로 입력해 주세요");
        }
    }

    private static String strip(String s) {
        return s == null ? "" : s.strip();
    }
}
