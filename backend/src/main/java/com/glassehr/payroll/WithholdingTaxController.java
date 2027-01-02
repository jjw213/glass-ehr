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
import com.glassehr.payroll.WithholdingReportService.Detail;
import com.glassehr.payroll.WithholdingReportService.GrantSave;
import com.glassehr.payroll.WithholdingReportService.LockReq;
import com.glassehr.payroll.WithholdingReportStore.CycleGrant;
import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.server.ResponseStatusException;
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
    private final WithholdingReportService reports;
    private final FormPrintService prints;
    private final TenantModuleResolver modules;

    public WithholdingTaxController(PayPaymentDataService service, WithholdingReportService reports,
            FormPrintService prints, TenantModuleResolver modules) {
        this.service = service;
        this.reports = reports;
        this.prints = prints;
        this.modules = modules;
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

    // ---- 원천징수이행상황신고서(#555). 내부 검토용이며 제출 파일·공식 서식은 만들지 않는다. ----

    @GetMapping("/reports")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public List<WithholdingReportService.Item> reports(@RequestParam String from, @RequestParam String to,
            AuthUser user) {
        return reports.list(user, from, to);
    }

    @GetMapping("/reports/{reportId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> report(@PathVariable long reportId, AuthUser user, HttpServletRequest http) {
        return noStore(reports.detail(user, reportId, http.getRequestURI()));
    }

    @PostMapping("/reports")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> createReport(@RequestBody WithholdingReportService.CreateReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(reports.create(user, req, http.getRequestURI()));
    }

    @PostMapping("/reports/{reportId:[0-9]+}/refresh")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> refresh(@PathVariable long reportId, @RequestBody LockReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(reports.refresh(user, reportId, req, http.getRequestURI()));
    }

    @PostMapping("/reports/{reportId:[0-9]+}/adjustments")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> addAdjustment(@PathVariable long reportId,
            @RequestBody WithholdingReportService.AdjReq req, AuthUser user, HttpServletRequest http) {
        return noStore(reports.addAdjustment(user, reportId, req, http.getRequestURI()));
    }

    @DeleteMapping("/reports/{reportId:[0-9]+}/adjustments/{adjId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> deleteAdjustment(@PathVariable long reportId, @PathVariable long adjId,
            @RequestParam Long lockNo, AuthUser user, HttpServletRequest http) {
        return noStore(reports.deleteAdjustment(user, reportId, adjId, lockNo, http.getRequestURI()));
    }

    @PostMapping("/reports/{reportId:[0-9]+}/verify")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> verify(@PathVariable long reportId, @RequestBody LockReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(reports.verify(user, reportId, req, http.getRequestURI()));
    }

    @PostMapping("/reports/{reportId:[0-9]+}/close")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> close(@PathVariable long reportId, @RequestBody LockReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(reports.close(user, reportId, req, http.getRequestURI()));
    }

    // ---- 반기 납부 승인·지정(법인 설정) ----

    @GetMapping("/cycle-grants")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public List<CycleGrant> grants(AuthUser user) {
        return reports.grants(user);
    }

    @PostMapping("/cycle-grants")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public List<CycleGrant> createGrant(@RequestBody GrantSave req, AuthUser user) {
        return reports.saveGrant(user, req.withId(null));
    }

    @PutMapping("/cycle-grants/{cycleId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public List<CycleGrant> updateGrant(@PathVariable long cycleId, @RequestBody GrantSave req, AuthUser user) {
        return reports.saveGrant(user, req.withId(cycleId));
    }

    @DeleteMapping("/cycle-grants/{cycleId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public List<CycleGrant> deleteGrant(@PathVariable long cycleId, AuthUser user) {
        return reports.deleteGrant(user, cycleId);
    }

    // ---- 서식 출력·출력 이력·접수 근거(#557). 공식 인쇄본은 승인 판본 + 마감본만(FormEdition). ----

    @GetMapping("/reports/{reportId:[0-9]+}/forms")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public ResponseEntity<FormPrintService.Forms> forms(@PathVariable long reportId, AuthUser user) {
        return noStore(prints.forms(user, FormPrintService.WHT, reportId));
    }

    @PostMapping("/reports/{reportId:[0-9]+}/print")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<byte[]> print(@PathVariable long reportId, @RequestBody FormPrintService.PrintReq req,
            AuthUser user, HttpServletRequest http) {
        return FormPrintService.download(prints.print(user, FormPrintService.WHT, reportId, req, http.getRequestURI()));
    }

    /**
     * 홈택스 전자신고 파일(#559). 메서드의 옵션 표시가 클래스 것을 대신하므로 신고 파일 옵션은 표시로, 원천세 옵션은 여기서 다시 본다
     * (설계 4장: 파일은 업무 옵션과 신고 파일 옵션을 모두 요구). 생성·다운로드마다 출력 이력과 조회 로그를 남긴다.
     */
    @PostMapping("/reports/{reportId:[0-9]+}/efile")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @RequiresModuleOption(TenantModuleOptions.FILING_FILE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<byte[]> efile(@PathVariable long reportId, @RequestBody FormPrintService.EfileReq req,
            AuthUser user, HttpServletRequest http) {
        if (!modules.enabledOptions(user.tenantId()).contains(TenantModuleOptions.WITHHOLDING_TAX)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "원천세 옵션이 꺼져 있어요.");
        }
        return FormPrintService.download(prints.efile(user, reportId, req, http.getRequestURI()));
    }

    @PutMapping("/reports/{reportId:[0-9]+}/receipt")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public ResponseEntity<FormPrintService.Forms> saveReceipt(@PathVariable long reportId,
            @RequestBody FormPrintService.ReceiptReq req, AuthUser user) {
        return noStore(prints.saveReceipt(user, FormPrintService.WHT, reportId, req));
    }

    @DeleteMapping("/reports/{reportId:[0-9]+}/receipt")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public ResponseEntity<FormPrintService.Forms> deleteReceipt(@PathVariable long reportId, AuthUser user) {
        return noStore(prints.deleteReceipt(user, FormPrintService.WHT, reportId));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
