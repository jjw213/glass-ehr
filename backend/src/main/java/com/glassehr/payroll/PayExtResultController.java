package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.payroll.PayExtResultService.MapRequest;
import com.glassehr.payroll.PayExtResultService.Preview;
import com.glassehr.payroll.PayExtResultService.Recon;
import com.glassehr.payroll.PayExtResultService.Target;
import com.glassehr.payroll.PayExtStore.Batch;
import com.glassehr.payroll.PayExtStore.ItemMap;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 급여 차수 › 외부 결과 대조 API(#423). 급여 담당 권한(PAYROLL_CLOSE), 법인은 세션에서만. 다른 법인 차수·묶음은 404.
 * <ul>
 *   <li>GET /api/pay-runs/ext-maps/targets — 매핑할 수 있는 우리 급여항목(시스템 공제 포함)</li>
 *   <li>GET/PUT/DELETE /api/pay-runs/ext-maps — 외부 항목 → 우리 급여항목 매핑(법인별, 무시 표시)</li>
 *   <li>POST /api/pay-runs/{id}/ext-results/preview · POST /api/pay-runs/{id}/ext-results — 가로형 CSV 미리보기·저장(새 묶음)</li>
 *   <li>GET  /api/pay-runs/{id}/ext-results — 묶음 목록</li>
 *   <li>GET  /api/pay-runs/{id}/ext-results/reconciliation(/export)?batchId= — 대조표·CSV</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-runs")
@Screen("payRuns")
public class PayExtResultController {

    private final PayExtResultService service;
    private final PrivacyAccessLogger privacyLog;

    private final PayExternalModeService modes;

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/{id:[0-9]+}/calc-mode")
    public PayRunService.RunView changeMode(@PathVariable long id, @RequestBody PayExternalModeService.Change change,
            AuthUser user) {
        return modes.change(user, id, change);
    }

    public PayExtResultController(PayExtResultService service, PrivacyAccessLogger privacyLog, PayExternalModeService modes) {
        this.modes = modes;
        this.service = service;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/ext-maps/targets")
    public List<Target> targets(AuthUser user) {
        return service.targets(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/ext-maps")
    public List<ItemMap> itemMaps(AuthUser user) {
        return service.itemMaps(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/ext-maps")
    public List<ItemMap> saveItemMap(@RequestBody MapRequest req, AuthUser user) {
        return service.saveItemMap(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @DeleteMapping("/ext-maps")
    public List<ItemMap> deleteItemMap(@RequestParam String extCode, AuthUser user) {
        return service.deleteItemMap(user, extCode);
    }

    /** 미리보기: 저장하지 않는다. 금액은 응답에 싣지 않는다(열 매핑·행 오류만). */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PostMapping(value = "/{id:[0-9]+}/ext-results/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Preview> preview(@PathVariable long id, @RequestParam("file") MultipartFile file,
            AuthUser user) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(service.preview(user, id, file.getBytes()));
    }

    /** 저장: 매핑 안 된 항목·오류 행이 있으면 409. 다시 올리면 새 묶음. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping(value = "/{id:[0-9]+}/ext-results", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Batch upload(@PathVariable long id, @RequestParam("file") MultipartFile file, AuthUser user)
            throws IOException {
        return service.upload(user, id, file.getOriginalFilename(), file.getBytes());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{id:[0-9]+}/ext-results")
    public List<Batch> batches(@PathVariable long id, AuthUser user) {
        return service.batches(user, id);
    }

    /** 대조표. 다른 사람 급여 금액이라 보인 사원마다 조회 로그(로그를 못 남기면 응답도 나가지 않는다). */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping("/{id:[0-9]+}/ext-results/reconciliation")
    public ResponseEntity<Recon> reconciliation(@PathVariable long id, @RequestParam(required = false) Long batchId,
            AuthUser user, HttpServletRequest http) {
        Recon r = service.recon(user, id, batchId);
        privacyLog.logEach(user, r.emps().stream().map(PayExtResultService.EmpView::empId).toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(r);
    }

    /** 대조표 CSV(diffOnly 기본 true). 대상 사원마다 다운로드 로그를 파일보다 먼저 남긴다. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/{id:[0-9]+}/ext-results/reconciliation/export")
    public ResponseEntity<byte[]> export(@PathVariable long id, @RequestParam(required = false) Long batchId,
            @RequestParam(defaultValue = "true") boolean diffOnly, AuthUser user, HttpServletRequest http) {
        PayExtResultService.Export x = service.export(user, id, batchId, diffOnly);
        privacyLog.logEach(user, x.empIds(), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD,
                http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(x.fileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(x.csv().getBytes(StandardCharsets.UTF_8));
    }
}
