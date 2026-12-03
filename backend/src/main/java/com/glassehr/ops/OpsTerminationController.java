package com.glassehr.ops;

import com.glassehr.auth.PublicApi;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;

/**
 * 계약 해지·데이터 내보내기·파기 확인서(#181, {@link TenantTerminationService}). 운영자만 쓴다. 내려받기 링크만 운영자
 * 세션 없이 열린다(고객사 담당자에게 전달하는 1회·24시간 링크, 토큰 = 32바이트 난수, 암호는 다른 경로로 전달).
 * 파기 자체는 매일 도는 {@link TenantDestroyJob} 이 한다.
 */
@RestController
@OpsApi
public class OpsTerminationController {

    public record TerminateRequest(String reason) {
    }

    public record ExportRequest(Boolean includeRrn) {
    }

    private final TenantTerminationService service;

    public OpsTerminationController(TenantTerminationService service) {
        this.service = service;
    }

    @GetMapping("/api/ops/tenants/{tenantId}/termination")
    public ResponseEntity<?> overview(@PathVariable String tenantId, OpsUser user, HttpServletRequest req) {
        return run(() -> service.overview(tenantId, user, req.getRemoteAddr()));
    }

    /** 해지(TERMINATED). 사유 필수, 되돌릴 수 없다. */
    @PostMapping("/api/ops/tenants/{tenantId}/terminate")
    public ResponseEntity<?> terminate(@PathVariable String tenantId,
            @RequestBody(required = false) TerminateRequest body, OpsUser user, HttpServletRequest req) {
        return run(() -> {
            service.terminate(tenantId, body == null ? null : body.reason(), user, req.getRemoteAddr());
            return service.overview(tenantId, user, req.getRemoteAddr());
        });
    }

    /** 내보내기 파일 만들기. 응답의 password·downloadPath 는 이번 한 번만 보여 준다. */
    @PostMapping("/api/ops/tenants/{tenantId}/exports")
    public ResponseEntity<?> createExport(@PathVariable String tenantId,
            @RequestBody(required = false) ExportRequest body, OpsUser user, HttpServletRequest req) {
        boolean includeRrn = body != null && Boolean.TRUE.equals(body.includeRrn());
        return run(() -> service.createExport(tenantId, includeRrn, user, req.getRemoteAddr()));
    }

    /** 링크 미리보기의 HEAD 요청은 파일과 1회 사용 기록을 건드리지 않고 거절한다. */
    @RequestMapping(path = "/api/ops/tenant-exports/{token}", method = RequestMethod.HEAD)
    @PublicApi
    public ResponseEntity<Void> rejectDownloadHead(@PathVariable String token) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).allow(HttpMethod.GET).build();
    }

    /** 1회용 내려받기 링크. 없는·이미 쓴·만료된 링크는 모두 같은 404. */
    @GetMapping("/api/ops/tenant-exports/{token}")
    @PublicApi
    public ResponseEntity<?> download(@PathVariable String token, HttpServletRequest req) {
        Optional<TenantTerminationService.Download> d = service.download(token, req.getRemoteAddr());
        if (d.isEmpty()) {
            return error(HttpStatus.NOT_FOUND, "내려받기 링크가 없거나 이미 쓰였거나 만료되었어요");
        }
        String name = "glass-hr-export-" + d.get().tenantId() + "-" + d.get().exportId() + ".zip";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString())
                .contentType(MediaType.parseMediaType("application/zip")).body(d.get().zip());
    }

    private static ResponseEntity<?> run(Supplier<Object> work) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(work.get());
        } catch (OpsTenantService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (OpsTenantService.InvalidException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        } catch (TenantTerminationService.ConflictException e) {
            return error(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String msg) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("error", msg));
    }
}
