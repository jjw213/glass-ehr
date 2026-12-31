package com.glassehr.payroll;

import com.glassehr.auth.*;
import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Set;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/pay-runs/{id:[0-9]+}/transfers")
@RequiresModule(TenantModules.PAYROLL)
@RequiresModuleOption(TenantModuleOptions.BANK_TRANSFER)
@Screen("payRuns")
@BlockedDuringSupport
public class PayTransferController {
    private final PayTransferService service;

    public PayTransferController(PayTransferService service) {
        this.service = service;
    }

    @PostMapping("/preview")
    @ReadOnlyQuery
    @Screen(value = "payRuns", action = ScreenAction.VIEW)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<PayTransferService.View> preview(@PathVariable long id, @RequestBody Set<Long> excluded,
            AuthUser user, HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.preview(user, id, excluded, http.getRequestURI()));
    }

    @PostMapping("/export")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_ACCOUNT, action = PrivacyAccessLog.Action.DOWNLOAD)
    public ResponseEntity<byte[]> export(@PathVariable long id, @RequestBody PayTransferService.Request request,
            AuthUser user, HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=pay-transfer-" + id + ".xlsx")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(service.export(user, id, request, http.getRequestURI()));
    }
}
