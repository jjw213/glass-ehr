package com.glassehr.auth;

import com.glassehr.auth.LoginAccessLog.Event;
import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.EnterCompanyRepository;
import com.glassehr.tenant.Tenant;
import com.glassehr.tenant.TenantRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로그인 화면 비밀번호 찾기(#257, 저장소 주인 결정 2026-12-07: 등록된 메일로 재설정 링크).
 * <ul>
 *   <li>요청: 로그인 전에 정한 고객사(서브도메인·회사 코드) + 법인 + 아이디. 없는 법인·계정, 메일이 없는 계정, 사용 중지 계정,
 *       이용할 수 없는 고객사도 정상 계정과 같은 응답(존재 여부 노출 금지). 메일 주소는 가려서도 돌려주지 않는다.</li>
 *   <li>요청 횟수: 같은 계정(입력값 기준)·같은 IP 를 window 동안 센다(없는 계정도 똑같이 센다).</li>
 *   <li>SSO 강제 고객사의 일반 사용자(비상용 계정 제외)는 메일 대신 "회사 계정(SSO)으로 로그인" 응답. 로그인 화면과 같은 판정이라
 *       계정 존재 여부는 드러나지 않는다. 운영자 계정(ops_account)은 app_user 가 아니라 대상이 아니다.</li>
 *   <li>토큰: 무작위 32바이트(base64url). 서버엔 SHA-256 해시만, 30분, 1회용, 새로 요청하면 이전 토큰 무효.</li>
 *   <li>변경: 법인 비밀번호 규칙({@link PasswordPolicy}) → 저장, 변경 필요 'N', 잠금·실패 횟수 해제, 토큰 사용 처리.
 *       그 계정 세션 끊기는 컨트롤러가 한다. 접속기록엔 PASSWORD_CHANGE(시각·계정·IP)만 남긴다.</li>
 * </ul>
 * 비밀번호 원문·해시·토큰은 응답·로그·감사 기록에 남기지 않는다(개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준).
 */
@Service
public class PasswordResetService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final SecureRandom RANDOM = new SecureRandom();
    /** 토큰 원문 = 32바이트 base64url(패딩 없음) 43자. */
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    static final String INVALID_LINK = "링크가 만료됐거나 이미 사용했어요. 비밀번호 찾기를 다시 해 주세요";

    /** 요청 결과. SENT = "등록된 메일이 있으면 링크를 보냈어요"(실제로 보냈는지와 무관하게 같은 응답). */
    public enum Outcome { SENT, SSO_REQUIRED }

    /** 요청 처리 결과. mail 은 실제로 보낼 메일(없으면 empty). 응답에는 outcome 만 쓴다. */
    public record RequestResult(Outcome outcome, Optional<PasswordResetMailer.Mail> mail) {
    }

    /** 새 비밀번호 화면 안내(토큰이 유효할 때). */
    public record Rule(int minLength, int maxBytes, String text) {
    }

    /** 변경된 계정(세션 끊기용). */
    public record Changed(String enterCd, String loginId) {
    }

    public static class ResetException extends RuntimeException {
        private final HttpStatus status;
        private final String code;

        ResetException(HttpStatus status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public HttpStatus status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    private final AppUserRepository users;
    private final PasswordResetStore store;
    private final PasswordResetMailer mailer;
    private final EnterCompanyGate companies;
    private final EnterCompanyRepository enterCompanies;
    private final TenantRepository tenants;
    private final PasswordPolicy policy;
    private final LoginAccessLogRepository logs;
    private final Clock clock;
    private Duration tokenValidity = Duration.ofMinutes(30);
    private Duration window = Duration.ofMinutes(15);
    private int maxPerAccount = 3;
    private int maxPerIp = 10;
    private LoginService.PasswordLoginPolicy passwordLogin = (t, e, l) -> true;

    @Autowired(required = false)
    void setPasswordLogin(LoginService.PasswordLoginPolicy passwordLogin) {
        this.passwordLogin = passwordLogin;
    }

    @Autowired
    void setLimits(@Value("${glassehr.password-reset.token-validity:30m}") Duration tokenValidity,
            @Value("${glassehr.password-reset.limit-window:15m}") Duration window,
            @Value("${glassehr.password-reset.max-per-account:3}") int maxPerAccount,
            @Value("${glassehr.password-reset.max-per-ip:10}") int maxPerIp) {
        this.tokenValidity = tokenValidity;
        this.window = window;
        this.maxPerAccount = maxPerAccount;
        this.maxPerIp = maxPerIp;
    }

    @Autowired
    public PasswordResetService(AppUserRepository users, PasswordResetStore store, PasswordResetMailer mailer,
            EnterCompanyGate companies, EnterCompanyRepository enterCompanies, TenantRepository tenants,
            PasswordPolicy policy, LoginAccessLogRepository logs) {
        this(users, store, mailer, companies, enterCompanies, tenants, policy, logs, Clock.system(SEOUL));
    }

    PasswordResetService(AppUserRepository users, PasswordResetStore store, PasswordResetMailer mailer,
            EnterCompanyGate companies, EnterCompanyRepository enterCompanies, TenantRepository tenants,
            PasswordPolicy policy, LoginAccessLogRepository logs, Clock clock) {
        this.users = users;
        this.store = store;
        this.mailer = mailer;
        this.companies = companies;
        this.enterCompanies = enterCompanies;
        this.tenants = tenants;
        this.policy = policy;
        this.logs = logs;
        this.clock = clock;
    }

    public boolean enabled() {
        return mailer.enabled();
    }

    /**
     * 재설정 링크 요청. 보낼 메일이 있으면 결과에 담아 돌려주고, 발송은 호출자가 트랜잭션이 끝난 뒤 따로 한다.
     *
     * @param tenantId 로그인 전에 정한 고객사(요청 본문으로 받지 않는다)
     * @throws ResetException 발송 기능 꺼짐(503)·입력 없음(400)·요청 횟수 초과(429)
     */
    @Transactional
    public RequestResult request(String tenantId, String enterCdRaw, String loginIdRaw, String clientIp) {
        if (!mailer.enabled()) {
            throw new ResetException(HttpStatus.SERVICE_UNAVAILABLE, "MAIL_DISABLED",
                    "비밀번호 찾기를 쓸 수 없어요. 회사 관리자에게 비밀번호 초기화를 요청해 주세요");
        }
        String ent = enterCdRaw == null ? "" : enterCdRaw.strip();
        String id = loginIdRaw == null ? "" : loginIdRaw.strip();
        if (ent.isEmpty() || id.isEmpty()) {
            throw new ResetException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "회사와 아이디를 입력해 주세요");
        }
        RequestResult sent = new RequestResult(Outcome.SENT, Optional.empty());
        if (tenantId == null || ent.length() > 10 || id.length() > LoginController.MAX_LOGIN_ID) {
            return sent;
        }
        // 식별된 고객사 밖·없는 법인·사용 중지 법인은 없는 계정과 같은 응답이다. 법인 목록은 로그인 화면에 공개된
        // 값이라 계정 존재와 무관하고, 요청 기록(법인별 테이블, enter_company FK)에 남기지 않는다.
        if (!companies.allows(ent) || !tenantId.equals(companies.tenantOf(ent))) {
            return sent;
        }
        store.lockRequestLimits(ent);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime since = now.minus(window);
        // 계정 존재와 무관하게 입력값(법인·아이디)과 IP 로 센다. 막힌 요청은 기록하지 않는다(기록이 끝없이 늘지 않게).
        if (store.countAccountRequests(tenantId, ent, id, since) >= maxPerAccount
                || store.countIpRequests(ent, clientIp, since) >= maxPerIp) {
            throw new ResetException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_REQUESTS",
                    "요청이 많아요. 잠시 뒤에 다시 시도해 주세요");
        }
        store.recordRequest(tenantId, ent, id, clientIp, now);
        // #205: SSO 강제 고객사는 비상용 계정만 비밀번호를 쓴다. 로그인 화면과 같은 판정(계정을 찾기 전)이다.
        if (!passwordLogin.passwordAllowed(tenantId, ent, id)) {
            return new RequestResult(Outcome.SSO_REQUIRED, Optional.empty());
        }
        Optional<Tenant> tenant = tenants.findById(tenantId);
        if (tenant.isEmpty() || !tenant.get().usableAt(now)) {
            return sent;
        }
        // 첫 발급에도 잠글 행이 있도록 토큰 대신 계정을 잠그고 교체가 끝날 때까지 유지한다.
        Optional<AppUser> user = users.findForUpdate(ent, id).filter(AppUser::isActive);
        if (user.isEmpty()) {
            return sent;
        }
        Optional<String> email = store.workEmail(ent, user.get().getEmpId());
        if (email.isEmpty()) {
            return sent;
        }
        String token = newToken();
        store.replaceToken(sha256(token), tenantId, ent, id, now, now.plus(tokenValidity));
        String enterName = enterCompanies.findById(ent).map(EnterCompany::getEnterName).orElse(ent);
        PasswordResetMailer.Mail mail = new PasswordResetMailer.Mail(email.get(), tenant.get().getTenantName(), enterName,
                mailer.link(tenant.get().getSlug(), token), tokenValidity.toMinutes());
        return new RequestResult(Outcome.SENT, Optional.of(mail));
    }

    /**
     * 관리자가 새로 만든 계정(#444)의 첫 비밀번호 설정 링크. 비밀번호 찾기와 같은 토큰(해시만 저장·1회용·같은 유효 시간)과
     * 같은 확인 화면({@code /reset-password})을 쓴다. 발송 기능이 꺼졌거나 회사 이메일이 없거나 고객사를 쓸 수 없으면 empty —
     * 호출자는 임시 비밀번호로 대신한다. 발송은 호출자가 트랜잭션이 끝난 뒤 한다. 호출자 트랜잭션 안에서 부른다.
     * SSO 강제 고객사의 비상용 아닌 계정이면 링크가 {@link #validRow} 에서 거부되므로 발급하지 않는다 — 호출자가
     * {@link #passwordAllowed} 로 먼저 걸러 SSO 안내로 바꾼다.
     */
    public Optional<PasswordResetMailer.Mail> setupMail(String tenantId, String enterCd, String loginId, Long empId) {
        if (!mailer.enabled() || tenantId == null || !passwordAllowed(tenantId, enterCd, loginId)) {
            return Optional.empty();
        }
        LocalDateTime now = LocalDateTime.now(clock);
        Optional<Tenant> tenant = tenants.findById(tenantId);
        Optional<String> email = store.workEmail(enterCd, empId);
        if (tenant.isEmpty() || !tenant.get().usableAt(now) || email.isEmpty()) {
            return Optional.empty();
        }
        String token = newToken();
        store.replaceToken(sha256(token), tenantId, enterCd, loginId, now, now.plus(tokenValidity));
        String enterName = enterCompanies.findById(enterCd).map(EnterCompany::getEnterName).orElse(enterCd);
        return Optional.of(new PasswordResetMailer.Mail(email.get(), tenant.get().getTenantName(), enterName,
                mailer.link(tenant.get().getSlug(), token), tokenValidity.toMinutes(), true));
    }

    /**
     * 이 계정이 비밀번호로 로그인할 수 있는지(#205 SSO 강제 고객사는 비상용 계정만). 로그인·비밀번호 찾기·링크 확인과 같은
     * 판정이다. 고객사가 없으면(단일 법인 운영) 비밀번호를 쓴다.
     */
    public boolean passwordAllowed(String tenantId, String enterCd, String loginId) {
        return tenantId == null || passwordLogin.passwordAllowed(tenantId, enterCd, loginId);
    }

    /** 링크가 아직 쓸 수 있으면 그 법인의 비밀번호 규칙. 아니면 400 INVALID_TOKEN. */
    @Transactional
    public Rule rule(String hostTenantId, String token) {
        PasswordResetStore.TokenRow row = validRow(hostTenantId, token);
        int min = policy.minLength(row.enterCd());
        return new Rule(min, PasswordPolicy.MAX_BYTES, PasswordPolicy.ruleText(min));
    }

    /**
     * 새 비밀번호로 바꾼다. 규칙에 안 맞으면 토큰은 그대로 두어 다시 입력할 수 있다.
     *
     * @param hostTenantId 요청 주소(서브도메인)로 정해진 고객사. 다른 고객사 주소에서 온 토큰은 무효로 본다. 없으면 null.
     */
    @Transactional(noRollbackFor = ResetException.class)
    public Changed confirm(String hostTenantId, String token, String newPassword, String clientIp) {
        PasswordResetStore.TokenRow row = validRow(hostTenantId, token);
        String ent = row.enterCd();
        String id = row.loginId();
        AppUser u = users.findForUpdate(ent, id).filter(AppUser::isActive)
                .orElseThrow(() -> new ResetException(HttpStatus.BAD_REQUEST, "INVALID_TOKEN", INVALID_LINK));
        // 발급과 같은 순서(계정 → 토큰)로 잠근다. 대기 중 사용·폐기되거나 만료된 링크는 거부한다.
        if (store.findToken(sha256(token), true).filter(row::equals).isEmpty()
                || !row.expiresAt().isAfter(LocalDateTime.now(clock))) {
            throw new ResetException(HttpStatus.BAD_REQUEST, "INVALID_TOKEN", INVALID_LINK);
        }
        if (newPassword == null || newPassword.isEmpty()) {
            throw new ResetException(HttpStatus.BAD_REQUEST, "POLICY_VIOLATION", "새 비밀번호를 입력해 주세요");
        }
        String problem = PasswordPolicy.violation(newPassword, policy.minLength(ent), id);
        if (problem != null) {
            throw new ResetException(HttpStatus.BAD_REQUEST, "POLICY_VIOLATION", problem);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        u.changePassword(LoginService.hash(newPassword), now);
        u.recordSuccess();
        users.save(u);
        store.markUsed(sha256(token), ent, id, now);
        logs.save(new LoginAccessLog(ent, id, Event.PASSWORD_CHANGE, null, false, clientIp, now));
        return new Changed(ent, id);
    }

    private PasswordResetStore.TokenRow validRow(String hostTenantId, String token) {
        ResetException invalid = new ResetException(HttpStatus.BAD_REQUEST, "INVALID_TOKEN", INVALID_LINK);
        if (token == null || !TOKEN.matcher(token).matches()) {
            throw invalid;
        }
        PasswordResetStore.TokenRow row = store.findToken(sha256(token), false).orElseThrow(() -> invalid);
        LocalDateTime now = LocalDateTime.now(clock);
        if (row.used() || row.revoked() || !row.expiresAt().isAfter(now)) {
            throw invalid;
        }
        // 다른 고객사 주소에서 쓴 토큰, 법인이 다른 고객사로 옮겨졌거나 사용 중지된 경우는 무효.
        if ((hostTenantId != null && !hostTenantId.equals(row.tenantId()))
                || !companies.allows(row.enterCd()) || !row.tenantId().equals(companies.tenantOf(row.enterCd()))
                || !companies.tenantUsable(row.tenantId())
                || !passwordLogin.passwordAllowed(row.tenantId(), row.enterCd(), row.loginId())) {
            throw invalid;
        }
        return row;
    }

    static String newToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    static String sha256(String token) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
