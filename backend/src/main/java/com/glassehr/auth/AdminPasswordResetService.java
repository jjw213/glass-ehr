package com.glassehr.auth;

import com.glassehr.menu.MenuChangeLog;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 관리자가 현재 법인 계정의 비밀번호를 초기화한다(#256, 저장소 주인 결정 2026-12-07).
 * <ul>
 *   <li>대상은 세션의 현재 법인 계정만. 다른 법인·고객사 계정은 없는 것과 같다(404). 자기 계정은 거부(내 비밀번호 변경).</li>
 *   <li>서버가 규칙({@link PasswordPolicy})에 맞는 임시 비밀번호를 만들어 호출자에게 한 번만 돌려준다. 저장은 BCrypt 해시,
 *       변경 필요 'Y', 실패 횟수·잠금은 되돌린다. 그 계정의 세션 끊기는 컨트롤러가 한다.</li>
 *   <li>누가 누구를 초기화했는지 {@link MenuChangeLog}(PASSWORD_RESET)에 남긴다. 임시 비밀번호·해시는 어디에도 남기지 않는다
 *       (개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준).</li>
 * </ul>
 */
@Service
public class AdminPasswordResetService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    /** 헷갈리는 글자(0·O·o, 1·l·I)를 뺀 읽기 쉬운 글자. */
    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
    /** 임시 비밀번호 길이 하한(법인 최소 길이가 더 길면 그 길이). 운영 설정이며 법정 수치가 아니다. */
    static final int TEMP_MIN_LENGTH = 14;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 초기화하지 못한 이유. message 는 화면에 그대로 보여 줄 문구. */
    public static class ResetException extends RuntimeException {
        private final HttpStatus status;

        ResetException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    /** 결과. 임시 비밀번호가 로그에 찍히지 않게 toString 을 가린다. */
    public record Result(String enterCd, String loginId, String temporaryPassword) {
        @Override
        public String toString() {
            return "Result[enterCd=" + enterCd + ", loginId=" + loginId + ", temporaryPassword=****]";
        }
    }

    /** 감사 기록 값(임시 비밀번호 없음). */
    record ResetSnap(String loginId, boolean mustChange) {
    }

    private final AppUserRepository users;
    private final PasswordPolicy policy;
    private final MenuChangeLog changes;
    private final Clock clock;

    @Autowired
    public AdminPasswordResetService(AppUserRepository users, PasswordPolicy policy, MenuChangeLog changes) {
        this(users, policy, changes, Clock.system(SEOUL));
    }

    AdminPasswordResetService(AppUserRepository users, PasswordPolicy policy, MenuChangeLog changes, Clock clock) {
        this.users = users;
        this.policy = policy;
        this.changes = changes;
        this.clock = clock;
    }

    @Transactional
    public Result reset(AuthUser admin, String loginIdRaw) {
        String loginId = loginIdRaw == null ? "" : loginIdRaw.strip();
        if (loginId.isEmpty()) {
            throw new ResetException(HttpStatus.BAD_REQUEST, "아이디를 입력해 주세요");
        }
        String ent = admin.enterCd();
        if (ent.equals(admin.homeEnterCd()) && loginId.equals(admin.loginId())) {
            throw new ResetException(HttpStatus.BAD_REQUEST, "내 비밀번호는 사용자 메뉴의 '비밀번호 변경'에서 바꿔 주세요");
        }
        AppUser u = users.findForUpdate(ent, loginId)
                .orElseThrow(() -> new ResetException(HttpStatus.NOT_FOUND, "지금 법인에서 그 아이디를 찾을 수 없어요"));
        String temp = temporaryPassword(Math.max(TEMP_MIN_LENGTH, policy.minLength(ent)), loginId);
        u.resetPassword(LoginService.hash(temp), LocalDateTime.now(clock));
        users.save(u);
        changes.record(admin, MenuChangeLog.PASSWORD_RESET, loginId, null, new ResetSnap(loginId, true));
        return new Result(ent, loginId, temp);
    }

    /**
     * 규칙에 맞는 임시 비밀번호. 전체 length 글자(구분자 포함, 법인 최소 길이 64 여도 72바이트 안), 4자마다 '-',
     * 영문 대·소문자와 숫자 섞임, 읽기 쉬운 글자만.
     */
    static String temporaryPassword(int length, String loginId) {
        while (true) {
            StringBuilder sb = new StringBuilder(length);
            boolean digit = false;
            boolean upper = false;
            boolean lower = false;
            for (int i = 0; i < length; i++) {
                if (i % 5 == 4 && i != length - 1) {
                    sb.append('-');
                    continue;
                }
                char c = ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length()));
                digit |= Character.isDigit(c);
                upper |= Character.isUpperCase(c);
                lower |= Character.isLowerCase(c);
                sb.append(c);
            }
            String s = sb.toString();
            if (digit && upper && lower && PasswordPolicy.violation(s, length, loginId) == null) {
                return s;
            }
        }
    }
}
