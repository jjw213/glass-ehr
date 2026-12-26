package com.glassehr.employee;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.employee.EmpNoRuleService.RuleRequest;
import com.glassehr.employee.EmpNoRuleService.RuleView;
import com.glassehr.tenant.TenantModules;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 법인별 사번 규칙 API(V143). 회사 설정 화면에서 쓴다. 법인은 세션의 현재 법인만.
 * <ul>
 *   <li>GET /api/enter-settings/emp-no-rule — 지금 규칙(없으면 기본 형식)과 예시 사번</li>
 *   <li>PUT /api/enter-settings/emp-no-rule — {pattern, seqDigits} 저장. pattern 이 비면 기본 형식으로 되돌림</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@RequestMapping("/api/enter-settings/emp-no-rule")
@Screen("enterSettings")
public class EmpNoRuleController {

    private final EmpNoRuleService service;

    public EmpNoRuleController(EmpNoRuleService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @GetMapping
    public RuleView get(AuthUser user) {
        return service.view(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PutMapping
    public RuleView save(@RequestBody RuleRequest req, AuthUser user) {
        return service.save(user.enterCd(), req, user.loginId());
    }

    @ExceptionHandler(EmployeeException.class)
    ResponseEntity<Map<String, String>> error(EmployeeException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }
}
