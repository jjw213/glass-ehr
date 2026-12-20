package com.glassehr.auth;

import com.glassehr.auth.LoginAccessLog.Event;
import com.glassehr.auth.LoginAccessLog.FailReason;
import com.glassehr.tenant.TenantSettingKey;
import com.glassehr.tenant.TenantSettingService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로그인한 사용자가 자기 비밀번호를 바꾼다(#255). 규칙은 {@link PasswordPolicy}.
 * <ul>
 *   <li>계정은 세션의 주체 법인·아이디(법인 전환 중이어도 로그인한 법인의 계정)로만 찾는다. 요청 본문으로 법인·아이디를 받지 않는다.</li>
 *   <li>현재 비밀번호가 틀리면 로그인 실패와 같이 실패 횟수에 넣고, 허용 횟수에 닿으면 잠근다(고객사 설정, #172).
 *       잠긴 동안은 맞는 비밀번호도 거부한다.</li>
 *   <li>지원 전환(대리 접속, #197) 세션과 SSO 강제 고객사의 비밀번호 로그인 대상이 아닌 계정(#205)은 막는다.</li>
 *   <li>결과(성공·실패)를 접속기록(login_access_log, V100)에 시각·계정·결과만 남긴다. 비밀번호 원문·해시는 남기지 않는다
 *       (개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준).</li>
 * </ul>
 */
@Service
public class MyPasswordService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();

    /** 바꾸지 못한 이유. status 는 응답 코드, message 는 화면에 그대로 보여 줄 문구. */
    public static class ChangeException extends RuntimeException {
        private final HttpStatus status;

        ChangeException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    /** 화면 안내용. available = 비밀번호 변경 메뉴를 보여 줄지, minLength = 법인 최소 길이. */
    public record Rule(boolean available, int minLength, int maxBytes, String text) {
    }

    private final AppUserRepository users;
    private final LoginAccessLogRepository logs;
    private final TenantSettingService tenantSettings;
    private final PasswordPolicy policy;
    private final Clock clock;
    private LoginService.PasswordLoginPolicy passwordLogin = (t, e, l) -> true;

    @Autowired(required = false)
    void setPasswordLogin(LoginService.PasswordLoginPolicy passwordLogin) {
        this.passwordLogin = passwordLogin;
    }

    @Autowired
    public MyPasswordService(AppUserRepository users, LoginAccessLogRepository logs, TenantSettingService tenantSettings,
            PasswordPolicy policy) {
        this(users, logs, tenantSettings, policy, Clock.system(SEOUL));
    }

    MyPasswordService(AppUserRepository users, LoginAccessLogRepository logs, TenantSettingService tenantSettings,
            PasswordPolicy policy, Clock clock) {
        this.users = users;
        this.logs = logs;
        this.tenantSettings = tenantSettings;
        this.policy = policy;
        this.clock = clock;
    }

    /** 이 세션에서 비밀번호를 바꿀 수 있나(지원 전환 아님, 비밀번호 로그인 대상 계정). */
    public boolean available(AuthUser user) {
        return user.support() == null && passwordLogin.passwordAllowed(user.tenantId(), user.homeEnterCd(), user.loginId());
    }

    @Transactional(readOnly = true)
    public Rule rule(AuthUser user) {
        int min = policy.minLength(user.homeEnterCd());
        return new Rule(available(user), min, PasswordPolicy.MAX_BYTES, PasswordPolicy.ruleText(min));
    }

    /**
     * 현재 비밀번호 확인 → 규칙 검사 → BCrypt 저장·password_changed_at 갱신. 다른 세션 끊기는 호출자(컨트롤러)가 한다.
     *
     * @throws ChangeException 막힘(403)·현재 비밀번호 틀림(400)·잠김(423)·규칙 위반(400)
     */
    @Transactional(noRollbackFor = ChangeException.class)
    public void change(AuthUser user, String currentPassword, String newPassword) {
        if (user.support() != null) {
            throw new ChangeException(HttpStatus.FORBIDDEN, "지원 전환 중에는 비밀번호를 바꿀 수 없어요");
        }
        String ent = user.homeEnterCd();
        String id = user.loginId();
        if (!passwordLogin.passwordAllowed(user.tenantId(), ent, id)) {
            throw new ChangeException(HttpStatus.FORBIDDEN, "이 회사는 회사 계정(SSO)으로 로그인해 비밀번호를 여기서 바꾸지 않아요");
        }
        if (currentPassword == null || currentPassword.isEmpty() || newPassword == null || newPassword.isEmpty()) {
            throw new ChangeException(HttpStatus.BAD_REQUEST, "현재 비밀번호와 새 비밀번호를 입력해 주세요");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        // 로그인과 같이 실패 횟수를 저장할 때까지 행 잠금을 유지한다(동시 실패 갱신 유실 방지).
        Optional<AppUser> found = users.findForUpdate(ent, id);
        if (found.isEmpty() || !found.get().isActive() || found.get().getPasswordHash() == null) {
            // 세션은 있는데 계정이 없어졌거나 사용 중지·비밀번호 미설정이면 비밀번호로 확인할 수 없다.
            throw new ChangeException(HttpStatus.FORBIDDEN, "이 계정은 비밀번호를 바꿀 수 없어요");
        }
        AppUser u = found.get();
        if (u.isLockedAt(now)) {
            log(ent, id, Event.PASSWORD_CHANGE_FAIL, FailReason.LOCKED, false, user.clientIp(), now);
            throw new ChangeException(HttpStatus.LOCKED, "비밀번호 확인에 여러 번 실패해 계정이 잠겼어요. 잠시 뒤에 다시 시도해 주세요");
        }
        if (!ENCODER.matches(currentPassword, u.getPasswordHash())) {
            // 로그인 실패와 같은 횟수·잠금 규칙(#172 고객사 설정, 없으면 서버 기본값).
            boolean lockedNow = u.recordFailure(now,
                    tenantSettings.value(user.tenantId(), TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS),
                    tenantSettings.lockDuration(user.tenantId()));
            users.save(u);
            log(ent, id, Event.PASSWORD_CHANGE_FAIL, FailReason.BAD_PASSWORD, lockedNow, user.clientIp(), now);
            throw new ChangeException(HttpStatus.BAD_REQUEST, lockedNow
                    ? "현재 비밀번호가 맞지 않아요. 여러 번 실패해 계정이 잠겼어요"
                    : "현재 비밀번호가 맞지 않아요");
        }
        String problem = PasswordPolicy.violation(newPassword, policy.minLength(ent), id);
        if (problem == null && ENCODER.matches(newPassword, u.getPasswordHash())) {
            problem = PasswordPolicy.SAME_AS_CURRENT;
        }
        if (problem != null) {
            // 현재 비밀번호는 맞았으니 실패 횟수는 되돌린다(로그인 성공과 같음).
            u.recordSuccess();
            users.save(u);
            log(ent, id, Event.PASSWORD_CHANGE_FAIL, FailReason.POLICY_VIOLATION, false, user.clientIp(), now);
            throw new ChangeException(HttpStatus.BAD_REQUEST, problem);
        }
        u.changePassword(ENCODER.encode(newPassword), now);
        u.recordSuccess();
        users.save(u);
        log(ent, id, Event.PASSWORD_CHANGE, null, false, user.clientIp(), now);
    }

    private void log(String ent, String id, Event event, FailReason reason, boolean locked, String ip,
            LocalDateTime now) {
        logs.save(new LoginAccessLog(ent, id, event, reason, locked, ip, now));
    }
}
