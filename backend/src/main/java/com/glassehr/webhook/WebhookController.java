package com.glassehr.webhook;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import com.glassehr.webhook.WebhookService.DeliveryView;
import com.glassehr.webhook.WebhookService.RegisterRequest;
import com.glassehr.webhook.WebhookService.RegisteredWebhook;
import com.glassehr.webhook.WebhookService.WebhookException;
import com.glassehr.webhook.WebhookService.WebhookView;
import com.glassehr.webhook.WebhookService.WebhooksResponse;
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
 * 고객사 웹훅 관리(#204). Open API 와 같은 외부 연동이라 API 키 관리 권한({@link Permission#API_KEY_MANAGE},
 * GROUP_ADMIN)을 함께 쓴다. 고객사·법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET /api/admin/webhooks — 세션 고객사·현재 법인의 웹훅(비밀값 없음)과 고를 수 있는 이벤트</li>
 *   <li>POST /api/admin/webhooks — {url, events} 등록(201). 서명 비밀값 secret 은 이 응답에서만</li>
 *   <li>DELETE /api/admin/webhooks/{webhookId} — 해지(이미 해지면 409)</li>
 *   <li>GET /api/admin/webhooks/{webhookId}/deliveries — 최근 전송 기록 100건</li>
 *   <li>POST /api/admin/webhooks/{webhookId}/deliveries/{deliveryId}/resend — 수동 재전송</li>
 * </ul>
 * 다른 고객사·법인 웹훅 ID 는 404.
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@RequestMapping("/api/admin/webhooks")
// 아직 화면이 없다. 같은 API_KEY_MANAGE 관리 기능이라 API 키 화면 권한으로 본다.
@Screen("apiKeys")
public class WebhookController {

    private final WebhookService service;

    public WebhookController(WebhookService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @GetMapping
    public WebhooksResponse list(AuthUser user) {
        return service.list(user);
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @PostMapping
    public ResponseEntity<RegisteredWebhook> register(@RequestBody RegisterRequest req, AuthUser user) {
        return ResponseEntity.status(HttpStatus.CREATED).header("Cache-Control", "no-store")
                .body(service.register(user, req));
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @DeleteMapping("/{webhookId}")
    public WebhookView disable(@PathVariable long webhookId, AuthUser user) {
        return service.disable(user, webhookId);
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @GetMapping("/{webhookId}/deliveries")
    public List<DeliveryView> deliveries(@PathVariable long webhookId, AuthUser user) {
        return service.deliveries(user, webhookId);
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @PostMapping("/{webhookId}/deliveries/{deliveryId}/resend")
    public DeliveryView resend(@PathVariable long webhookId, @PathVariable long deliveryId, AuthUser user) {
        return service.resend(user, webhookId, deliveryId);
    }

    @ExceptionHandler(WebhookException.class)
    ResponseEntity<Map<String, String>> webhook(WebhookException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "요청 형식이 올바르지 않아요"));
    }
}
