package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/social-insurance/ledger/details")
@Screen(value = "socialInsurance", action = ScreenAction.VIEW)
public class InsuranceReconciliationController {
    private final InsuranceReconciliation service;
    private final PrivacyAccessLogger privacy;

    public InsuranceReconciliationController(InsuranceReconciliation service, PrivacyAccessLogger privacy) {
        this.service = service;
        this.privacy = privacy;
    }

    @GetMapping
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<List<InsuranceReconciliation.Row>> list(
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month, @RequestParam String insurance,
            AuthUser user, HttpServletRequest http) {
        var rows = service.rows(user.enterCd(), month, insurance);
        privacy.logEach(user, rows.stream().map(r -> r.member().empId()).toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }

    @PutMapping
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void save(@RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month, @RequestParam String insurance,
            @RequestBody InsuranceReconciliation.Review review, AuthUser user) {
        service.save(user, month, insurance, review);
    }

    @PostMapping("/export")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    public ResponseEntity<byte[]> export(@RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
            @RequestParam String insurance, @RequestBody Set<Long> selected, AuthUser user, HttpServletRequest http) {
        var rows = service.rows(user.enterCd(), month, insurance).stream()
                .filter(r -> selected.contains(r.member().empId())).toList();
        privacy.logEach(user, rows.stream().map(r -> r.member().empId()).toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD, http.getRequestURI());
        return InsuranceOverviewController.file("insurance-" + month + "-" + insurance,
                InsuranceReconciliation.csv(month, insurance, rows));
    }
}
