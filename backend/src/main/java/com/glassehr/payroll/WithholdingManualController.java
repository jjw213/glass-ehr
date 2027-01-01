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
import com.glassehr.payroll.WithholdingManualService.CancelReq;
import com.glassehr.payroll.WithholdingManualService.Detail;
import com.glassehr.payroll.WithholdingManualService.LockReq;
import com.glassehr.payroll.WithholdingManualService.Save;
import com.glassehr.payroll.WithholdingManualStore.Entry;
import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 급여관리 &gt; 원천세 신고 &gt; 수기 지급 원장(#561): 일용·사업·기타소득 지급 건 작성·승인·정정·취소.
 * 원천세 옵션이 꺼지면 403. 법인은 세션에서만 얻는다. 모든 응답에 사원별 금액이 있어 조회 로그 대상이다.
 */
@RestController
@RequestMapping("/api/withholding-tax/manual")
@RequiresModule(TenantModules.PAYROLL)
@RequiresModuleOption(TenantModuleOptions.WITHHOLDING_TAX)
@Screen("withholdingTax")
public class WithholdingManualController {
    private final WithholdingManualService service;

    public WithholdingManualController(WithholdingManualService service) {
        this.service = service;
    }

    @GetMapping
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<List<Entry>> list(@RequestParam String from, @RequestParam String to, AuthUser user,
            HttpServletRequest http) {
        return noStore(service.list(user, from, to, http.getRequestURI()));
    }

    @GetMapping("/{entryId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> detail(@PathVariable long entryId, AuthUser user, HttpServletRequest http) {
        return noStore(service.detail(user, entryId, http.getRequestURI()));
    }

    @PostMapping
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> create(@RequestBody Save req, AuthUser user, HttpServletRequest http) {
        return noStore(service.create(user, req, http.getRequestURI()));
    }

    @PutMapping("/{entryId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> update(@PathVariable long entryId, @RequestBody Save req, AuthUser user,
            HttpServletRequest http) {
        return noStore(service.update(user, entryId, req, http.getRequestURI()));
    }

    @PostMapping("/{entryId:[0-9]+}/correct")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> correct(@PathVariable long entryId, @RequestBody Save req, AuthUser user,
            HttpServletRequest http) {
        return noStore(service.correct(user, entryId, req, http.getRequestURI()));
    }

    @PostMapping("/{entryId:[0-9]+}/approve")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> approve(@PathVariable long entryId, @RequestBody LockReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(service.approve(user, entryId, req, http.getRequestURI()));
    }

    @PostMapping("/{entryId:[0-9]+}/cancel")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> cancel(@PathVariable long entryId, @RequestBody CancelReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(service.cancel(user, entryId, req, http.getRequestURI()));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
