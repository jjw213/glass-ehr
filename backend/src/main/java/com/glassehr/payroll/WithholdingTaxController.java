package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresModuleOption;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.payroll.PayPaymentDataService.MapSave;
import com.glassehr.payroll.PayPaymentDataStore.PayerMap;
import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 급여관리 &gt; 원천세 신고(#554): 공통 지급 자료와 지급자 매핑. 원천세 옵션이 꺼지면 403. 간이지급명세서는 같은 서비스를
 * {@link SimplePayStmtController}가 다른 옵션·화면으로 연다(옵션 없이 공통 자료를 읽는 API 는 두지 않는다, 설계 4장).
 * 신고서 작성·마감은 후속 이슈(설계 5장 3번). 법인은 세션에서만 얻는다.
 */
@RestController
@RequestMapping("/api/withholding-tax")
@RequiresModule(TenantModules.PAYROLL)
@RequiresModuleOption(TenantModuleOptions.WITHHOLDING_TAX)
@Screen("withholdingTax")
public class WithholdingTaxController {
    private final PayPaymentDataService service;

    public WithholdingTaxController(PayPaymentDataService service) {
        this.service = service;
    }

    @GetMapping("/payments")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<PayPaymentDataService.View> payments(@RequestParam(required = false) String basis,
            @RequestParam String from, @RequestParam String to, @RequestParam(required = false) String siteCode,
            AuthUser user, HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.payments(user, basis, from, to, siteCode, http.getRequestURI()));
    }

    @GetMapping("/payer-maps")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public List<PayerMap> maps(AuthUser user) {
        return service.maps(user);
    }

    @GetMapping("/payer-maps/sites")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public List<PayPaymentDataStore.Site> sites(AuthUser user) {
        return service.sites(user);
    }

    @PostMapping("/payer-maps")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public List<PayerMap> create(@RequestBody MapSave req, AuthUser user) {
        return service.saveMap(user, req.withId(null));
    }

    @PutMapping("/payer-maps/{mapId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public List<PayerMap> update(@PathVariable long mapId, @RequestBody MapSave req, AuthUser user) {
        return service.saveMap(user, req.withId(mapId));
    }

    @DeleteMapping("/payer-maps/{mapId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public List<PayerMap> delete(@PathVariable long mapId, AuthUser user) {
        return service.deleteMap(user, mapId);
    }
}
