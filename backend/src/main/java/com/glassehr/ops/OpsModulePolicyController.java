package com.glassehr.ops;

import com.glassehr.tenant.ModulePolicies;
import com.glassehr.tenant.ModulePolicies.Change;
import com.glassehr.tenant.ModulePolicies.Item;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 모듈 구독 정책(#414) 운영자 API. 운영자 세션(비밀번호+TOTP, {@link OpsAuthInterceptor})만 부른다. 고객사 세션은 401.
 * <ul>
 *   <li>GET /api/ops/module-policies — 전체 기본값</li>
 *   <li>PUT /api/ops/module-policies/{moduleId}/{policyKey} {value} — 기본값 바꾸기</li>
 *   <li>GET /api/ops/tenants/{tenantId}/module-policies — 고객사에 지금 적용되는 값·출처</li>
 *   <li>PUT /api/ops/tenants/{tenantId}/module-policies/{moduleId}/{policyKey} {value} — 덮어쓰기(비우면 기본값)</li>
 * </ul>
 * 변경은 {@link OpsAudit}(MODULE_POLICY_CHANGE)에 전·후 값을 남긴다. 저장·검사는 {@link ModulePolicies}.
 */
@RestController
@OpsApi
public class OpsModulePolicyController {

    /** value 가 null·빈 값이면 고객사 덮어쓰기 지우기. */
    public record ValueRequest(String value) {
    }

    private final ModulePolicies policies;
    private final OpsAudit audit;

    public OpsModulePolicyController(ModulePolicies policies, OpsAudit audit) {
        this.policies = policies;
        this.audit = audit;
    }

    @GetMapping("/api/ops/module-policies")
    public ResponseEntity<List<Item>> defaults(OpsUser user) {
        return ok(policies.items(null).orElseThrow());
    }

    @PutMapping("/api/ops/module-policies/{moduleId}/{policyKey}")
    public ResponseEntity<List<Item>> setDefault(@PathVariable String moduleId, @PathVariable String policyKey,
            @RequestBody(required = false) ValueRequest body, OpsUser user, HttpServletRequest req) {
        Change c = policies.setDefault(moduleId, policyKey, body == null ? null : body.value(), user.loginId());
        audit.record(user.loginId(), null, OpsAudit.Action.MODULE_POLICY_CHANGE, detail("기본값", c),
                req.getRemoteAddr());
        return ok(policies.items(null).orElseThrow());
    }

    @GetMapping("/api/ops/tenants/{tenantId}/module-policies")
    public ResponseEntity<?> tenant(@PathVariable String tenantId, OpsUser user) {
        return policies.items(tenantId).<ResponseEntity<?>>map(OpsModulePolicyController::ok)
                .orElseGet(() -> error(HttpStatus.NOT_FOUND, "고객사를 찾을 수 없어요"));
    }

    @PutMapping("/api/ops/tenants/{tenantId}/module-policies/{moduleId}/{policyKey}")
    public ResponseEntity<?> setTenant(@PathVariable String tenantId, @PathVariable String moduleId,
            @PathVariable String policyKey, @RequestBody(required = false) ValueRequest body, OpsUser user,
            HttpServletRequest req) {
        Change c = policies.setTenant(tenantId, moduleId, policyKey, body == null ? null : body.value(),
                user.loginId());
        audit.record(user.loginId(), tenantId, OpsAudit.Action.MODULE_POLICY_CHANGE, detail("고객사", c),
                req.getRemoteAddr());
        return ok(policies.items(tenantId).orElseThrow());
    }

    /** 감사 기록 내용: "고객사 payroll.READONLY_DAYS (기본값)→30". 비어 있는 쪽은 (기본값). */
    static String detail(String scope, Change c) {
        return scope + " " + c.moduleId() + "." + c.policyKey() + " " + (c.before() == null ? "(기본값)" : c.before())
                + "→" + (c.after() == null ? "(기본값)" : c.after());
    }

    @ExceptionHandler(ModulePolicies.NotFoundException.class)
    ResponseEntity<Map<String, String>> notFound(ModulePolicies.NotFoundException e) {
        return error(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(ModulePolicies.InvalidException.class)
    ResponseEntity<Map<String, String>> invalid(ModulePolicies.InvalidException e) {
        return error(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    private static <T> ResponseEntity<T> ok(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String msg) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("error", msg));
    }
}
