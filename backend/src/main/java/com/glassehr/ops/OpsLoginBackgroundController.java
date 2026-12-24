package com.glassehr.ops;

import com.glassehr.display.BackgroundPhotoService;
import com.glassehr.display.BackgroundPhotoService.ServiceView;
import com.glassehr.tenant.EnterImageService.ImageException;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 서비스 기본 로그인 배경(#412) 운영자 API. 회사 코드 입력 전 첫 로그인 화면과 고객사 배경이 없을 때 쓰는 서비스 단위 사진 한 장.
 * 운영자 세션(비밀번호+TOTP 로그인, {@link OpsAuthInterceptor})만 부른다. 고객사 세션(관리자 포함)은 401.
 * <ul>
 *   <li>GET /api/ops/login-background — 지금 사진·제한</li>
 *   <li>POST /api/ops/login-background (multipart file, focus, dim) — 올리기·바꾸기, file 없으면 초점·어둡게 하기만</li>
 *   <li>DELETE /api/ops/login-background — 지우기(로그인 화면은 장면으로)</li>
 * </ul>
 * 변경은 {@link OpsAudit}에 누가·언제·IP·내용 해시를 남긴다(사진 본문은 남기지 않는다). 처리(형식·매직 바이트 검사, 다시 인코딩,
 * EXIF 회전 적용, 메타데이터 제거)는 회사 배경과 같은 {@link com.glassehr.display.BackgroundPhotoProcessor}를 쓴다.
 */
@RestController
@OpsApi
public class OpsLoginBackgroundController {

    private final BackgroundPhotoService photos;
    private final OpsAudit audit;

    public OpsLoginBackgroundController(BackgroundPhotoService photos, OpsAudit audit) {
        this.photos = photos;
        this.audit = audit;
    }

    @GetMapping("/api/ops/login-background")
    public ResponseEntity<ServiceView> get(OpsUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(photos.service());
    }

    @PostMapping(value = "/api/ops/login-background", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ServiceView> save(@RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "focus", required = false) String focus,
            @RequestParam(value = "dim", required = false) Integer dim, OpsUser user, HttpServletRequest req)
            throws IOException {
        String sha = photos.saveService(file == null ? null : file.getBytes(), focus, dim, user.loginId());
        String what = file == null ? "조절" : "올림";
        audit.record(user.loginId(), null, OpsAudit.Action.SERVICE_BACKGROUND_SAVE,
                what + " sha256=" + sha + " focus=" + (focus == null ? "center" : focus) + " dim=" + dim,
                req.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(photos.service());
    }

    @DeleteMapping("/api/ops/login-background")
    public ResponseEntity<ServiceView> delete(OpsUser user, HttpServletRequest req) {
        String sha = photos.deleteService(user.loginId());
        audit.record(user.loginId(), null, OpsAudit.Action.SERVICE_BACKGROUND_DELETE, "sha256=" + sha,
                req.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(photos.service());
    }

    @ExceptionHandler(ImageException.class)
    ResponseEntity<Map<String, String>> image(ImageException e) {
        return ResponseEntity.status(e.status()).cacheControl(CacheControl.noStore()).body(Map.of("error", e.getMessage()));
    }
}
