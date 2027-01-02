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
import com.glassehr.payroll.SimplePayStmtService.Detail;
import com.glassehr.payroll.SimplePayStmtService.LockReq;
import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * 급여관리 &gt; 간이지급명세서(#554): 공통 지급 자료와 지급자 매핑. 간이지급명세서 옵션이 꺼지면 403.
 * {@link WithholdingTaxController}와 같은 서비스를 다른 옵션·화면으로 연다. 마감·제출 파일은 후속 이슈(설계 5장 4번).
 */
@RestController
@RequestMapping("/api/simple-pay-stmt")
@RequiresModule(TenantModules.PAYROLL)
@RequiresModuleOption(TenantModuleOptions.SIMPLE_PAY_STMT)
@Screen("simplePayStmt")
public class SimplePayStmtController {
    private final PayPaymentDataService service;
    private final SimplePayStmtService statements;
    private final FormPrintService prints;

    public SimplePayStmtController(PayPaymentDataService service, SimplePayStmtService statements,
            FormPrintService prints) {
        this.service = service;
        this.statements = statements;
        this.prints = prints;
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

    // ---- 근로소득 간이지급명세서 검증·마감·재생성(#556). 내부 검토용이며 제출 파일·공식 서식은 만들지 않는다. ----

    @GetMapping("/statements")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public List<SimplePayStmtService.Unit> units(@RequestParam String period, AuthUser user) {
        return statements.units(user, period);
    }

    @GetMapping("/statements/{stmtId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> statement(@PathVariable long stmtId, AuthUser user, HttpServletRequest http) {
        return noStore(statements.detail(user, stmtId, http.getRequestURI()));
    }

    @GetMapping("/statements/{stmtId:[0-9]+}/history")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public List<SimplePayStmtStore.Header> history(@PathVariable long stmtId, AuthUser user) {
        return statements.history(user, stmtId);
    }

    @PostMapping("/statements")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> create(@RequestBody SimplePayStmtService.CreateReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(statements.create(user, req, http.getRequestURI()));
    }

    @PostMapping("/statements/{stmtId:[0-9]+}/refresh")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> refresh(@PathVariable long stmtId, @RequestBody LockReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(statements.refresh(user, stmtId, req, http.getRequestURI()));
    }

    @PostMapping("/statements/{stmtId:[0-9]+}/acks")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> addAck(@PathVariable long stmtId, @RequestBody SimplePayStmtService.AckReq req,
            AuthUser user, HttpServletRequest http) {
        return noStore(statements.addAck(user, stmtId, req, http.getRequestURI()));
    }

    @DeleteMapping("/statements/{stmtId:[0-9]+}/acks/{ackId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> deleteAck(@PathVariable long stmtId, @PathVariable long ackId,
            @RequestParam Long lockNo, AuthUser user, HttpServletRequest http) {
        return noStore(statements.deleteAck(user, stmtId, ackId, lockNo, http.getRequestURI()));
    }

    @PostMapping("/statements/{stmtId:[0-9]+}/verify")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> verify(@PathVariable long stmtId, @RequestBody LockReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(statements.verify(user, stmtId, req, http.getRequestURI()));
    }

    @PostMapping("/statements/{stmtId:[0-9]+}/close")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> close(@PathVariable long stmtId, @RequestBody LockReq req, AuthUser user,
            HttpServletRequest http) {
        return noStore(statements.close(user, stmtId, req, http.getRequestURI()));
    }

    // ---- 서식 출력·출력 이력·접수 근거(#557). 월별 판본 미확보, 반기 판본 미승인(FormEdition). ----

    @GetMapping("/statements/{stmtId:[0-9]+}/forms")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public ResponseEntity<FormPrintService.Forms> forms(@PathVariable long stmtId, AuthUser user) {
        return noStore(prints.forms(user, FormPrintService.SPS, stmtId));
    }

    @PostMapping("/statements/{stmtId:[0-9]+}/print")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<byte[]> print(@PathVariable long stmtId, @RequestBody FormPrintService.PrintReq req,
            AuthUser user, HttpServletRequest http) {
        return FormPrintService.download(prints.print(user, FormPrintService.SPS, stmtId, req, http.getRequestURI()));
    }

    @PutMapping("/statements/{stmtId:[0-9]+}/receipt")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public ResponseEntity<FormPrintService.Forms> saveReceipt(@PathVariable long stmtId,
            @RequestBody FormPrintService.ReceiptReq req, AuthUser user) {
        return noStore(prints.saveReceipt(user, FormPrintService.SPS, stmtId, req));
    }

    @DeleteMapping("/statements/{stmtId:[0-9]+}/receipt")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    public ResponseEntity<FormPrintService.Forms> deleteReceipt(@PathVariable long stmtId, AuthUser user) {
        return noStore(prints.deleteReceipt(user, FormPrintService.SPS, stmtId));
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
