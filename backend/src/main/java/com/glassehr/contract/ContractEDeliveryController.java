package com.glassehr.contract;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.contract.ContractEDeliveryService.DeliveryView;
import com.glassehr.contract.ContractEDeliveryService.IntegrityView;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근로계약서 전자 교부(#296).
 * <ul>
 *   <li>POST /api/contracts/{contractId}/e-delivery — 전자 교부(계약서 PDF 발급·사내 메시지)</li>
 *   <li>GET  /api/employees/{empId}/contract-deliveries — 사원의 교부·확인 기록</li>
 *   <li>GET  /api/contract-deliveries/pending — 미확인자 목록</li>
 *   <li>GET  /api/contract-deliveries/{id}/integrity — 문서 해시 일치 검사</li>
 *   <li>GET  /api/me/contract-deliveries — 내 근로계약서</li>
 *   <li>GET  /api/me/contract-deliveries/{id}/pdf — 내 계약서 열람·내려받기(다른 사원 403)</li>
 *   <li>POST /api/me/contract-deliveries/{id}/confirm — '내용을 확인했습니다'(다른 사원 403)</li>
 * </ul>
 * 관리자 API 는 근로계약 API 와 같은 권한(조회 EMP_READ_ALL, 교부 EMP_WRITE)·인사정보 화면.
 * 본인 API 는 '증명서 발급' 화면(모든 사원에게 열린 내 문서 화면)과 홈 알림이 쓴다. 법인은 세션 값만.
 */
@RestController
@RequiresModule(TenantModules.HR)
@Screen("people")
public class ContractEDeliveryController {

    private final ContractEDeliveryService service;
    private final PrivacyAccessLogger privacyLog;

    public ContractEDeliveryController(ContractEDeliveryService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/contracts/{contractId}/e-delivery")
    @ResponseStatus(HttpStatus.CREATED)
    public DeliveryView deliver(@PathVariable long contractId, AuthUser user) {
        return service.deliver(user, contractId);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/employees/{empId}/contract-deliveries")
    public List<DeliveryView> ofEmployee(@PathVariable long empId, AuthUser user) {
        return service.ofEmployee(user.enterCd(), empId);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/contract-deliveries/pending")
    public List<DeliveryView> pending(AuthUser user) {
        return service.pending(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/contract-deliveries/{deliveryId}/integrity")
    public IntegrityView integrity(@PathVariable long deliveryId, AuthUser user) {
        return service.integrity(user.enterCd(), deliveryId);
    }

    @RequiresPermission
    @Screen({"certificates", "home"})
    @GetMapping("/api/me/contract-deliveries")
    public List<DeliveryView> mine(AuthUser user) {
        return service.mine(user);
    }

    /** 계약서에는 임금 등 개인정보가 있어 본인 열람도 개인정보 조회 로그를 남긴다. */
    @RequiresPermission
    @Screen({"certificates", "home"})
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_PERSONAL, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/api/me/contract-deliveries/{deliveryId}/pdf")
    public ResponseEntity<byte[]> myPdf(@PathVariable long deliveryId, AuthUser user, HttpServletRequest http) {
        ContractEDeliveryService.Pdf pdf;
        try {
            pdf = service.myPdf(user, deliveryId);
        } catch (ContractException e) {
            privacyLog.log(user, null, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                    e.status() == HttpStatus.FORBIDDEN ? PrivacyAccessLog.Result.DENIED
                            : PrivacyAccessLog.Result.NOT_FOUND, http.getRequestURI());
            throw e;
        }
        privacyLog.log(user, user.empId(), PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(pdf.fileName(), java.nio.charset.StandardCharsets.UTF_8)
                                .build().toString())
                .cacheControl(CacheControl.noStore())
                .body(pdf.bytes());
    }

    @RequiresPermission
    @Screen({"certificates", "home"})
    @PostMapping("/api/me/contract-deliveries/{deliveryId}/confirm")
    public DeliveryView confirm(@PathVariable long deliveryId, AuthUser user,
            @RequestHeader(name = HttpHeaders.USER_AGENT, required = false) String userAgent) {
        return service.confirm(user, deliveryId, userAgent);
    }
}
