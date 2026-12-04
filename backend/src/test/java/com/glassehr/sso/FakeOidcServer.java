package com.glassehr.sso;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.oauth2.sdk.pkce.CodeChallenge;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.oauth2.sdk.util.URLUtils;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 테스트용 가짜 OIDC 발급자(#205). JDK HttpServer 로 discovery·JWKS·토큰 주소를 띄우고, 인가 화면 대신
 * {@link #authorize}로 인가 요청 주소를 받아 코드를 발급한다. 토큰 주소는 client secret(basic)·PKCE verifier 를 검사하고
 * RS256 으로 서명한 ID 토큰을 준다. {@link #tamper}로 서명 키·aud·nonce 등을 바꿔 검증 실패를 만든다.
 */
public final class FakeOidcServer implements AutoCloseable {

    public static final String CLIENT_ID = "glass-ehr-test";
    public static final String CLIENT_SECRET = "fake-secret-only-for-tests";

    private record Grant(String redirectUri, String nonce, String challenge, Map<String, Object> claims) {
    }

    private final HttpServer server;
    private final RSAKey key;
    private final RSAKey otherKey;
    private final Map<String, Grant> codes = new ConcurrentHashMap<>();
    private volatile Consumer<JWTClaimsSet.Builder> tamper = b -> { };
    private volatile boolean signWithOtherKey;

    public FakeOidcServer() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("k1").generate();
        otherKey = new RSAKeyGenerator(2048).keyID("k1").generate();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/.well-known/openid-configuration", this::discovery);
        server.createContext("/jwks", ex -> send(ex, 200, new JWKSet(key.toPublicJWK()).toString()));
        server.createContext("/token", this::token);
        server.start();
    }

    public String issuer() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** ID 토큰 클레임을 바꾼다(검증 실패 사례). */
    public void tamper(Consumer<JWTClaimsSet.Builder> t) {
        this.tamper = t;
    }

    /** 공개하지 않은 키로 서명한다(서명 검증 실패 사례). */
    public void signWithOtherKey(boolean v) {
        this.signWithOtherKey = v;
    }

    /**
     * 사용자가 발급자 화면에서 로그인을 마친 것처럼 코드를 발급하고 콜백 주소(code·state 포함)를 돌려준다.
     *
     * @param claims ID 토큰에 넣을 추가 클레임(email, emp_no 등)
     */
    public URI authorize(URI authorizationRequest, Map<String, Object> claims) {
        Map<String, List<String>> q = URLUtils.parseParameters(authorizationRequest.getRawQuery());
        if (!"code".equals(first(q, "response_type")) || !CLIENT_ID.equals(first(q, "client_id"))
                || !"S256".equals(first(q, "code_challenge_method")) || first(q, "state") == null
                || first(q, "nonce") == null || first(q, "code_challenge") == null) {
            throw new IllegalStateException("인가 요청에 state·nonce·PKCE(S256)가 없어요: " + authorizationRequest);
        }
        String code = UUID.randomUUID().toString();
        codes.put(code, new Grant(first(q, "redirect_uri"), first(q, "nonce"), first(q, "code_challenge"),
                new HashMap<>(claims)));
        String redirect = first(q, "redirect_uri");
        return URI.create(redirect + (redirect.contains("?") ? "&" : "?") + "code=" + code + "&state="
                + java.net.URLEncoder.encode(first(q, "state"), StandardCharsets.UTF_8));
    }

    private void discovery(HttpExchange ex) throws IOException {
        String iss = issuer();
        send(ex, 200, "{\"issuer\":\"" + iss + "\",\"authorization_endpoint\":\"" + iss + "/authorize\","
                + "\"token_endpoint\":\"" + iss + "/token\",\"jwks_uri\":\"" + iss + "/jwks\","
                + "\"response_types_supported\":[\"code\"],\"subject_types_supported\":[\"public\"],"
                + "\"id_token_signing_alg_values_supported\":[\"RS256\"],"
                + "\"token_endpoint_auth_methods_supported\":[\"client_secret_basic\"],"
                + "\"code_challenge_methods_supported\":[\"S256\"]}");
    }

    private void token(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, List<String>> p = URLUtils.parseParameters(body);
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        String expected = "Basic " + Base64.getEncoder().encodeToString(
                (CLIENT_ID + ":" + CLIENT_SECRET).getBytes(StandardCharsets.UTF_8));
        if (!expected.equals(auth)) {
            send(ex, 401, "{\"error\":\"invalid_client\"}");
            return;
        }
        Grant g = codes.remove(first(p, "code"));
        String verifier = first(p, "code_verifier");
        if (g == null || !g.redirectUri().equals(first(p, "redirect_uri")) || verifier == null
                || !CodeChallenge.compute(CodeChallengeMethod.S256, new CodeVerifier(verifier)).getValue()
                        .equals(g.challenge())) {
            send(ex, 400, "{\"error\":\"invalid_grant\"}");
            return;
        }
        try {
            Date now = new Date();
            JWTClaimsSet.Builder b = new JWTClaimsSet.Builder().issuer(issuer()).audience(CLIENT_ID)
                    .subject("sub-" + UUID.randomUUID()).issueTime(now)
                    .expirationTime(new Date(now.getTime() + 300_000)).claim("nonce", g.nonce());
            g.claims().forEach(b::claim);
            tamper.accept(b);
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1")
                    .type(JOSEObjectType.JWT).build(), b.build());
            jwt.sign(new RSASSASigner(signWithOtherKey ? otherKey : key));
            send(ex, 200, "{\"access_token\":\"at\",\"token_type\":\"Bearer\",\"expires_in\":300,\"id_token\":\""
                    + jwt.serialize() + "\"}");
        } catch (Exception e) {
            send(ex, 500, "{\"error\":\"server_error\"}");
        }
    }

    private static String first(Map<String, List<String>> q, String name) {
        List<String> v = q.get(name);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    private static void send(HttpExchange ex, int status, String json) throws IOException {
        byte[] b = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
