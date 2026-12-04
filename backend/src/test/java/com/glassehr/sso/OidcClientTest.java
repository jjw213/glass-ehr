package com.glassehr.sso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.oauth2.sdk.util.URLUtils;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet;
import java.net.URI;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 가짜 OIDC 서버로 Nimbus 흐름(state·nonce·PKCE·서명·aud·iss) 검증(#205). */
class OidcClientTest {

    private static final URI REDIRECT = URI.create("http://localhost/api/auth/sso/callback");

    private FakeOidcServer idp;
    private OidcClient client;

    @BeforeEach
    void setUp() throws Exception {
        idp = new FakeOidcServer();
        client = new OidcClient(null, true);
    }

    @AfterEach
    void tearDown() {
        idp.close();
    }

    private String codeFor(OidcClient.Provider p, State state, Nonce nonce, CodeVerifier v) {
        URI auth = client.authorizationUri(p, FakeOidcServer.CLIENT_ID, REDIRECT, state, nonce, v);
        URI cb = idp.authorize(auth, Map.of("email", "kim@example.com"));
        Map<String, List<String>> q = URLUtils.parseParameters(cb.getRawQuery());
        assertThat(q.get("state")).containsExactly(state.getValue());
        return q.get("code").get(0);
    }

    @Test
    void 정상_흐름이면_검증된_클레임을_준다() {
        OidcClient.Provider p = client.provider(idp.issuer(), FakeOidcServer.CLIENT_ID);
        State state = new State();
        Nonce nonce = new Nonce();
        CodeVerifier v = new CodeVerifier();
        IDTokenClaimsSet c = client.exchange(p, FakeOidcServer.CLIENT_ID, FakeOidcServer.CLIENT_SECRET,
                codeFor(p, state, nonce, v), REDIRECT, v, nonce);
        assertThat(c.getStringClaim("email")).isEqualTo("kim@example.com");
    }

    @Test
    void PKCE_verifier_가_다르면_거부() {
        OidcClient.Provider p = client.provider(idp.issuer(), FakeOidcServer.CLIENT_ID);
        Nonce nonce = new Nonce();
        String code = codeFor(p, new State(), nonce, new CodeVerifier());
        assertThatThrownBy(() -> client.exchange(p, FakeOidcServer.CLIENT_ID, FakeOidcServer.CLIENT_SECRET, code,
                REDIRECT, new CodeVerifier(), nonce)).isInstanceOf(OidcClient.OidcException.class);
    }

    @Test
    void nonce_가_다르면_거부() {
        OidcClient.Provider p = client.provider(idp.issuer(), FakeOidcServer.CLIENT_ID);
        CodeVerifier v = new CodeVerifier();
        String code = codeFor(p, new State(), new Nonce(), v);
        assertThatThrownBy(() -> client.exchange(p, FakeOidcServer.CLIENT_ID, FakeOidcServer.CLIENT_SECRET, code,
                REDIRECT, v, new Nonce())).isInstanceOf(OidcClient.OidcException.class);
    }

    @Test
    void 공개하지_않은_키로_서명하면_거부() {
        idp.signWithOtherKey(true);
        OidcClient.Provider p = client.provider(idp.issuer(), FakeOidcServer.CLIENT_ID);
        Nonce nonce = new Nonce();
        CodeVerifier v = new CodeVerifier();
        String code = codeFor(p, new State(), nonce, v);
        assertThatThrownBy(() -> client.exchange(p, FakeOidcServer.CLIENT_ID, FakeOidcServer.CLIENT_SECRET, code,
                REDIRECT, v, nonce)).isInstanceOf(OidcClient.OidcException.class);
    }

    @Test
    void 다른_client_의_토큰_aud_면_거부() {
        idp.tamper(b -> b.audience("other-client"));
        OidcClient.Provider p = client.provider(idp.issuer(), FakeOidcServer.CLIENT_ID);
        Nonce nonce = new Nonce();
        CodeVerifier v = new CodeVerifier();
        String code = codeFor(p, new State(), nonce, v);
        assertThatThrownBy(() -> client.exchange(p, FakeOidcServer.CLIENT_ID, FakeOidcServer.CLIENT_SECRET, code,
                REDIRECT, v, nonce)).isInstanceOf(OidcClient.OidcException.class);
    }

    @Test
    void 만료된_토큰이면_거부() {
        idp.tamper(b -> b.expirationTime(new java.util.Date(System.currentTimeMillis() - 3_600_000)));
        OidcClient.Provider p = client.provider(idp.issuer(), FakeOidcServer.CLIENT_ID);
        Nonce nonce = new Nonce();
        CodeVerifier v = new CodeVerifier();
        String code = codeFor(p, new State(), nonce, v);
        assertThatThrownBy(() -> client.exchange(p, FakeOidcServer.CLIENT_ID, FakeOidcServer.CLIENT_SECRET, code,
                REDIRECT, v, nonce)).isInstanceOf(OidcClient.OidcException.class);
    }

    @Test
    void client_secret_이_틀리면_거부() {
        OidcClient.Provider p = client.provider(idp.issuer(), FakeOidcServer.CLIENT_ID);
        Nonce nonce = new Nonce();
        CodeVerifier v = new CodeVerifier();
        String code = codeFor(p, new State(), nonce, v);
        assertThatThrownBy(() -> client.exchange(p, FakeOidcServer.CLIENT_ID, "wrong", code, REDIRECT, v, nonce))
                .isInstanceOf(OidcClient.OidcException.class);
    }

    @Test
    void 운영_기본값은_http_발급자와_내부_주소를_거부() {
        OidcClient strict = new OidcClient(new com.glassehr.webhook.WebhookUrlGuard(), false);
        assertThatThrownBy(() -> strict.checkUrl(idp.issuer())).isInstanceOf(OidcClient.OidcException.class);
        assertThatThrownBy(() -> strict.checkUrl("https://169.254.169.254/")).isInstanceOf(OidcClient.OidcException.class);
    }
}
