package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.ReadOnlyQuery;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.payroll.PaySalaryRaiseService.Applied;
import com.glassehr.payroll.PaySalaryRaiseService.Composition;
import com.glassehr.payroll.PaySalaryRaiseService.Row;
import com.glassehr.payroll.PaySalaryRaiseService.SimRequest;
import com.glassehr.payroll.PaySalaryRaiseService.Simulation;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여관리 &gt; 사원 급여 정보 &gt; 연봉 구성·인상 시뮬레이션 API(#514). 법인은 세션에서만(다른 법인 사원은 404), 급여 담당 권한(PAYROLL_CLOSE).
 * <ul>
 *   <li>GET /api/pay-salary-raise/{empId}/composition — 연봉 구성 이력과 근로계약 임금(참고). 조회 로그 PAY_INFO</li>
 *   <li>POST /api/pay-salary-raise/simulate — 인상 미리보기(저장 안 함). 대상마다 조회 로그 PAY_INFO</li>
 *   <li>POST /api/pay-salary-raise/apply — 승인한 안을 사원 임금 이력에 반영</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-salary-raise")
@Screen("payEmpInfo")
public class PaySalaryRaiseController {

    private final PaySalaryRaiseService service;
    private final PrivacyAccessLogger privacyLog;

    public PaySalaryRaiseController(PaySalaryRaiseService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping("/{empId:[0-9]+}/composition")
    public ResponseEntity<Composition> composition(@PathVariable long empId, AuthUser user, HttpServletRequest http) {
        Composition c = service.composition(user, empId);
        privacyLog.log(user, empId, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(c);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @ReadOnlyQuery
    @PostMapping("/simulate")
    public ResponseEntity<Simulation> simulate(@RequestBody SimRequest req, AuthUser user, HttpServletRequest http) {
        Simulation s = service.simulate(user, req);
        if (!s.rows().isEmpty()) {
            privacyLog.logEach(user, s.rows().stream().map(Row::empId).toList(), PrivacyAccessLog.Item.PAY_INFO,
                    PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(s);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/apply")
    public Applied apply(@RequestBody SimRequest req, AuthUser user) {
        return service.apply(user, req);
    }
}
