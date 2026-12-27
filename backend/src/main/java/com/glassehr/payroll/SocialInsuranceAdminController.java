package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.AccidentRateStore.Row;
import com.glassehr.payroll.SocialInsuranceAdminService.AccidentRequest;
import com.glassehr.payroll.SocialInsuranceAdminService.AccidentView;
import com.glassehr.payroll.SocialInsuranceAdminService.RatesView;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여관리 &gt; 4대보험 관리 API(2026-12-27). 급여 담당 권한(PAYROLL_CLOSE) + 화면 socialInsurance.
 * <ul>
 *   <li>GET /api/social-insurance/rates?date= — 기준일 4대보험 요율·기준값(읽기 전용, 법령 데이터)</li>
 *   <li>GET /api/social-insurance/accident-rates — 사업장 목록과 사업장별 산재보험료율</li>
 *   <li>POST /api/social-insurance/accident-rates · PUT·DELETE /{id} — 산재보험료율 기간 추가·수정·삭제</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/social-insurance")
@Screen("socialInsurance")
public class SocialInsuranceAdminController {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final SocialInsuranceAdminService service;

    public SocialInsuranceAdminController(SocialInsuranceAdminService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/rates")
    public RatesView rates(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            AuthUser user) {
        return service.rates(user, date == null ? LocalDate.now(SEOUL) : date);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/accident-rates")
    public AccidentView accidentRates(AuthUser user) {
        return service.accidentRates(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/accident-rates")
    @ResponseStatus(HttpStatus.CREATED)
    public Row create(@RequestBody AccidentRequest req, AuthUser user) {
        return service.createAccident(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/accident-rates/{id:[0-9]+}")
    public Row update(@PathVariable long id, @RequestBody AccidentRequest req, AuthUser user) {
        return service.updateAccident(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.DELETE)
    @DeleteMapping("/accident-rates/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, AuthUser user) {
        service.deleteAccident(user, id);
    }
}
