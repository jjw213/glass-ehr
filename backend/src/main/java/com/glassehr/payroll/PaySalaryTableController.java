package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.PaySalaryTableService.Detail;
import com.glassehr.payroll.PaySalaryTableService.EmpDiff;
import com.glassehr.payroll.PaySalaryTableService.Overview;
import com.glassehr.payroll.PaySalaryTableService.Preview;
import com.glassehr.payroll.PaySalaryTableService.VersionRequest;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여관리 &gt; 사원 급여 정보 &gt; 급여표 API(#513). 법인은 세션에서만, 다른 법인 버전은 404. 급여 담당 권한(PAYROLL_CLOSE).
 * <ul>
 *   <li>GET /api/pay-salary-tables — 버전 목록과 직급 코드</li>
 *   <li>GET /api/pay-salary-tables/{id} — 버전의 직급×호봉 금액</li>
 *   <li>POST /api/pay-salary-tables/preview — 저장 전 변경 전후 비교(칸·대상 사원). 사원 금액이 보이므로 대상마다 조회 로그 PAY_INFO</li>
 *   <li>POST /api/pay-salary-tables — 새 버전(직접 입력 또는 일괄 인상)</li>
 *   <li>DELETE /api/pay-salary-tables/{id} — 가장 최근 버전 삭제</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-salary-tables")
@Screen("payEmpInfo")
public class PaySalaryTableController {

    private final PaySalaryTableService service;
    private final PrivacyAccessLogger privacyLog;

    public PaySalaryTableController(PaySalaryTableService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping
    public Overview list(AuthUser user) {
        return service.list(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{id:[0-9]+}")
    public Detail detail(@PathVariable long id, AuthUser user) {
        return service.detail(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "payEmpInfo", action = ScreenAction.WRITE)
    @PostMapping("/preview")
    public ResponseEntity<Preview> preview(@RequestBody VersionRequest req, AuthUser user, HttpServletRequest http) {
        Preview p = service.preview(user, req);
        if (!p.employees().isEmpty()) {
            privacyLog.logEach(user, p.employees().stream().map(EmpDiff::empId).distinct().toList(),
                    PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(p);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Detail create(@RequestBody VersionRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payEmpInfo", action = ScreenAction.DELETE)
    @DeleteMapping("/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, AuthUser user) {
        service.delete(user, id);
    }
}
