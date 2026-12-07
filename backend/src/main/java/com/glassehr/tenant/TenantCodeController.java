package com.glassehr.tenant;

import com.glassehr.auth.PublicApi;
import com.glassehr.sso.SsoService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인 전 고객사 식별(#153, docs/saas-design.md 2.3). 로그인 전에 부르므로 {@link PublicApi}다(쓰기는 CSRF 헤더 검사).
 * <ul>
 *   <li>GET /api/auth/tenant — 200 {tenantName, source(HOST·SESSION·CODE)}, 식별 전이면 204</li>
 *   <li>POST /api/auth/tenant {code} — 회사 코드 확인. 200 {tenantName, source}. 없는 코드·형식 오류는 같은 404 문구,
 *       응답은 {@code glassehr.saas.code-check-min-duration} 보다 빨리 나가지 않는다(있는 코드·없는 코드의 응답 시간으로
 *       존재 여부를 알 수 없게). 같은 IP 가 여러 번 틀리면 429({@link TenantCodeThrottle}). 서브도메인으로 고객사가 정해지는
 *       주소에서는 400. 실패는 서버 로그에 IP 와 함께 남긴다.</li>
 *   <li>DELETE /api/auth/tenant — 회사 코드로 정한 고객사를 지운다. 204</li>
 * </ul>
 * 고객사 상태(정지·해지)는 여기서 알리지 않는다. 비밀번호가 맞은 뒤 로그인 응답으로만 알린다(#151).
 */
@RestController
public class TenantCodeController {

    private static final Logger log = LoggerFactory.getLogger(TenantCodeController.class);
    static final String NOT_FOUND_MESSAGE = "회사 코드를 확인해 주세요";

    private final TenantRepository tenants;
    private final TenantIdentifier identifier;
    private final TenantCodeThrottle throttle;
    private final Duration minDuration;
    /** 고객사 SSO 상태(#205). WebMvcTest 처럼 빈이 없으면 꺼진 것으로 본다. */
    private SsoService ssoStatus;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSsoStatus(SsoService ssoStatus) {
        this.ssoStatus = ssoStatus;
    }

    public TenantCodeController(TenantRepository tenants, TenantIdentifier identifier, TenantCodeThrottle throttle,
            @Value("${glassehr.saas.code-check-min-duration:300ms}") Duration minDuration) {
        this.tenants = tenants;
        this.identifier = identifier;
        this.throttle = throttle;
        this.minDuration = minDuration.isNegative() ? Duration.ZERO : minDuration;
    }

    public record CodeRequest(String code) {
    }

    /** ssoEnabled·ssoEnforced: "회사 계정으로 로그인" 버튼과 비밀번호 칸 숨김(#205). 고객사가 정해진 뒤에만 알린다. */
    public record TenantView(String tenantName, TenantIdentifier.Source source, boolean ssoEnabled,
            boolean ssoEnforced) {
    }

    private TenantView view(Tenant t, TenantIdentifier.Source source) {
        SsoService.PublicStatus sso = ssoStatus == null ? new SsoService.PublicStatus(false, false)
                : ssoStatus.publicStatus(t.getTenantId());
        return new TenantView(t.getTenantName(), source, sso.enabled(), sso.enforced());
    }

    @GetMapping("/api/auth/tenant")
    @PublicApi
    public ResponseEntity<TenantView> current(HttpServletRequest req) {
        Optional<TenantView> view = identifier.identify(req).flatMap(i -> tenants.findById(i.tenantId())
                .map(t -> view(t, i.source())));
        return view.map(v -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/api/auth/tenant")
    @PublicApi
    public ResponseEntity<?> enterCode(@RequestBody(required = false) CodeRequest body, HttpServletRequest req) {
        long started = System.nanoTime();
        try {
            if (identifier.hostDecides(req)) {
                return error(HttpStatus.BAD_REQUEST, "이 주소에서는 회사 코드를 입력하지 않아요");
            }
            String ip = req.getRemoteAddr();
            if (throttle.blocked(ip)) {
                log.warn("회사 코드 확인 제한 중 ip={}", ip);
                return error(HttpStatus.TOO_MANY_REQUESTS, "회사 코드를 여러 번 잘못 입력했어요. 잠시 뒤 다시 시도해 주세요");
            }
            String slug = TenantIdentifier.normalizeCode(body == null ? null : body.code());
            Optional<Tenant> found = TenantIdentifier.isValidSlug(slug) ? tenants.findBySlug(slug) : Optional.empty();
            if (found.isEmpty()) {
                throttle.recordFailure(ip);
                // 입력값은 형식이 맞을 때만 남긴다(로그에 임의 문자열이 들어가지 않게).
                log.warn("회사 코드 확인 실패 ip={} code={}", ip, TenantIdentifier.isValidSlug(slug) ? slug : "(형식 오류)");
                return error(HttpStatus.NOT_FOUND, NOT_FOUND_MESSAGE);
            }
            Tenant t = found.get();
            req.getSession(true).setAttribute(TenantIdentifier.SESSION_PRE_LOGIN_TENANT, t.getTenantId());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(view(t, TenantIdentifier.Source.CODE));
        } finally {
            padUntil(started);
        }
    }

    @DeleteMapping("/api/auth/tenant")
    @PublicApi
    public ResponseEntity<Void> clear(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        if (session != null) {
            session.removeAttribute(TenantIdentifier.SESSION_PRE_LOGIN_TENANT);
        }
        return ResponseEntity.noContent().build();
    }

    /** 응답이 최소 시간보다 빨리 나가지 않게 기다린다. */
    private void padUntil(long startedNanos) {
        long remain = minDuration.toNanos() - (System.nanoTime() - startedNanos);
        if (remain <= 0) {
            return;
        }
        try {
            Thread.sleep(Duration.ofNanos(remain));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
