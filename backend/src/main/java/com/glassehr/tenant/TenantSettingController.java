package com.glassehr.tenant;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.EnterSettingService.SettingException;
import com.glassehr.tenant.TenantSettingService.SettingsView;
import com.glassehr.tenant.TenantSettingService.UpdateRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 고객사 설정 API(#172).
 * <ul>
 *   <li>GET /api/tenant-settings — 현재 고객사의 설정(값·기본값·범위)</li>
 *   <li>PUT /api/tenant-settings/{key} — {value} 저장</li>
 * </ul>
 * 권한: 그룹 관리자만({@link Permission#ENTER_COMPANY_MANAGE}, 고객사 안 법인 관리와 같은 권한). 고객사는 세션의 현재
 * 고객사만 쓴다(본문·쿼리로 받지 않음) — 다른 고객사 설정은 읽거나 바꿀 길이 없다.
 */
@RequiresModule(TenantModules.SYSTEM)
@RestController
@RequestMapping("/api/tenant-settings")
// 회사 설정 화면의 고객사 설정 카드(그룹 관리자). 그룹 관리자는 법인 관리 화면 권한으로도 쓴다(지금 ENTER_COMPANY_MANAGE 와 같게).
@Screen({"enterSettings", "enterCompanies"})
public class TenantSettingController {

    private final TenantSettingService service;

    public TenantSettingController(TenantSettingService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.ENTER_COMPANY_MANAGE)
    @GetMapping
    public SettingsView list(AuthUser user) {
        return service.list(user.tenantId());
    }

    @RequiresPermission(Permission.ENTER_COMPANY_MANAGE)
    @PutMapping("/{key}")
    public SettingsView update(@PathVariable String key, @RequestBody UpdateRequest req, AuthUser user) {
        return service.update(user.tenantId(), key, req, user.loginId());
    }

    @ExceptionHandler(SettingException.class)
    ResponseEntity<Map<String, String>> setting(SettingException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "요청 형식이 올바르지 않아요(값은 정수)"));
    }
}
