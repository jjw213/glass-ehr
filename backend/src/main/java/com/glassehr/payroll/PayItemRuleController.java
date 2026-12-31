package com.glassehr.payroll;

import com.glassehr.auth.*;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Objects;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-items/{id:[0-9]+}/rules")
@Screen("payItems")
public class PayItemRuleController {
    private final PayItemRules rules;
    private final PrivacyAccessLogger logger;

    public PayItemRuleController(PayItemRules rules, PrivacyAccessLogger logger) {
        this.rules = rules;
        this.logger = logger;
    }

    @GetMapping
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public List<PayItemRules.Entry> history(AuthUser user, @PathVariable long id, HttpServletRequest request) {
        var rows = rules.history(user, id);
        rows.stream().map(e -> e.rule().empId()).filter(Objects::nonNull).distinct().forEach(emp ->
                logger.log(user, emp, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                        PrivacyAccessLog.Result.SUCCESS, request.getRequestURI()));
        return rows;
    }

    @PostMapping
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    @BlockedDuringSupport
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public void add(AuthUser user, @PathVariable long id, @RequestBody PayItemRules.Rule rule) {
        rules.add(user, id, rule);
    }

    @DeleteMapping("/{ruleId:[0-9]+}")
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    @BlockedDuringSupport
    @Screen(value = "payItems", action = ScreenAction.DELETE)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public void revoke(AuthUser user, @PathVariable long id, @PathVariable long ruleId) {
        rules.revoke(user, id, ruleId);
    }
}
