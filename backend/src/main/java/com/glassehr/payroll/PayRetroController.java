package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.ReadOnlyQuery;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.payroll.PayRetroService.BatchView;
import com.glassehr.payroll.PayRetroService.EmpMonth;
import com.glassehr.payroll.PayRetroService.Preview;
import com.glassehr.payroll.PayRetroService.Request;
import com.glassehr.payroll.PayRetroService.SettingView;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collection;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 임금 인상 소급 재산정·반영 API(#511). 급여 담당 권한(PAYROLL_CLOSE). 법인은 세션에서만. 금액 응답은 사원마다 조회 로그.
 * <ul>
 *   <li>GET/PUT /api/pay-runs/retro-setting — 소급분(과세·비과세) 원장 금액 항목</li>
 *   <li>POST /api/pay-runs/{id}/retro/preview — 재산정·항목별 차액 미리보기(저장 안 함)</li>
 *   <li>POST /api/pay-runs/{id}/retro — 반영, GET — 반영 이력, POST /{batchId}/cancel {reason} — 취소</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-runs")
@Screen("payRuns")
public class PayRetroController {

    private final PayRetroService service;
    private final PrivacyAccessLogger privacyLog;

    public PayRetroController(PayRetroService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    public record CancelRequest(String reason) {
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/retro-setting")
    public SettingView setting(AuthUser user) {
        return service.setting(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/retro-setting/items")
    public List<PayRetroService.ItemOption> settingItems(AuthUser user) {
        return service.settingItems(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/retro-setting")
    public SettingView saveSetting(@RequestBody SettingView req, AuthUser user) {
        return service.saveSetting(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @ReadOnlyQuery
    @PostMapping("/{id:[0-9]+}/retro/preview")
    public ResponseEntity<Preview> preview(@PathVariable long id, @RequestBody Request req, AuthUser user,
            HttpServletRequest http) {
        Preview p = service.preview(user, id, req);
        log(user, http, p.rows());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(p);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/retro")
    public ResponseEntity<BatchView> apply(@PathVariable long id, @RequestBody Request req, AuthUser user,
            HttpServletRequest http) {
        BatchView b = service.apply(user, id, req);
        log(user, http, b.rows());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(b);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{id:[0-9]+}/retro")
    public ResponseEntity<List<BatchView>> batches(@PathVariable long id, AuthUser user, HttpServletRequest http) {
        List<BatchView> list = service.batches(user, id);
        log(user, http, list.stream().flatMap(b -> b.rows().stream()).toList());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(list);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/retro/{batchId:[0-9]+}/cancel")
    public ResponseEntity<BatchView> cancel(@PathVariable long id, @PathVariable long batchId,
            @RequestBody CancelRequest req, AuthUser user, HttpServletRequest http) {
        BatchView b = service.cancel(user, id, batchId, req == null ? null : req.reason());
        log(user, http, b.rows());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(b);
    }

    private void log(AuthUser user, HttpServletRequest http, Collection<EmpMonth> rows) {
        List<Long> emps = rows.stream().map(EmpMonth::empId).distinct().toList();
        if (!emps.isEmpty()) {
            privacyLog.logEach(user, emps, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                    http.getRequestURI());
        }
    }
}
