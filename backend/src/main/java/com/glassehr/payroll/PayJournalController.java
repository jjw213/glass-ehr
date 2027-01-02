package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.PayJournalService.Overview;
import com.glassehr.payroll.PayJournalService.ReasonRequest;
import com.glassehr.payroll.PayJournalService.SaveRequest;
import com.glassehr.payroll.PayJournalService.View;
import com.glassehr.payroll.PayJournalStore.Journal;
import com.glassehr.payroll.PayJournalStore.Rule;
import com.glassehr.payroll.PayJournalStore.Setting;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급·상여 전표 API(V180, #515). 법인은 세션에서만, 다른 법인 차수·기준은 404. 급여 담당 권한(PAYROLL_CLOSE).
 * <ul>
 *   <li>GET    /api/pay-journal-rules — 전표 기준·매핑 후보 항목·법인 설정(급여항목 관리 화면)</li>
 *   <li>POST/PUT/DELETE /api/pay-journal-rules[/{id}] — 기준 추가·수정·삭제</li>
 *   <li>PUT    /api/pay-journal-rules/setting — 회계단위·거래처 코드</li>
 *   <li>GET    /api/pay-runs/{id}/journals — 검증 초안·생성 이력·생성된 전표(급여 차수 화면, 조회 로그)</li>
 *   <li>POST   /api/pay-runs/{id}/journals — 생성·재생성(사유)</li>
 *   <li>POST   /api/pay-runs/{id}/journals/{gen}/cancel — 취소(사유)</li>
 *   <li>GET    /api/pay-runs/{id}/journals/{gen}/export — 공통 엑셀(다운로드 로그)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
public class PayJournalController {

    private static final String RULES = "/api/pay-journal-rules";
    private static final String RUN = "/api/pay-runs/{id:[0-9]+}/journals";

    private final PayJournalService service;

    public PayJournalController(PayJournalService service) {
        this.service = service;
    }

    @Screen("payItems")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping(RULES)
    public Overview rules(AuthUser user) {
        return service.overview(user);
    }

    @Screen("payItems")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping(RULES)
    @ResponseStatus(HttpStatus.CREATED)
    public Rule create(@RequestBody SaveRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @Screen("payItems")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping(RULES + "/{ruleId:[0-9]+}")
    public Rule update(@PathVariable long ruleId, @RequestBody SaveRequest req, AuthUser user) {
        return service.update(user, ruleId, req);
    }

    @Screen(value = "payItems", action = ScreenAction.DELETE)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @DeleteMapping(RULES + "/{ruleId:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long ruleId, AuthUser user) {
        service.delete(user, ruleId);
    }

    @Screen("payItems")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping(RULES + "/setting")
    public Setting saveSetting(@RequestBody Setting req, AuthUser user) {
        return service.saveSetting(user, req);
    }

    @Screen("payRuns")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping(RUN)
    public ResponseEntity<View> view(@PathVariable long id, AuthUser user, HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.view(user, id, http.getRequestURI()));
    }

    @Screen("payRuns")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @PostMapping(RUN)
    @ResponseStatus(HttpStatus.CREATED)
    public Journal generate(@PathVariable long id, @RequestBody(required = false) ReasonRequest req, AuthUser user,
            HttpServletRequest http) {
        return service.generate(user, id, req, http.getRequestURI());
    }

    @Screen("payRuns")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @PostMapping(RUN + "/{gen:[0-9]+}/cancel")
    public Journal cancel(@PathVariable long id, @PathVariable int gen, @RequestBody ReasonRequest req, AuthUser user,
            HttpServletRequest http) {
        return service.cancel(user, id, gen, req, http.getRequestURI());
    }

    @Screen("payRuns")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping(RUN + "/{gen:[0-9]+}/export")
    public ResponseEntity<byte[]> export(@PathVariable long id, @PathVariable int gen, AuthUser user,
            HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=pay-journal-" + id + "-" + gen + ".xlsx")
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(service.export(user, id, gen, http.getRequestURI()));
    }
}
