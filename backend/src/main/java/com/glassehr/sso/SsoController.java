package com.glassehr.sso;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.LoginController;
import com.glassehr.auth.LoginService;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PublicApi;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantIdentifier;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 고객사 SSO(OIDC) 로그인(#205).
 * <ul>
 *   <li>GET /api/auth/sso/start?enterCd= — 로그인 전 공개. 식별된 고객사의 SSO 가 켜져 있으면 302 로 발급자 인가 주소로
 *       보낸다(state·nonce·PKCE 는 세션에만). 못 하면 302 로 로그인 화면({@code ?sso_error=코드}).</li>
 *   <li>GET /api/auth/sso/callback?code=&state= — 발급자가 돌려보내는 곳. 성공하면 새 세션을 만들고 화면으로 302.
 *       실패 코드: SSO_STATE(만료·위조), SSO_FAILED(토큰 교환·검증 실패), SSO_NO_MATCH(연결된 사원·계정 없음),
 *       SSO_NOT_ENABLED, LOCKED, TENANT_UNAVAILABLE, SSO_DENIED(사용자가 발급자 화면에서 취소).</li>
 *   <li>GET·PUT /api/admin/sso — 세션 고객사의 설정(ENTER_COMPANY_MANAGE = 그룹 관리자). client secret 은 응답에 없다.
 *       redirectUri 는 발급자에 등록할 콜백 주소다.</li>
 * </ul>
 * 고객사는 요청으로 받지 않는다(로그인 전 식별 또는 세션, docs/saas-design.md 2.3).
 */
@RestController
public class SsoController {

    static final String SESSION_PENDING = "glassehr.sso.pending";
    static final String CALLBACK_PATH = "/api/auth/sso/callback";

    private final SsoService service;
    private final TenantIdentifier tenants;
    private final String publicBaseUrl;
    private final String afterLoginPath;

    public SsoController(SsoService service, TenantIdentifier tenants,
            @Value("${glassehr.sso.public-base-url:}") String publicBaseUrl,
            @Value("${glassehr.sso.after-login-path:/}") String afterLoginPath) {
        this.service = service;
        this.tenants = tenants;
        this.publicBaseUrl = publicBaseUrl == null ? "" : publicBaseUrl.strip().replaceAll("/+$", "");
        this.afterLoginPath = afterLoginPath.startsWith("/") ? afterLoginPath : "/" + afterLoginPath;
    }

    @GetMapping("/api/auth/sso/start")
    @PublicApi
    public ResponseEntity<Void> start(@RequestParam(required = false) String enterCd, HttpServletRequest req) {
        String tenantId = tenants.tenantIdOf(req);
        if (tenantId == null) {
            return back("TENANT_REQUIRED");
        }
        try {
            SsoService.Started s = service.start(tenantId, enterCd, redirectUri(req));
            req.getSession(true).setAttribute(SESSION_PENDING, s.pending());
            return redirect(s.authorizationUri());
        } catch (OidcClient.OidcException e) {
            return back(e.code());
        }
    }

    @GetMapping(CALLBACK_PATH)
    @PublicApi
    public ResponseEntity<Void> callback(@RequestParam(required = false) String code,
            @RequestParam(required = false) String state, @RequestParam(required = false) String error,
            HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        SsoService.Pending pending = null;
        if (session != null && session.getAttribute(SESSION_PENDING) instanceof SsoService.Pending p) {
            pending = p;
            // 한 번만 쓴다(같은 state 로 다시 부르면 SSO_STATE).
            session.removeAttribute(SESSION_PENDING);
        }
        if (error != null) {
            return back("SSO_DENIED");
        }
        try {
            LoginService.Result r = service.complete(pending, tenants.tenantIdOf(req), state, code, req.getRemoteAddr());
            switch (r.outcome()) {
                case SUCCESS:
                    LoginController.startSession(req, r);
                    // 비밀번호 로그인과 달리 SSO 는 레거시 Node 인증을 교체할 자격 증명이 없다. 이전 사용자의
                    // ghr_session 이 남으면 Spring 사용자와 Node 결재·휴가 주체가 섞이므로 브라우저에서 폐기한다.
                    return redirectAfterSso(URI.create(afterLoginPath));
                case LOCKED:
                    return back("LOCKED");
                case TENANT_UNAVAILABLE:
                    return back("TENANT_UNAVAILABLE");
                default:
                    return back("SSO_NO_MATCH");
            }
        } catch (OidcClient.OidcException e) {
            return back(e.code());
        }
    }

    public record AdminView(SsoService.ConfigView config, String redirectUri) {
    }

    @GetMapping("/api/admin/sso")
    @Screen("sso")
    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.ENTER_COMPANY_MANAGE)
    public ResponseEntity<AdminView> get(AuthUser user, HttpServletRequest req) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new AdminView(service.view(user.tenantId()).orElse(null), redirectUri(req).toString()));
    }

    @PutMapping("/api/admin/sso")
    @Screen("sso")
    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.ENTER_COMPANY_MANAGE)
    @BlockedDuringSupport
    public ResponseEntity<AdminView> put(@RequestBody(required = false) SsoService.SaveRequest body, AuthUser user,
            HttpServletRequest req) {
        SsoService.ConfigView v = service.save(user.tenantId(), body, user.loginId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new AdminView(v, redirectUri(req).toString()));
    }

    @ExceptionHandler(SsoService.SsoConfigException.class)
    ResponseEntity<Map<String, String>> badConfig(SsoService.SsoConfigException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", e.getMessage()));
    }

    /** 발급자에 등록할 콜백 주소. 프록시 뒤라면 glassehr.sso.public-base-url 로 정한다. */
    URI redirectUri(HttpServletRequest req) {
        if (!publicBaseUrl.isEmpty()) {
            return URI.create(publicBaseUrl + CALLBACK_PATH);
        }
        return ServletUriComponentsBuilder.fromContextPath(req).path(CALLBACK_PATH).build().toUri();
    }

    private ResponseEntity<Void> back(String code) {
        return redirect(UriComponentsBuilder.fromPath(afterLoginPath).queryParam("sso_error", code).build().toUri());
    }

    private static ResponseEntity<Void> redirect(URI to) {
        return ResponseEntity.status(HttpStatus.FOUND).location(to).cacheControl(CacheControl.noStore()).build();
    }

    static ResponseEntity<Void> redirectAfterSso(URI to) {
        ResponseCookie expiredLegacySession = ResponseCookie.from("ghr_session", "")
                .path("/").httpOnly(true).sameSite("Lax").maxAge(Duration.ZERO).build();
        return ResponseEntity.status(HttpStatus.FOUND).location(to).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.SET_COOKIE, expiredLegacySession.toString()).build();
    }
}
