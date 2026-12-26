package com.glassehr.ops;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 데모 데이터 다시 만들기 API(운영자 콘솔, {@link DemoDataService}). 데모 계정 비밀번호가 있는 데모 서버에서만 쓸 수 있다.
 * <ul>
 *   <li>GET /api/ops/demo-rebuild — {enabled}: 이 서버에서 쓸 수 있는지</li>
 *   <li>POST /api/ops/tenants/{tenantId}/demo-rebuild — {enterCd, keepLogins, confirm: "{tenantId} 데모"}. 사원·조직·업무 데이터를
 *       지우고 데모 데이터를 넣는다. 단계별 결과를 돌려준다.</li>
 * </ul>
 */
@RestController
@OpsApi
public class OpsDemoDataController {

    private final DemoDataService service;

    public OpsDemoDataController(DemoDataService service) {
        this.service = service;
    }

    @GetMapping("/api/ops/demo-rebuild")
    public ResponseEntity<Map<String, Boolean>> status(OpsUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("enabled", service.enabled()));
    }

    @PostMapping("/api/ops/tenants/{tenantId}/demo-rebuild")
    public ResponseEntity<?> rebuild(@PathVariable String tenantId, @RequestBody(required = false) DemoDataService.Request body,
            OpsUser user, HttpServletRequest req) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(service.rebuild(user, tenantId, body, req.getRemoteAddr()));
        } catch (DemoDataService.RebuildException e) {
            return ResponseEntity.status(e.status()).cacheControl(CacheControl.noStore()).body(Map.of("error", e.getMessage()));
        }
    }
}
