package com.glassehr.openapi;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.openapi.ApiKeyService.ApiKeyException;
import com.glassehr.openapi.ApiKeyService.CallLog;
import com.glassehr.openapi.ApiKeyService.IssueRequest;
import com.glassehr.openapi.ApiKeyService.IssuedKey;
import com.glassehr.openapi.ApiKeyService.KeyView;
import com.glassehr.openapi.ApiKeyService.KeysResponse;
import com.glassehr.tenant.TenantModules;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 고객사 API 키 관리(#203). 권한 {@link Permission#API_KEY_MANAGE}(GROUP_ADMIN, V065). 고객사는 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET /api/admin/api-keys — 세션 고객사의 키 목록(원문·해시 없음)과 고를 수 있는 범위</li>
 *   <li>POST /api/admin/api-keys — {name, scopes, expiresOn, rateLimitPerMin} 발급(201). 원문 apiKey 는 이 응답에서만</li>
 *   <li>DELETE /api/admin/api-keys/{keyId} — 폐기(이미 폐기면 409)</li>
 *   <li>GET /api/admin/api-keys/{keyId}/calls — 최근 호출 기록 100건</li>
 * </ul>
 * 다른 고객사 키 ID 는 404.
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@RequestMapping("/api/admin/api-keys")
@Screen("apiKeys")
public class ApiKeyController {

    private final ApiKeyService service;

    public ApiKeyController(ApiKeyService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @GetMapping
    public KeysResponse list(AuthUser user) {
        return service.list(user);
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @PostMapping
    public ResponseEntity<IssuedKey> issue(@RequestBody IssueRequest req, AuthUser user) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store").body(service.issue(user, req));
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @DeleteMapping("/{keyId}")
    public KeyView revoke(@PathVariable long keyId, AuthUser user) {
        return service.revoke(user, keyId);
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @GetMapping("/{keyId}/calls")
    public List<CallLog> calls(@PathVariable long keyId, AuthUser user) {
        return service.calls(user, keyId);
    }

    @ExceptionHandler(ApiKeyException.class)
    ResponseEntity<Map<String, String>> apiKey(ApiKeyException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "요청 형식이 올바르지 않아요"));
    }
}
