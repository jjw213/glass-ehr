package com.glassehr.sso;

import com.glassehr.auth.LoginService;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.sso.SsoConfigRepository.MatchBy;
import com.glassehr.sso.SsoConfigRepository.Stored;
import com.glassehr.tenant.EnterCompanyGate;
import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet;
import java.io.Serializable;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객사 SSO(OIDC) 로그인(#205, docs/saas-design.md 2.3).
 * <ul>
 *   <li>설정은 고객사당 하나(그룹 관리자). client secret 은 서버 마스터 키로 암호화해 저장하고 응답으로 내주지 않는다.</li>
 *   <li>시작: 로그인 전에 식별한 고객사(서브도메인·회사 코드)의 법인만. state·nonce·PKCE verifier 는 세션에만 둔다.</li>
 *   <li>마무리: 세션의 state 와 같아야 하고({@link #PENDING_TTL} 안, 한 번만), ID 토큰 검증 뒤 그 고객사 법인의 사원에게만
 *       연결한다(이메일 = 회사 이메일·허용 도메인, 또는 사번 클레임 = 사번). 자동 가입 없음 — 사원·계정이 있어야 한다.</li>
 *   <li>SSO 강제면 비밀번호 로그인은 비상용 계정(그 고객사 GROUP_ADMIN 한 명)만({@link #passwordAllowed}).</li>
 * </ul>
 */
@Service
public class SsoService implements LoginService.PasswordLoginPolicy {

    /** 인가 요청을 보내고 콜백이 올 때까지 기다리는 시간. 넘으면 다시 시작한다(운영 값, 법정 수치 아님). */
    static final Duration PENDING_TTL = Duration.ofMinutes(10);
    static final int MAX_SECRET = 500;
    private static final Pattern DOMAIN = Pattern.compile("^[a-z0-9-]+(\\.[a-z0-9-]+)+$");
    private static final Pattern CLAIM = Pattern.compile("^[A-Za-z0-9_:.-]{1,50}$");

    /** 세션에 두는 진행 중 SSO 시작 정보(Spring Session JDBC 가 직렬화한다). */
    public record Pending(String tenantId, String enterCd, String state, String nonce, String verifier,
            String redirectUri, long createdAtEpochSecond) implements Serializable {
        private static final long serialVersionUID = 1L;
    }

    /** 로그인 화면에 보이는 정보(고객사 식별 뒤). */
    public record PublicStatus(boolean enabled, boolean enforced) {
    }

    /** 관리 화면 조회. client secret 은 있는지만. */
    public record ConfigView(String issuer, String clientId, boolean hasClientSecret, MatchBy matchBy, String empNoClaim,
            List<String> allowedDomains, boolean enabled, boolean enforced, String breakGlassEnterCd,
            String breakGlassLoginId) {
    }

    /** 저장 요청. clientSecret 이 비어 있으면 저장된 값을 그대로 쓴다(처음 저장할 때는 필수). */
    public record SaveRequest(String issuer, String clientId, String clientSecret, MatchBy matchBy, String empNoClaim,
            List<String> allowedDomains, boolean enabled, boolean enforced, String breakGlassEnterCd,
            String breakGlassLoginId) {
        @Override
        public String toString() {
            return "SaveRequest[issuer=" + issuer + ", clientId=" + clientId + "]";
        }
    }

    /** 설정 입력 오류(400, 사용자용 문장). */
    public static class SsoConfigException extends RuntimeException {
        public SsoConfigException(String message) {
            super(message);
        }
    }

    private final SsoConfigRepository configs;
    private final OidcClient oidc;
    private final RrnCrypto crypto;
    private final EnterCompanyGate companies;
    private final Clock clock;
    private LoginService logins;

    @Autowired
    public SsoService(SsoConfigRepository configs, OidcClient oidc, RrnCrypto crypto, EnterCompanyGate companies) {
        this(configs, oidc, crypto, companies, Clock.systemUTC());
    }

    SsoService(SsoConfigRepository configs, OidcClient oidc, RrnCrypto crypto, EnterCompanyGate companies, Clock clock) {
        this.configs = configs;
        this.oidc = oidc;
        this.crypto = crypto;
        this.companies = companies;
        this.clock = clock;
    }

    /** LoginService 가 이 클래스를 비밀번호 정책으로 주입받으므로 순환을 피해 setter 로 받는다. */
    @Autowired
    void setLogins(@org.springframework.context.annotation.Lazy LoginService logins) {
        this.logins = logins;
    }

    static String secretContext(String tenantId) {
        return "sso-client-secret:" + tenantId;
    }

    // ---------------------------------------------------------------- 로그인 화면·비밀번호 정책

    @Transactional(readOnly = true)
    public PublicStatus publicStatus(String tenantId) {
        return configs.find(tenantId).map(c -> new PublicStatus(c.enabled(), c.enabled() && c.enforced()))
                .orElse(new PublicStatus(false, false));
    }

    @Override
    public boolean passwordAllowed(String tenantId, String enterCd, String loginId) {
        Optional<Stored> c = configs.find(tenantId);
        if (c.isEmpty() || !c.get().enabled() || !c.get().enforced()) {
            return true;
        }
        return enterCd.equals(c.get().breakGlassEnterCd()) && loginId.equals(c.get().breakGlassLoginId());
    }

    // ---------------------------------------------------------------- 시작·마무리

    /**
     * SSO 시작. 고객사 SSO 가 켜져 있고 법인이 그 고객사 소속일 때만 인가 요청 주소를 만든다.
     *
     * @return 브라우저를 보낼 주소와 세션에 둘 진행 정보. 시작할 수 없으면 {@link OidcClient.OidcException}
     */
    @Transactional(readOnly = true)
    public Started start(String tenantId, String enterCd, URI redirectUri) {
        Stored c = configs.find(tenantId).filter(Stored::enabled)
                .orElseThrow(() -> new OidcClient.OidcException("SSO_NOT_ENABLED", "회사 계정 로그인을 쓰지 않는 회사예요"));
        // 법인은 로그인 전이라 요청으로 받는다(비밀번호 로그인과 같은 규칙). 식별한 고객사 밖 법인이면 시작하지 않는다.
        String ent = enterCd == null ? null : enterCd.strip();
        if (!companies.allows(ent) || !tenantId.equals(companies.tenantOf(ent))) {
            throw new OidcClient.OidcException("SSO_NO_MATCH", "회사를 선택해 주세요");
        }
        OidcClient.Provider p = oidc.provider(c.issuer(), c.clientId());
        State state = new State();
        Nonce nonce = new Nonce();
        CodeVerifier verifier = new CodeVerifier();
        URI auth = oidc.authorizationUri(p, c.clientId(), redirectUri, state, nonce, verifier);
        return new Started(auth, new Pending(tenantId, ent, state.getValue(), nonce.getValue(), verifier.getValue(),
                redirectUri.toString(), clock.instant().getEpochSecond()));
    }

    public record Started(URI authorizationUri, Pending pending) {
    }

    /**
     * 콜백 처리. pending 은 세션에서 꺼내 이미 지운 값, tenantId 는 콜백 요청에서 다시 식별한 고객사다.
     *
     * @return SUCCESS 면 세션을 만들 결과. 실패는 {@link OidcClient.OidcException} 또는 SUCCESS 가 아닌 결과
     */
    public LoginService.Result complete(Pending pending, String tenantId, String state, String code, String clientIp) {
        if (pending == null || state == null || code == null || code.isBlank()
                || !MessageDigest.isEqual(pending.state().getBytes(StandardCharsets.US_ASCII),
                        state.getBytes(StandardCharsets.US_ASCII))
                || clock.instant().getEpochSecond() - pending.createdAtEpochSecond() > PENDING_TTL.toSeconds()
                || !pending.tenantId().equals(tenantId)) {
            throw new OidcClient.OidcException("SSO_STATE", "로그인 요청이 만료됐거나 올바르지 않아요. 다시 시도해 주세요");
        }
        Stored c = configs.find(pending.tenantId()).filter(Stored::enabled)
                .orElseThrow(() -> new OidcClient.OidcException("SSO_NOT_ENABLED", "회사 계정 로그인을 쓰지 않는 회사예요"));
        OidcClient.Provider p = oidc.provider(c.issuer(), c.clientId());
        String secret = new String(crypto.openSecret(c.secretEnc(), c.secretKeyVersion(), secretContext(c.tenantId())),
                StandardCharsets.UTF_8);
        IDTokenClaimsSet claims = oidc.exchange(p, c.clientId(), secret, code, URI.create(pending.redirectUri()),
                new CodeVerifier(pending.verifier()), new Nonce(pending.nonce()));
        String value = mappingValue(c, claims);
        String loginId = value == null ? null
                : configs.findLoginId(c.tenantId(), pending.enterCd(), c.matchBy(), value).orElse(null);
        return logins.ssoLogin(c.tenantId(), pending.enterCd(), loginId, value, clientIp);
    }

    /** ID 토큰에서 사원 연결 값. 쓸 수 없으면(도메인 밖·미검증 이메일·클레임 없음) null. */
    static String mappingValue(Stored c, IDTokenClaimsSet claims) {
        if (c.matchBy() == MatchBy.EMP_NO) {
            Object v = claims.getClaim(c.empNoClaim());
            return v instanceof String s && !s.isBlank() ? s.strip() : null;
        }
        String email = claims.getStringClaim("email");
        if (email == null) {
            return null;
        }
        // email_verified 가 false 로 오면 받지 않는다(없으면 발급자가 회사 디렉터리 값을 준 것으로 본다).
        if (Boolean.FALSE.equals(claims.getBooleanClaim("email_verified"))) {
            return null;
        }
        String e = email.strip().toLowerCase(Locale.ROOT);
        int at = e.lastIndexOf('@');
        if (at <= 0 || !c.allowedDomains().contains(e.substring(at + 1))) {
            return null;
        }
        return e;
    }

    // ---------------------------------------------------------------- 설정

    @Transactional(readOnly = true)
    public Optional<ConfigView> view(String tenantId) {
        return configs.find(tenantId).map(c -> new ConfigView(c.issuer(), c.clientId(), true, c.matchBy(),
                c.empNoClaim(), c.allowedDomains(), c.enabled(), c.enforced(), c.breakGlassEnterCd(),
                c.breakGlassLoginId()));
    }

    /** 설정 저장. 켜려면 발급자 설정(discovery)을 실제로 읽을 수 있어야 한다. */
    @Transactional
    public ConfigView save(String tenantId, SaveRequest r, String actorLoginId) {
        if (r == null) {
            throw new SsoConfigException("설정을 입력해 주세요");
        }
        Optional<Stored> old = configs.find(tenantId);
        String issuer = trim(r.issuer());
        if (issuer == null || issuer.length() > 300) {
            throw new SsoConfigException("발급자 주소를 300자 이내로 입력해 주세요");
        }
        if (r.enabled()) {
            try {
                oidc.checkUrl(issuer);
            } catch (OidcClient.OidcException e) {
                throw new SsoConfigException(e.getMessage());
            }
        }
        String clientId = trim(r.clientId());
        if (clientId == null || clientId.length() > 200) {
            throw new SsoConfigException("client id 를 200자 이내로 입력해 주세요");
        }
        String secret = r.clientSecret() == null || r.clientSecret().isEmpty() ? null : r.clientSecret();
        if (secret != null && secret.length() > MAX_SECRET) {
            throw new SsoConfigException("client secret 이 너무 길어요");
        }
        if (secret == null && old.isEmpty()) {
            throw new SsoConfigException("client secret 을 입력해 주세요");
        }
        if (r.matchBy() == null) {
            throw new SsoConfigException("사용자 연결 방식(이메일·사번)을 골라 주세요");
        }
        List<String> domains = new ArrayList<>();
        for (String d : r.allowedDomains() == null ? List.<String>of() : r.allowedDomains()) {
            String n = trim(d);
            if (n == null) {
                continue;
            }
            n = n.toLowerCase(Locale.ROOT);
            if (!DOMAIN.matcher(n).matches()) {
                throw new SsoConfigException("이메일 도메인 형식이 올바르지 않아요: " + n);
            }
            if (!domains.contains(n)) {
                domains.add(n);
            }
        }
        if (String.join(",", domains).length() > 500) {
            throw new SsoConfigException("허용 이메일 도메인이 너무 많아요");
        }
        String claim = trim(r.empNoClaim());
        if (r.matchBy() == MatchBy.EMAIL && domains.isEmpty()) {
            throw new SsoConfigException("이메일로 연결하려면 허용 이메일 도메인을 하나 이상 넣어 주세요");
        }
        if (r.matchBy() == MatchBy.EMP_NO && (claim == null || !CLAIM.matcher(claim).matches())) {
            throw new SsoConfigException("사번이 들어 있는 ID 토큰 클레임 이름을 입력해 주세요(영문·숫자·_:.- 50자 이내)");
        }
        String bgEnter = trim(r.breakGlassEnterCd());
        String bgLogin = trim(r.breakGlassLoginId());
        if ((bgEnter == null) != (bgLogin == null)) {
            throw new SsoConfigException("비상용 계정은 회사와 아이디를 함께 입력해 주세요");
        }
        if (r.enforced() && !r.enabled()) {
            throw new SsoConfigException("SSO 를 켜야 비밀번호 로그인을 끌 수 있어요");
        }
        if (r.enforced() && bgEnter == null) {
            throw new SsoConfigException("비밀번호 로그인을 끄려면 비상용 그룹 관리자 계정을 하나 정해 주세요");
        }
        if (bgEnter != null && !configs.isActiveGroupAdminWithPassword(tenantId, bgEnter, bgLogin)) {
            throw new SsoConfigException("비상용 계정은 비밀번호가 설정된 사용 중 그룹 관리자여야 해요");
        }
        if (bgEnter != null && !companies.allows(bgEnter)) {
            throw new SsoConfigException("비상용 계정의 법인은 로그인할 수 있는 사용 중 법인이어야 해요");
        }
        old.ifPresent(o -> oidc.evict(o.issuer(), o.clientId()));
        if (r.enabled()) {
            try {
                oidc.evict(issuer, clientId);
                oidc.provider(issuer, clientId);
            } catch (OidcClient.OidcException e) {
                throw new SsoConfigException(e.getMessage());
            }
        }
        byte[] enc;
        int version;
        if (secret != null) {
            RrnCrypto.Sealed sealed = crypto.sealSecret(secret.getBytes(StandardCharsets.UTF_8), secretContext(tenantId));
            enc = sealed.cipherText();
            version = sealed.keyVersion();
        } else {
            enc = old.get().secretEnc();
            version = old.get().secretKeyVersion();
        }
        configs.save(new Stored(tenantId, issuer, clientId, enc, version, r.matchBy(),
                r.matchBy() == MatchBy.EMP_NO ? claim : null, r.matchBy() == MatchBy.EMAIL ? domains : List.of(),
                r.enabled(), r.enforced(), bgEnter, bgLogin), actorLoginId);
        return view(tenantId).orElseThrow();
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
