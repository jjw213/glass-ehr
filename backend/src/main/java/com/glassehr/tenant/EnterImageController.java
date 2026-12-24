package com.glassehr.tenant;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.EnterImageService.ImageException;
import com.glassehr.tenant.EnterImageService.ImageView;
import com.glassehr.tenant.EnterImageService.Overview;
import com.glassehr.tenant.EnterImageStore.Content;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 법인 이미지(회사 로고·직인) API(#370). 회사 설정 화면의 '회사 이미지' 칸이 쓴다.
 * <ul>
 *   <li>GET /api/enter-images — 종류별 현재 상태와 올리기·바꾸기·지우기 기록</li>
 *   <li>GET /api/enter-images/{kind} — 미리보기 이미지 본문(LOGO·SEAL)</li>
 *   <li>POST /api/enter-images/{kind} — 올리기·바꾸기(multipart file)</li>
 *   <li>DELETE /api/enter-images/{kind} — 지우기</li>
 * </ul>
 * 권한: 모두 법인 관리 권한({@link Permission#EMP_WRITE}, 회사 설정과 같음). 직인은 위변조에 쓰일 수 있어 미리보기도
 * 관리 권한만 본다. 증명서 등 문서 출력은 이 API 를 거치지 않고 서버 안에서 {@link EnterImageService#content} 를 부른다.
 * 법인은 세션의 현재 법인만 쓴다(경로·본문으로 받지 않음) — 다른 법인 이미지는 볼 수도 바꿀 수도 없다.
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@RequestMapping("/api/enter-images")
@Screen("enterSettings")
public class EnterImageController {

    private final EnterImageService service;

    public EnterImageController(EnterImageService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @GetMapping
    public Overview overview(AuthUser user) {
        return service.overview(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @GetMapping("/{kind}")
    public ResponseEntity<byte[]> content(@PathVariable String kind, AuthUser user) {
        Content c = service.content(user.enterCd(), kind);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(c.mimeType()))
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .body(c.bytes());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping(value = "/{kind}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ImageView upload(@PathVariable String kind, @RequestParam("file") MultipartFile file, AuthUser user)
            throws IOException {
        return service.upload(user.enterCd(), kind, file.getBytes(), user.loginId(), user.clientIp());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @DeleteMapping("/{kind}")
    public ResponseEntity<Void> delete(@PathVariable String kind, AuthUser user) {
        service.delete(user.enterCd(), kind, user.loginId(), user.clientIp());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(ImageException.class)
    ResponseEntity<Map<String, String>> image(ImageException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }
}
