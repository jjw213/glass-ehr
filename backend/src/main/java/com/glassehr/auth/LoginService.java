package com.glassehr.auth;

import com.glassehr.auth.LoginAccessLog.Event;
import com.glassehr.auth.LoginAccessLog.FailReason;
import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.TenantSettingKey;
import com.glassehr.tenant.TenantSettingService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 아이디·비밀번호 확인, 로그인 실패 횟수 제한·잠금, 접속기록(#76, docs/auth-design.md 8장).
 *
 * <ul>
 *   <li>비밀번호는 BCrypt 해시로만 비교한다. 원문은 저장·기록하지 않는다.</li>
 *   <li>틀린 비밀번호가 고객사 설정 '로그인 실패 허용 횟수'만큼 이어지면 '로그인 잠금 시간' 동안 잠근다(#172,
 *       {@link TenantSettingService}, 고객사 값이 없으면 {@code glassehr.auth.*} 기본값).
 *       잠긴 동안은 맞는 비밀번호도 거부하고 횟수는 더 세지 않는다. 두 값은 법정 수치가 아니라 운영 설정이다.</li>
 *   <li>모든 시도(성공·실패)와 로그아웃을 login_access_log 에 남긴다. 없는 아이디도 남긴다.</li>
 * </ul>
 * 개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준: 정당한 권한자만 접근하게 인증하고, 일정 횟수 이상 인증에 실패하면
 * 접근을 제한하며, 접속기록을 보관한다.
 */
@Service
public class LoginService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();
    /** 없는 아이디도 같은 시간이 걸리게 비교할 가짜 해시(아이디 존재 여부를 응답 시간으로 알 수 없게). */
    private static final String DUMMY_HASH = ENCODER.encode(UUID.randomUUID().toString());

    public enum Outcome {
        SUCCESS,
        /** 아이디 없음·비밀번호 틀림·사용 중지·비밀번호 미설정(응답에서는 구분하지 않는다) */
        BAD_CREDENTIALS,
        LOCKED,
        /** 비밀번호는 맞지만 고객사가 정지·해지·체험 종료(#151, docs/saas-design.md 2.2) */
        TENANT_UNAVAILABLE,
        /** 고객사가 SSO 를 강제해 비밀번호 로그인을 껐다(비상용 계정 제외, #205) */
        SSO_REQUIRED
    }

    /**
     * 비밀번호 로그인을 받아도 되는가(#205 SSO 강제). 고객사 SSO 설정이 구현한다. 단위 테스트처럼 주입하지 않으면 늘 허용.
     */
    @FunctionalInterface
    public interface PasswordLoginPolicy {
        boolean passwordAllowed(String tenantId, String enterCd, String loginId);
    }

    /**
     * @param tenantId    SUCCESS 일 때 로그인한 법인의 고객사
     * @param lockedUntil LOCKED 일 때 잠금이 풀리는 시각(서울)
     */
    public record Result(Outcome outcome, String enterCd, String loginId, String tenantId, LocalDateTime lockedUntil,
            boolean passwordMustChange) {

        /**
         * @param passwordMustChange SUCCESS 이고 관리자가 정해 준 비밀번호로 들어왔으면 true(#256, 세션에 표시해
         *                           비밀번호를 바꾸기 전까지 다른 API 를 막는다). SSO 로그인은 늘 false
         */
        public Result(Outcome outcome, String enterCd, String loginId, String tenantId, LocalDateTime lockedUntil) {
            this(outcome, enterCd, loginId, tenantId, lockedUntil, false);
        }
    }

    private final AppUserRepository users;
    private final LoginAccessLogRepository logs;
    private final EnterCompanyGate companies;
    private final TenantSettingService tenantSettings;
    private final Clock clock;
    private PasswordLoginPolicy passwordPolicy = (t, e, l) -> true;

    @Autowired(required = false)
    void setPasswordPolicy(PasswordLoginPolicy passwordPolicy) {
        this.passwordPolicy = passwordPolicy;
    }

    @Autowired
    public LoginService(AppUserRepository users, LoginAccessLogRepository logs, EnterCompanyGate companies,
            TenantSettingService tenantSettings) {
        this(users, logs, companies, tenantSettings, Clock.system(SEOUL));
    }

    LoginService(AppUserRepository users, LoginAccessLogRepository logs, EnterCompanyGate companies,
            TenantSettingService tenantSettings, Clock clock) {
        this.users = users;
        this.logs = logs;
        this.companies = companies;
        this.tenantSettings = tenantSettings;
        this.clock = clock;
    }

    /** 데모 계정 시드 등에서 비밀번호를 해시할 때 쓴다. */
    public static String hash(String rawPassword) {
        return ENCODER.encode(rawPassword);
    }

    /**
     * 회사(법인) + 아이디 + 비밀번호 확인(#119). 실패 횟수·잠금은 (법인, 아이디) 행마다 따로 센다.
     * 없는 법인·사용 중지 법인·다법인 배포 잠금으로 막힌 법인은 그 법인에 없는 아이디와 같은 결과(UNKNOWN_USER)·같은
     * 처리 시간으로 거부해 법인 존재 여부를 드러내지 않는다(docs/tenant-design.md 4.1).
     * 로그인 전에 식별한 고객사({@code tenantId}, #153)에 속하지 않는 법인도 같은 결과로 거부한다(다른 고객사 법인 코드로
     * 로그인할 수 없고, 그 법인이 있는지도 알 수 없게, docs/saas-design.md 2.3).
     */
    @Transactional
    public Result login(String tenantId, String enterCd, String loginId, String rawPassword, String clientIp) {
        String ent = enterCd.strip();
        String id = loginId.strip();
        LocalDateTime now = LocalDateTime.now(clock);
        if (tenantId == null || !companies.allows(ent) || !tenantId.equals(companies.tenantOf(ent))) {
            ENCODER.matches(rawPassword, DUMMY_HASH);
            return fail(ent, id, FailReason.UNKNOWN_USER, clientIp, now);
        }
        // 고객사가 SSO 를 강제하면 비상용 계정 하나만 비밀번호로 들어온다(#205). 비밀번호를 비교하기 전에 거부해
        // 꺼진 비밀번호 로그인으로 비밀번호를 맞혀 보거나 계정을 잠글 수 없게 한다. 강제 여부는 로그인 화면에 이미 보이는 정보다.
        if (!passwordPolicy.passwordAllowed(tenantId, ent, id)) {
            log(ent, id, Event.LOGIN_FAILURE, FailReason.SSO_REQUIRED, false, clientIp, now);
            return new Result(Outcome.SSO_REQUIRED, ent, id, null, null);
        }
        // BCrypt 비교가 끝나고 실패 횟수를 저장할 때까지 행 잠금을 유지해 동시 실패 갱신 유실을 막는다.
        Optional<AppUser> found = users.findForUpdate(ent, id);
        if (found.isEmpty()) {
            ENCODER.matches(rawPassword, DUMMY_HASH);
            return fail(ent, id, FailReason.UNKNOWN_USER, clientIp, now);
        }
        AppUser u = found.get();
        if (!u.isActive()) {
            ENCODER.matches(rawPassword, DUMMY_HASH);
            return fail(ent, id, FailReason.INACTIVE, clientIp, now);
        }
        if (u.isLockedAt(now)) {
            log(ent, id, Event.LOGIN_FAILURE, FailReason.LOCKED, false, clientIp, now);
            return new Result(Outcome.LOCKED, ent, id, null, u.getLockedUntil());
        }
        if (u.getPasswordHash() == null) {
            ENCODER.matches(rawPassword, DUMMY_HASH);
            return fail(ent, id, FailReason.NO_PASSWORD, clientIp, now);
        }
        if (!ENCODER.matches(rawPassword, u.getPasswordHash())) {
            // #172: 실패 허용 횟수·잠금 시간은 로그인하려는 법인이 속한 고객사의 설정(없으면 서버 기본값).
            String failTenant = companies.tenantOf(ent);
            boolean lockedNow = u.recordFailure(now,
                    tenantSettings.value(failTenant, TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS),
                    tenantSettings.lockDuration(failTenant));
            users.save(u);
            log(ent, id, Event.LOGIN_FAILURE, FailReason.BAD_PASSWORD, lockedNow, clientIp, now);
            return lockedNow ? new Result(Outcome.LOCKED, ent, id, null, u.getLockedUntil())
                    : new Result(Outcome.BAD_CREDENTIALS, ent, id, null, null);
        }
        // 고객사 상태는 비밀번호가 맞은 뒤에만 알린다(모르는 사람에게 고객사 정지 여부를 드러내지 않게).
        // 정지·해지·체험 종료면 로그인을 거부하고 안내한다(#151, docs/saas-design.md 2.2). 실패 횟수는 건드리지 않는다.
        // tenantId 는 위에서 이 법인의 고객사와 같음을 확인했다.
        if (!companies.tenantUsable(tenantId)) {
            log(ent, id, Event.LOGIN_FAILURE, FailReason.TENANT_UNAVAILABLE, false, clientIp, now);
            return new Result(Outcome.TENANT_UNAVAILABLE, ent, id, null, null);
        }
        u.recordSuccess();
        users.save(u);
        log(ent, id, Event.LOGIN_SUCCESS, null, false, clientIp, now);
        return new Result(Outcome.SUCCESS, u.getEnterCd(), u.getLoginId(), tenantId, null, u.isPasswordMustChange());
    }

    /**
     * SSO 로그인 마무리(#205). ID 토큰 검증과 사원 연결은 호출자(SsoService)가 끝냈고, 여기서는 그 사원의 계정이
     * 이 고객사 법인에서 지금 로그인할 수 있는지(사용 중·잠기지 않음·고객사 이용 가능) 보고 접속기록을 남긴다.
     * 비밀번호 실패 횟수는 건드리지 않는다(성공하면 비밀번호 로그인과 같이 0 으로 되돌린다).
     *
     * @param loginId 연결된 계정. null 이면 연결된 계정이 없다는 뜻이고 claim 을 아이디 자리에 남긴다
     * @param claim   매핑에 쓴 ID 토큰 값(이메일·사번). 접속기록의 시도 아이디로만 쓴다
     */
    @Transactional
    public Result ssoLogin(String tenantId, String enterCd, String loginId, String claim, String clientIp) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (tenantId == null || !companies.allows(enterCd) || !tenantId.equals(companies.tenantOf(enterCd))) {
            return ssoFail(enterCd, claim, FailReason.SSO_NO_MATCH, clientIp, now);
        }
        Optional<AppUser> found = loginId == null ? Optional.empty() : users.findForUpdate(enterCd, loginId);
        if (found.isEmpty()) {
            return ssoFail(enterCd, claim, FailReason.SSO_NO_MATCH, clientIp, now);
        }
        AppUser u = found.get();
        if (!u.isActive()) {
            return ssoFail(enterCd, loginId, FailReason.INACTIVE, clientIp, now);
        }
        if (u.isLockedAt(now)) {
            logs.save(LoginAccessLog.sso(enterCd, loginId, Event.LOGIN_FAILURE, FailReason.LOCKED, clientIp, now));
            return new Result(Outcome.LOCKED, enterCd, loginId, null, u.getLockedUntil());
        }
        if (!companies.tenantUsable(tenantId)) {
            logs.save(LoginAccessLog.sso(enterCd, loginId, Event.LOGIN_FAILURE, FailReason.TENANT_UNAVAILABLE,
                    clientIp, now));
            return new Result(Outcome.TENANT_UNAVAILABLE, enterCd, loginId, null, null);
        }
        u.recordSuccess();
        users.save(u);
        logs.save(LoginAccessLog.sso(enterCd, loginId, Event.LOGIN_SUCCESS, null, clientIp, now));
        return new Result(Outcome.SUCCESS, u.getEnterCd(), u.getLoginId(), tenantId, null);
    }

    private Result ssoFail(String ent, String id, FailReason reason, String ip, LocalDateTime now) {
        logs.save(LoginAccessLog.sso(ent, id == null ? "(sso)" : id, Event.LOGIN_FAILURE, reason, ip, now));
        return new Result(Outcome.BAD_CREDENTIALS, ent, id, null, null);
    }

    @Transactional
    public void logout(String enterCd, String loginId, String clientIp) {
        log(enterCd, loginId, Event.LOGOUT, null, false, clientIp, LocalDateTime.now(clock));
    }

    /**
     * 그룹 관리자 법인 전환(#120, docs/tenant-design.md 4.3). 권한(ENTER_SWITCH)은 API 가 이미 검사했다.
     * 대상 법인은 로그인과 같은 규칙(형식·사용 중·다법인 배포 잠금)으로 확인하고, 통과하면 접속기록에
     * 주체 법인·아이디와 대상 법인을 남긴다(개인정보 보호법 제29조·안전성 확보조치 기준의 접속기록).
     *
     * @return 대상 법인으로 바꿀 수 있으면 true. 없거나 사용 안 함·잠금이면 false(기록하지 않음)
     */
    @Transactional
    public boolean switchEnter(AuthUser user, String targetEnterCd, String clientIp) {
        String target = targetEnterCd == null ? null : targetEnterCd.strip();
        // 같은 고객사의 법인으로만 바꾼다. 다른 고객사 법인은 없는 법인과 같이 404(docs/saas-design.md 2.3).
        if (!companies.allows(target) || !user.tenantId().equals(companies.tenantOf(target))) {
            return false;
        }
        logs.save(new LoginAccessLog(user.homeEnterCd(), user.loginId(), Event.ENTER_SWITCH, null, false, clientIp,
                LocalDateTime.now(clock), target));
        return true;
    }

    /** 전환할 수 있는 법인 목록(#152). 세션 고객사의 법인만(다른 고객사 법인은 보이지 않음, saas-design.md 2.3). */
    @Transactional(readOnly = true)
    public List<EnterCompany> switchTargets(AuthUser user) {
        return companies.switchTargets(user.tenantId());
    }

    private Result fail(String ent, String id, FailReason reason, String ip, LocalDateTime now) {
        log(ent, id, Event.LOGIN_FAILURE, reason, false, ip, now);
        return new Result(Outcome.BAD_CREDENTIALS, ent, id, null, null);
    }

    private void log(String ent, String id, Event event, FailReason reason, boolean locked, String ip,
            LocalDateTime now) {
        logs.save(new LoginAccessLog(ent, id, event, reason, locked, ip, now));
    }
}
