package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.PaySlipService.MyItem;
import com.glassehr.payroll.PaySlipService.PublishRequest;
import com.glassehr.payroll.PaySlipService.Slip;
import com.glassehr.payroll.PaySlipService.Status;
import com.glassehr.tenant.TenantModules;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 임금명세서 API(#421). 법인·사원은 세션에서만.
 * <ul>
 *   <li>GET    /api/pay-runs/{id}/slips — 공개 상태·기재사항 점검·열람 현황(급여 담당, 금액 없음)</li>
 *   <li>POST   /api/pay-runs/{id}/slips/publish {publishAt, acknowledged} — 공개(예약 가능), DELETE …/publish — 공개 취소</li>
 *   <li>GET    /api/me/payslips — 본인 명세서 목록, GET /api/me/payslips/{runId} — 한 건(열람 기록), …/pdf — PDF</li>
 * </ul>
 * 본인 API 는 다른 사원·공개 전·취소·다른 법인을 모두 404 로 답한다. 지원 전환 중에는 본인 명세서를 열지 않는다
 * (고객사 직원의 급여를 지원 담당자가 보지 않게).
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
public class PaySlipController {

    private final PaySlipService service;

    public PaySlipController(PaySlipService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen("payRuns")
    @GetMapping("/api/pay-runs/{id:[0-9]+}/slips")
    public ResponseEntity<Status> status(@PathVariable long id, AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.status(user, id));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "payRuns", action = ScreenAction.WRITE)
    @PostMapping("/api/pay-runs/{id:[0-9]+}/slips/publish")
    public Status publish(@PathVariable long id, @RequestBody(required = false) PublishRequest req, AuthUser user) {
        return service.publish(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "payRuns", action = ScreenAction.WRITE)
    @DeleteMapping("/api/pay-runs/{id:[0-9]+}/slips/publish")
    public Status cancel(@PathVariable long id, AuthUser user) {
        return service.cancel(user, id);
    }

    @RequiresPermission
    @BlockedDuringSupport
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @Screen("payroll")
    @GetMapping("/api/me/payslips")
    public ResponseEntity<List<MyItem>> mine(AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.mine(user));
    }

    @RequiresPermission
    @BlockedDuringSupport
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @Screen("payroll")
    @GetMapping("/api/me/payslips/{runId:[0-9]+}")
    public ResponseEntity<Slip> mySlip(@PathVariable long runId, AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.mySlip(user, runId));
    }

    @RequiresPermission
    @BlockedDuringSupport
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @Screen("payroll")
    @GetMapping("/api/me/payslips/{runId:[0-9]+}/pdf")
    public ResponseEntity<byte[]> myPdf(@PathVariable long runId, AuthUser user) {
        PaySlipService.Pdf pdf = service.myPdf(user, runId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(pdf.fileName()).build().toString())
                .contentType(MediaType.APPLICATION_PDF).body(pdf.bytes());
    }
}
