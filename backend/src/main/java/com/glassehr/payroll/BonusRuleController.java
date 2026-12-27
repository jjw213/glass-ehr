package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.BonusRuleService.SaveRequest;
import com.glassehr.payroll.BonusRuleStore.Row;
import com.glassehr.tenant.TenantModules;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여항목 관리 › 상여 지급 규칙 API(V150, 2026-12-27). 급여항목 관리 화면 권한(payItems)과 급여 담당 권한(PAYROLL_CLOSE).
 * <ul>
 *   <li>GET    /api/pay-bonus-rules — 규칙 목록</li>
 *   <li>POST   /api/pay-bonus-rules — 추가</li>
 *   <li>PUT    /api/pay-bonus-rules/{id} — 수정</li>
 *   <li>DELETE /api/pay-bonus-rules/{id} — 삭제(이미 계산한 급여 결과는 바뀌지 않음)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-bonus-rules")
@Screen("payItems")
public class BonusRuleController {

    private final BonusRuleService service;

    public BonusRuleController(BonusRuleService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping
    public List<Row> list(AuthUser user) {
        return service.list(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Row create(@RequestBody SaveRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/{id:[0-9]+}")
    public Row update(@PathVariable long id, @RequestBody SaveRequest req, AuthUser user) {
        return service.update(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payItems", action = ScreenAction.DELETE)
    @DeleteMapping("/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, AuthUser user) {
        service.delete(user, id);
    }
}
