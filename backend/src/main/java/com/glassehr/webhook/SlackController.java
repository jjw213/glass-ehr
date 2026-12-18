package com.glassehr.webhook;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import com.glassehr.webhook.SlackService.AdminView;
import com.glassehr.webhook.SlackService.SaveRequest;
import com.glassehr.webhook.WebhookService.WebhookException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 고객사 슬랙 알림 설정(#208). 웹훅(#204)과 같은 외부 연동이라 API 키 관리 권한({@link Permission#API_KEY_MANAGE},
 * GROUP_ADMIN)을 쓴다. 고객사는 세션에서만 꺼낸다(설정은 고객사당 하나라 ID 를 받지 않는다).
 * <ul>
 *   <li>GET /api/admin/slack — 설정(주소는 있는지만)·고를 수 있는 알림 종류·현재 법인의 최근 전송 기록</li>
 *   <li>PUT /api/admin/slack — {webhookUrl, events, sensitiveLeaveLabel, enabled} 저장. 주소를 비우면 저장된 주소 유지</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@RequestMapping("/api/admin/slack")
// 아직 화면이 없다. 같은 API_KEY_MANAGE 관리 기능이라 API 키 화면 권한으로 본다.
@Screen("apiKeys")
public class SlackController {

    private final SlackService service;

    public SlackController(SlackService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @GetMapping
    public AdminView get(AuthUser user) {
        return service.view(user);
    }

    @RequiresPermission(Permission.API_KEY_MANAGE)
    @PutMapping
    public AdminView save(@RequestBody SaveRequest req, AuthUser user) {
        return service.save(user, req);
    }

    @ExceptionHandler(WebhookException.class)
    ResponseEntity<Map<String, String>> slack(WebhookException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "요청 형식이 올바르지 않아요"));
    }
}
