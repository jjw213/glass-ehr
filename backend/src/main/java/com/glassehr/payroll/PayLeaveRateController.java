package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.PayLeaveRateService.Overview;
import com.glassehr.payroll.PayLeaveRateService.SaveRequest;
import com.glassehr.payroll.PayLeaveRateStore.Rule;
import com.glassehr.tenant.TenantModules;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여항목 관리 › 휴직 지급률 API(V172, #571). 법인은 세션에서만, 다른 법인 규칙은 404. 급여항목 관리 화면 권한(payItems)과 급여 담당
 * 권한(PAYROLL_CLOSE). 사원 금액이 없는 법인 설정이라 조회 로그 대상이 아니다.
 * <ul>
 *   <li>GET    /api/pay-leave-rates — 규칙 목록과 휴직 유형 코드</li>
 *   <li>POST   /api/pay-leave-rates — 추가</li>
 *   <li>PUT    /api/pay-leave-rates/{id} — 수정</li>
 *   <li>DELETE /api/pay-leave-rates/{id} — 삭제(이미 계산한 급여 결과는 바뀌지 않음)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-leave-rates")
@Screen("payItems")
public class PayLeaveRateController {

    private final PayLeaveRateService service;

    public PayLeaveRateController(PayLeaveRateService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping
    public Overview list(AuthUser user) {
        return service.list(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Rule create(@RequestBody SaveRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/{id:[0-9]+}")
    public Rule update(@PathVariable long id, @RequestBody SaveRequest req, AuthUser user) {
        return service.update(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payItems", action = ScreenAction.DELETE)
    @DeleteMapping("/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, AuthUser user) {
        service.delete(user, id);
    }
}
