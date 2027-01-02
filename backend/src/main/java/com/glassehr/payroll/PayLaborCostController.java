package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여관리 &gt; 인건비 통계 API(#516). 법인은 세션에서만, 급여 담당 권한(PAYROLL_CLOSE). 읽기만 한다.
 * <ul>
 *   <li>GET /api/pay-labor-cost?from=YYYY-MM&amp;to=YYYY-MM&amp;basis=PERIOD|CURRENT&amp;groupBy=DEPT|GRADE|DEPT_GRADE</li>
 *   <li>GET /api/pay-labor-cost/export — 같은 조건의 엑셀(xlsx)</li>
 * </ul>
 * 금액이 집계에 들어간 사원마다 개인정보 조회·다운로드 로그를 남긴다(로그를 못 남기면 응답도 나가지 않는다).
 */
@RestController
@RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
@RequestMapping("/api/pay-labor-cost")
@Screen("payLaborCost")
public class PayLaborCostController {

    private final PayLaborCostService service;
    private final PrivacyAccessLogger privacyLog;

    public PayLaborCostController(PayLaborCostService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping
    public ResponseEntity<PayLaborCostService.Report> report(@RequestParam(required = false) String from,
            @RequestParam(required = false) String to, @RequestParam(required = false) String basis,
            @RequestParam(required = false) String groupBy, AuthUser user, HttpServletRequest http) {
        PayLaborCostService.Report r = service.report(user, from, to, basis, groupBy);
        privacyLog.logEach(user, r.empIds(), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(r);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) String from,
            @RequestParam(required = false) String to, @RequestParam(required = false) String basis,
            @RequestParam(required = false) String groupBy, AuthUser user, HttpServletRequest http)
            throws IOException {
        PayLaborCostService.Report r = service.report(user, from, to, basis, groupBy);
        privacyLog.logEach(user, r.empIds(), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD,
                http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("pay-labor-cost-" + r.fromMonth() + "-" + r.toMonth() + ".xlsx").build().toString())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(PayLaborCostService.xlsx(r));
    }
}
