package com.glassehr.sso;

import com.glassehr.webhook.WebhookUrlGuard;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.util.DefaultResourceRetriever;
import com.nimbusds.jose.util.ResourceRetriever;
import com.nimbusds.jwt.JWT;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.AuthorizationCodeGrant;
import com.nimbusds.oauth2.sdk.ParseException;
import com.nimbusds.oauth2.sdk.ResponseType;
import com.nimbusds.oauth2.sdk.Scope;
import com.nimbusds.oauth2.sdk.TokenRequest;
import com.nimbusds.oauth2.sdk.TokenResponse;
import com.nimbusds.oauth2.sdk.auth.ClientAuthentication;
import com.nimbusds.oauth2.sdk.auth.ClientAuthenticationMethod;
import com.nimbusds.oauth2.sdk.auth.ClientSecretBasic;
import com.nimbusds.oauth2.sdk.auth.ClientSecretPost;
import com.nimbusds.oauth2.sdk.auth.Secret;
import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import com.nimbusds.oauth2.sdk.http.HTTPResponse;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.AuthenticationRequest;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponse;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponseParser;
import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.net.ssl.SSLSocketFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * OIDC 인가 코드 흐름(#205). 프로토콜 처리는 모두 Nimbus oauth2-oidc-sdk 로 한다(직접 구현 금지):
 * 발급자 메타데이터(discovery), 인가 요청(state·nonce·PKCE S256), 토큰 교환(client secret), ID 토큰 검증
 * ({@link IDTokenValidator}: 서명(JWKS, RS256)·iss·aud·exp·iat·nonce).
 * <p>
 * 발급자·토큰·JWKS 주소는 고객사 관리자가 넣은 값이라 서버가 부르기 전에 {@link WebhookUrlGuard}로 https·내부 주소 금지를
 * 검사한다(SSRF). 가짜 OIDC 서버 테스트는 {@code glassehr.sso.allow-insecure-urls=true}로 이 검사를 끈다(운영 기본 false).
 * 메타데이터와 검증기(JWKS 캐시 포함)는 발급자·client id 마다 {@link #CACHE_TTL} 동안 재사용한다.
 */
@Component
public class OidcClient {

    private static final Logger log = LoggerFactory.getLogger(OidcClient.class);
    static final Duration CACHE_TTL = Duration.ofMinutes(10);
    private static final int TIMEOUT_MS = 5_000;
    private static final int JWKS_SIZE_LIMIT = 256 * 1024;
    private static final Scope SCOPE = new Scope("openid", "email", "profile");

    /** 발급자 하나와 그 ID 토큰 검증기. */
    public record Provider(OIDCProviderMetadata metadata, IDTokenValidator validator, Instant loadedAt) {
    }

    /** 사용자에게 보여 줄 실패. code 는 로그인 화면으로 돌려보낼 때 쓰는 값. */
    public static class OidcException extends RuntimeException {
        private final String code;

        public OidcException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private final WebhookUrlGuard guard;
    private final boolean allowInsecure;
    private final Clock clock;
    private final Map<String, Provider> cache = new ConcurrentHashMap<>();

    @Autowired
    public OidcClient(WebhookUrlGuard guard, @Value("${glassehr.sso.allow-insecure-urls:false}") boolean allowInsecure) {
        this(guard, allowInsecure, Clock.systemUTC());
    }

    OidcClient(WebhookUrlGuard guard, boolean allowInsecure, Clock clock) {
        this.guard = guard;
        this.allowInsecure = allowInsecure;
        this.clock = clock;
        if (allowInsecure) {
            log.warn("glassehr.sso.allow-insecure-urls=true: SSO 발급자 주소 검사(https·내부 주소 금지)를 끕니다. 테스트에서만 쓰세요");
        }
    }

    /** 발급자 주소 검사(설정 저장 때·부르기 전). 통과하지 못하면 {@link OidcException}(code SSO_BAD_URL, 사용자용 문장). */
    public URI checkUrl(String url) {
        try {
            if (allowInsecure) {
                URI u = URI.create(url.strip());
                if (!"http".equals(u.getScheme()) && !"https".equals(u.getScheme())) {
                    throw new OidcException("SSO_BAD_URL", "http(s) 주소만 쓸 수 있어요");
                }
                return u;
            }
            return guard.check(url);
        } catch (WebhookUrlGuard.RejectedUrlException e) {
            throw new OidcException("SSO_BAD_URL", e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new OidcException("SSO_BAD_URL", "주소 형식이 올바르지 않아요");
        }
    }

    /** 발급자 메타데이터와 검증기. 캐시에 없거나 오래됐으면 discovery 로 다시 읽는다. */
    public Provider provider(String issuer, String clientId) {
        String key = issuer + "\n" + clientId;
        Provider p = cache.get(key);
        if (p != null && p.loadedAt().plus(CACHE_TTL).isAfter(clock.instant())) {
            return p;
        }
        p = load(issuer, clientId);
        cache.put(key, p);
        return p;
    }

    /** 설정이 바뀌면 그 발급자 캐시를 버린다. */
    public void evict(String issuer, String clientId) {
        cache.remove(issuer + "\n" + clientId);
    }

    private Provider load(String issuer, String clientId) {
        URI issuerUri = checkUrl(issuer);
        URI discovery = URI.create(issuer.endsWith("/") ? issuer + ".well-known/openid-configuration"
                : issuer + "/.well-known/openid-configuration");
        try {
            HTTPResponse res = send(new HTTPRequest(HTTPRequest.Method.GET, discovery));
            if (!res.indicatesSuccess()) {
                throw new OidcException("SSO_FAILED", "발급자 설정을 읽지 못했어요(HTTP " + res.getStatusCode() + ")");
            }
            OIDCProviderMetadata meta = OIDCProviderMetadata.parse(res.getBody());
            // OpenID Connect Discovery 1.0 4.3: 응답의 issuer 는 요청한 발급자와 정확히 같아야 한다.
            if (!new Issuer(issuerUri.toString()).equals(meta.getIssuer())) {
                throw new OidcException("SSO_FAILED", "발급자 설정의 issuer 가 입력한 발급자와 달라요");
            }
            checkUrl(meta.getTokenEndpointURI().toString());
            checkUrl(meta.getJWKSetURI().toString());
            ResourceRetriever jwks = url -> {
                if (allowInsecure) {
                    return new DefaultResourceRetriever(TIMEOUT_MS, TIMEOUT_MS, JWKS_SIZE_LIMIT).retrieveResource(url);
                }
                WebhookUrlGuard.CheckedUrl checked = checked(url.toString());
                return new DefaultResourceRetriever(TIMEOUT_MS, TIMEOUT_MS, JWKS_SIZE_LIMIT, true,
                        new PinnedSslSocketFactory(checked.address())).retrieveResource(url);
            };
            IDTokenValidator validator = new IDTokenValidator(meta.getIssuer(), new ClientID(clientId),
                    JWSAlgorithm.RS256, meta.getJWKSetURI().toURL(), jwks);
            return new Provider(meta, validator, clock.instant());
        } catch (IOException | ParseException | NullPointerException | IllegalArgumentException e) {
            // 발급자 응답 원문은 남기지 않는다(비밀값이 섞일 수 있음).
            log.warn("SSO 발급자 설정 읽기 실패 issuer={} cause={}", issuer, e.getClass().getSimpleName());
            throw new OidcException("SSO_FAILED", "발급자 설정을 읽지 못했어요. 발급자 주소를 확인해 주세요");
        }
    }

    /** 인가 요청 주소(브라우저를 보낼 곳). state·nonce·PKCE(S256)를 넣는다. */
    public URI authorizationUri(Provider p, String clientId, URI redirectUri, State state, Nonce nonce,
            CodeVerifier verifier) {
        return new AuthenticationRequest.Builder(ResponseType.CODE, SCOPE, new ClientID(clientId), redirectUri)
                .endpointURI(p.metadata().getAuthorizationEndpointURI())
                .state(state)
                .nonce(nonce)
                .codeChallenge(verifier, CodeChallengeMethod.S256)
                .build()
                .toURI();
    }

    /**
     * 인가 코드를 토큰으로 바꾸고(PKCE code_verifier 와 함께) ID 토큰을 검증해 클레임을 돌려준다.
     * 서명·iss·aud·exp·nonce 중 하나라도 맞지 않으면 {@link OidcException}.
     */
    public IDTokenClaimsSet exchange(Provider p, String clientId, String clientSecret, String code, URI redirectUri,
            CodeVerifier verifier, Nonce nonce) {
        ClientID id = new ClientID(clientId);
        Secret secret = new Secret(clientSecret);
        List<ClientAuthenticationMethod> methods = p.metadata().getTokenEndpointAuthMethods();
        // 발급자가 client_secret_post 만 받으면 그것을, 아니면 기본 client_secret_basic(RFC 6749 2.3.1 권장)을 쓴다.
        ClientAuthentication auth = methods != null && !methods.contains(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                && methods.contains(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                ? new ClientSecretPost(id, secret) : new ClientSecretBasic(id, secret);
        TokenRequest req = new TokenRequest(p.metadata().getTokenEndpointURI(), auth,
                new AuthorizationCodeGrant(new AuthorizationCode(code), redirectUri, verifier));
        JWT idToken;
        try {
            TokenResponse res = OIDCTokenResponseParser.parse(send(req.toHTTPRequest()));
            if (!res.indicatesSuccess()) {
                log.warn("SSO 토큰 교환 거부 error={}", res.toErrorResponse().getErrorObject().getCode());
                throw new OidcException("SSO_FAILED", "회사 계정 로그인을 마치지 못했어요");
            }
            idToken = ((OIDCTokenResponse) res.toSuccessResponse()).getOIDCTokens().getIDToken();
        } catch (IOException | ParseException | ClassCastException e) {
            log.warn("SSO 토큰 교환 실패 cause={}", e.getClass().getSimpleName());
            throw new OidcException("SSO_FAILED", "회사 계정 로그인을 마치지 못했어요");
        }
        if (idToken == null) {
            throw new OidcException("SSO_FAILED", "회사 계정 로그인을 마치지 못했어요");
        }
        try {
            return p.validator().validate(idToken, nonce);
        } catch (BadJOSEException | JOSEException e) {
            log.warn("SSO ID 토큰 검증 실패 cause={}", e.getMessage());
            throw new OidcException("SSO_FAILED", "회사 계정 로그인을 마치지 못했어요");
        }
    }

    private HTTPResponse send(HTTPRequest req) throws IOException {
        req.setConnectTimeout(TIMEOUT_MS);
        req.setReadTimeout(TIMEOUT_MS);
        // 리디렉트는 따라가지 않는다(검사한 주소 밖으로 나가지 않게).
        req.setFollowRedirects(false);
        if (!allowInsecure) {
            WebhookUrlGuard.CheckedUrl checked = checked(req.getURI().toString());
            req.setSSLSocketFactory(new PinnedSslSocketFactory(checked.address()));
        }
        return req.send();
    }

    private WebhookUrlGuard.CheckedUrl checked(String url) {
        try {
            return guard.checkForConnection(url);
        } catch (WebhookUrlGuard.RejectedUrlException e) {
            throw new OidcException("SSO_BAD_URL", e.getMessage());
        }
    }

    /** 원래 호스트명으로 TLS를 검증하되 실제 소켓은 URL 검사에서 확인한 주소에만 연결한다. */
    private static final class PinnedSslSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate = (SSLSocketFactory) SSLSocketFactory.getDefault();
        private final InetAddress address;

        private PinnedSslSocketFactory(InetAddress address) {
            this.address = address;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return delegate.createSocket(address, port);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
            return delegate.createSocket(address, port, local, localPort);
        }

        @Override
        public Socket createSocket(InetAddress ignored, int port) throws IOException {
            return delegate.createSocket(address, port);
        }

        @Override
        public Socket createSocket(InetAddress ignored, int port, InetAddress local, int localPort)
                throws IOException {
            return delegate.createSocket(address, port, local, localPort);
        }

        @Override
        public Socket createSocket(Socket socket, String host, int port, boolean autoClose)
                throws IOException {
            if (socket == null || !socket.isConnected() || !address.equals(socket.getInetAddress())) {
                if (socket != null) {
                    socket.close();
                }
                socket = new Socket(address, port);
            }
            return delegate.createSocket(socket, host, port, autoClose);
        }
    }
}
