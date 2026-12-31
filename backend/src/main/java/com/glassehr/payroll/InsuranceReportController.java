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
import com.glassehr.payroll.InsuranceReportService.Item;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/social-insurance/reports")
@Screen("socialInsurance")
public class InsuranceReportController {
    private final InsuranceReportService service;
    private final PrivacyAccessLogger privacy;

    public InsuranceReportController(InsuranceReportService service, PrivacyAccessLogger privacy) {
        this.service = service;
        this.privacy = privacy;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping
    public ResponseEntity<List<Item>> list(AuthUser user, HttpServletRequest http) {
        var rows = service.list(user, null, null, null);
        log(user, rows, PrivacyAccessLog.Action.VIEW, http);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.WRITE)
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void save(@RequestBody InsuranceReportService.Review review, AuthUser user) {
        service.save(user, review);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String insurance,
            @RequestParam(required = false) String site, @RequestParam(required = false) String type,
            AuthUser user, HttpServletRequest http) {
        var rows = service.list(user, insurance, site, type);
        log(user, rows, PrivacyAccessLog.Action.DOWNLOAD, http);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=insurance-review.csv")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(InsuranceReportService.csv(rows).getBytes(StandardCharsets.UTF_8));
    }

    private void log(AuthUser user, List<Item> rows, PrivacyAccessLog.Action action, HttpServletRequest http) {
        privacy.logEach(user, rows.stream().map(i -> i.key().empId()).distinct().toList(),
                PrivacyAccessLog.Item.PAY_INFO, action, http.getRequestURI());
    }
}
