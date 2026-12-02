package com.glassehr.openapi;

import com.glassehr.auth.RequiresModule;
import com.glassehr.openapi.ApiKeyService.Authentication;
import com.glassehr.tenant.TenantModuleResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * /open-api/v1/** 의 API 키 검사(#203). 세션·쿠키는 보지 않는다(키만 믿는다).
 * <ol>
 *   <li>{@code Authorization: Bearer <키>} 가 없거나, 없는 키·폐기·만료 키, 고객사 정지 등 → 401</li>
 *   <li>{@link RequiresScope} 가 없거나 키에 그 범위가 없으면 → 403(범위 밖 항목은 내주지 않는다)</li>
 *   <li>{@link RequiresModule} 모듈을 키의 고객사가 끄면 → 403 "구독하지 않은 기능이에요"(docs/saas-design.md 2.4)</li>
 *   <li>키별 분당 호출 한도를 넘으면 → 429</li>
 * </ol>
 * 키를 찾은 요청은 성공·거부 모두 tenant_api_call_log 에 남긴다. 읽기 전용이라 GET 만 받는다.
 */
public class OpenApiKeyInterceptor implements HandlerInterceptor {

    static final String ATTR = ApiKeyPrincipal.class.getName();
    /** 컨트롤러가 돌려준 행 수(감사 기록용). */
    public static final String ROW_COUNT_ATTR = OpenApiKeyInterceptor.class.getName() + ".rows";
    private static final String LOG_ATTR = OpenApiKeyInterceptor.class.getName() + ".log";
    static final String UNAUTHORIZED = "API 키가 없거나 쓸 수 없어요";
    static final String SCOPE_REJECT = "이 API 키의 권한 범위 밖이에요";
    static final String MODULE_REJECT = "구독하지 않은 기능이에요";
    static final String RATE_REJECT = "호출 한도를 넘었어요. 잠시 뒤 다시 시도해 주세요";
    private static final Logger LOG = LoggerFactory.getLogger(OpenApiKeyInterceptor.class);

    private final ApiKeyService keys;
    private final TenantModuleResolver modules;
    private final ApiKeyRateLimiter limiter;

    public OpenApiKeyInterceptor(ApiKeyService keys, TenantModuleResolver modules, ApiKeyRateLimiter limiter) {
        this.keys = keys;
        this.modules = modules;
        this.limiter = limiter;
    }

    /** 감사 기록할 키와 결과 코드. */
    private record Pending(long keyId, String tenantId, String enterCd, String result) {
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        Authentication auth = keys.authenticate(bearer(req));
        if (auth.principal() == null) {
            if (auth.keyId() != null) {
                req.setAttribute(LOG_ATTR, new Pending(auth.keyId(), auth.tenantId(), auth.enterCd(), auth.result()));
            } else {
                LOG.info("Open API 키 확인 실패: {} {}", req.getRemoteAddr(), req.getRequestURI());
            }
            res.setHeader("WWW-Authenticate", "Bearer");
            return rejectAndLog(req, res, HttpStatus.UNAUTHORIZED, UNAUTHORIZED);
        }
        ApiKeyPrincipal key = auth.principal();
        Pending pending = new Pending(key.keyId(), key.tenantId(), key.enterCd(), "OK");
        req.setAttribute(LOG_ATTR, pending);
        RequiresScope scope = hm.getMethodAnnotation(RequiresScope.class);
        if (scope == null || !key.scopes().contains(scope.value())) {
            req.setAttribute(LOG_ATTR, withResult(pending, "SCOPE_DENIED"));
            return rejectAndLog(req, res, HttpStatus.FORBIDDEN, SCOPE_REJECT);
        }
        String module = moduleOf(hm);
        if (module == null || !modules.enabledModules(key.tenantId()).contains(module)) {
            req.setAttribute(LOG_ATTR, withResult(pending, "MODULE_OFF"));
            return rejectAndLog(req, res, HttpStatus.FORBIDDEN, MODULE_REJECT);
        }
        if (!limiter.tryAcquire(key.keyId(), key.rateLimitPerMin())) {
            req.setAttribute(LOG_ATTR, withResult(pending, "RATE_LIMITED"));
            res.setHeader("Retry-After", "60");
            return rejectAndLog(req, res, HttpStatus.TOO_MANY_REQUESTS, RATE_REJECT);
        }
        req.setAttribute(ATTR, key);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
        if (!(req.getAttribute(LOG_ATTR) instanceof Pending p)) {
            return;
        }
        log(req, res, p);
    }

    private boolean rejectAndLog(HttpServletRequest req, HttpServletResponse res, HttpStatus status, String message)
            throws IOException {
        reject(res, status, message);
        if (req.getAttribute(LOG_ATTR) instanceof Pending p) {
            // preHandle=false 이면 Spring MVC가 afterCompletion을 부르지 않으므로 거부 직전에 남긴다.
            req.removeAttribute(LOG_ATTR);
            log(req, res, p);
        }
        return false;
    }

    private void log(HttpServletRequest req, HttpServletResponse res, Pending p) {
        int status = res.getStatus();
        String result = p.result();
        if ("OK".equals(result) && status >= 400) {
            result = status < 500 ? "BAD_REQUEST" : "ERROR";
        }
        Integer rows = req.getAttribute(ROW_COUNT_ATTR) instanceof Integer n ? n : null;
        try {
            keys.logCall(p.keyId(), p.tenantId(), p.enterCd(), req.getMethod(), req.getRequestURI(), status, result, rows,
                    req.getRemoteAddr());
        } catch (RuntimeException e) {
            LOG.error("Open API 호출 기록 실패 key={}", p.keyId(), e);
        }
    }

    private static Pending withResult(Pending p, String result) {
        return new Pending(p.keyId(), p.tenantId(), p.enterCd(), result);
    }

    static String moduleOf(HandlerMethod hm) {
        RequiresModule m = hm.getMethodAnnotation(RequiresModule.class);
        if (m == null) {
            m = AnnotatedElementUtils.findMergedAnnotation(ClassUtils.getUserClass(hm.getBeanType()), RequiresModule.class);
        }
        return m == null ? null : m.value();
    }

    private static String bearer(HttpServletRequest req) {
        String h = req.getHeader("Authorization");
        if (h == null || !h.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        return h.substring(7).strip();
    }

    private static boolean reject(HttpServletResponse res, HttpStatus status, String msg) throws IOException {
        res.setStatus(status.value());
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.getWriter().write("{\"error\":\"" + msg + "\"}"); // msg 는 위의 고정 문구(따옴표 없음)
        return false;
    }
}
