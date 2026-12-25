package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.PayRunService.RunView;
import com.glassehr.payroll.PayRunService.SaveRequest;
import com.glassehr.payroll.PayRunService.Setting;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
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
 * 급여관리 &gt; 급여 차수 API(#416). 법인은 세션에서만. 급여 담당 권한(PAYROLL_CLOSE)으로 읽고 쓰고, 되돌리기는
 * PAYROLL_CLOSE_REVERT. 근태를 구독하지 않은 고객사도 쓴다(근태 연계 없음).
 * <ul>
 *   <li>GET    /api/pay-runs?from=YYYY-MM&amp;to=YYYY-MM — 차수 목록(기본: 최근 12개월)</li>
 *   <li>GET    /api/pay-runs/{id} — 상세(대상자 명단·점검·단계 이력)</li>
 *   <li>POST   /api/pay-runs, PUT /api/pay-runs/{id}, DELETE /api/pay-runs/{id}</li>
 *   <li>POST   /api/pay-runs/{id}/targets/reload — 대상자 명단 다시 불러오기</li>
 *   <li>POST   /api/pay-runs/{id}/advance {from}, /revert {from, reason}</li>
 *   <li>GET/PUT /api/pay-runs/setting — 급여 시작 귀속월</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-runs")
@Screen("payRuns")
public class PayRunController {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PayRunService service;

    public PayRunController(PayRunService service) {
        this.service = service;
    }

    public record StageRequest(String from, String reason) {
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping
    public List<Run> list(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
            AuthUser user) {
        YearMonth now = YearMonth.from(LocalDate.now(SEOUL));
        YearMonth end = to == null ? now.plusMonths(1) : month(to);
        YearMonth start = from == null ? end.minusMonths(12) : month(from);
        return service.list(user, start, end);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/setting")
    public Setting setting(AuthUser user) {
        return service.setting(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/setting")
    public Setting saveSetting(@RequestBody Setting req, AuthUser user) {
        return service.saveSetting(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{id:[0-9]+}")
    public RunView detail(@PathVariable long id, AuthUser user) {
        return service.detail(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RunView create(@RequestBody SaveRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/{id:[0-9]+}")
    public RunView update(@PathVariable long id, @RequestBody SaveRequest req, AuthUser user) {
        return service.update(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payRuns", action = ScreenAction.DELETE)
    @DeleteMapping("/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, AuthUser user) {
        service.delete(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/targets/reload")
    public RunView reloadTargets(@PathVariable long id, AuthUser user) {
        return service.reloadTargets(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/advance")
    public RunView advance(@PathVariable long id, @RequestBody StageRequest req, AuthUser user) {
        return service.advance(user, id, req.from());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE_REVERT)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/revert")
    public RunView revert(@PathVariable long id, @RequestBody StageRequest req, AuthUser user) {
        return service.revert(user, id, req.from(), req.reason());
    }

    private static YearMonth month(String s) {
        try {
            return YearMonth.parse(s);
        } catch (DateTimeParseException e) {
            throw PayrollInputException.badRequest("월은 YYYY-MM 형식으로 보내 주세요");
        }
    }
}
