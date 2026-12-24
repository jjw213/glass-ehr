package com.glassehr.display;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PublicApi;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenExempt;
import com.glassehr.display.BackgroundPhotoService.CompanyView;
import com.glassehr.display.BackgroundPhotoService.LoginView;
import com.glassehr.display.BackgroundPhotoService.MyView;
import com.glassehr.display.BackgroundPhotoService.PhotoRef;
import com.glassehr.tenant.EnterImageService.ImageException;
import com.glassehr.tenant.TenantIdentifier;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 배경 사진 API(#391).
 * <ul>
 *   <li>내 사진(본인만, 세션 사용자): GET /api/me/background-photo(설정 칸), POST(올리기·바꾸기 multipart file, focus, dim —
 *       file 없이 보내면 초점·어둡게 하기만), PUT /api/me/background-photo/use {use}, DELETE, GET /{sha}?size=small(본문)</li>
 *   <li>회사 사진 본문(그 법인 사용자): GET /api/backgrounds/{app|login}/{sha}?size=small</li>
 *   <li>회사 사진 관리(회사 설정 권한 EMP_WRITE, 화면 enterSettings): GET /api/enter-backgrounds, POST·DELETE
 *       /api/enter-backgrounds/{APP|LOGIN}</li>
 *   <li>로그인 배경(로그인 전): GET /api/auth/login-background?enterCd= , GET /api/auth/login-background/{enterCd}/{sha}.
 *       고객사는 회사 코드·접속 주소로 정한 세션 값({@link TenantIdentifier#tenantIdOf})만 쓴다.</li>
 * </ul>
 * 본문은 주소에 내용 해시가 있어 1년 캐시한다(바꾸면 새 주소). 세션 사진은 private, nosniff.
 */
@RestController
public class BackgroundPhotoController {

    private static final CacheControl IMMUTABLE_PRIVATE = CacheControl.maxAge(Duration.ofDays(365)).cachePrivate().immutable();

    private final BackgroundPhotoService service;
    private final TenantIdentifier tenants;

    public BackgroundPhotoController(BackgroundPhotoService service, TenantIdentifier tenants) {
        this.service = service;
        this.tenants = tenants;
    }

    public record UseRequest(Boolean use) {
    }

    // ---------------------------------------------------------------- 내 사진

    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @GetMapping("/api/me/background-photo")
    @ScreenExempt("내 배경 사진(설정 화면)")
    public MyView my(AuthUser user) {
        return service.my(user);
    }

    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @BlockedDuringSupport
    @PostMapping(value = "/api/me/background-photo", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ScreenExempt("내 배경 사진 올리기(설정 화면)")
    public MyView saveMine(@RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "focus", required = false) String focus,
            @RequestParam(value = "dim", required = false) Integer dim, AuthUser user) throws IOException {
        return service.saveMine(user, file == null ? null : file.getBytes(), focus, dim);
    }

    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @BlockedDuringSupport
    @PutMapping("/api/me/background-photo/use")
    @ScreenExempt("내 사진 고르기(설정 화면)")
    public MyView use(@RequestBody(required = false) UseRequest req, AuthUser user) {
        return service.useMine(user, req == null ? null : req.use());
    }

    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @BlockedDuringSupport
    @DeleteMapping("/api/me/background-photo")
    @ScreenExempt("내 배경 사진 지우기(설정 화면)")
    public MyView deleteMine(AuthUser user) {
        return service.deleteMine(user);
    }

    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @GetMapping("/api/me/background-photo/{sha}")
    @ScreenExempt("내 배경 사진 본문(모든 화면 배경)")
    public ResponseEntity<byte[]> myContent(@PathVariable String sha,
            @RequestParam(value = "size", required = false) String size, AuthUser user) {
        return jpeg(service.myContent(user, sha, "small".equals(size)), IMMUTABLE_PRIVATE);
    }

    // ---------------------------------------------------------------- 회사 사진 본문

    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @GetMapping("/api/backgrounds/{kind}/{sha}")
    @ScreenExempt("회사 배경 사진 본문(모든 화면 배경)")
    public ResponseEntity<byte[]> companyContent(@PathVariable String kind, @PathVariable String sha,
            @RequestParam(value = "size", required = false) String size, AuthUser user) {
        return jpeg(service.companyContent(user, kind, sha, "small".equals(size)), IMMUTABLE_PRIVATE);
    }

    // ---------------------------------------------------------------- 회사 사진 관리

    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.EMP_WRITE)
    @Screen("enterSettings")
    @GetMapping("/api/enter-backgrounds")
    public CompanyView company(AuthUser user) {
        return service.company(user.enterCd());
    }

    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.EMP_WRITE)
    @Screen("enterSettings")
    @PostMapping(value = "/api/enter-backgrounds/{kind}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CompanyView saveCompany(@PathVariable String kind,
            @RequestParam(value = "file", required = false) MultipartFile file,
            @RequestParam(value = "focus", required = false) String focus,
            @RequestParam(value = "dim", required = false) Integer dim, AuthUser user) throws IOException {
        return service.saveCompany(user.enterCd(), kind, file == null ? null : file.getBytes(), focus, dim,
                user.loginId());
    }

    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.EMP_WRITE)
    @Screen("enterSettings")
    @DeleteMapping("/api/enter-backgrounds/{kind}")
    public CompanyView deleteCompany(@PathVariable String kind, AuthUser user) {
        return service.deleteCompany(user.enterCd(), kind, user.loginId());
    }

    // ---------------------------------------------------------------- 로그인 전

    @GetMapping("/api/auth/login-background")
    @PublicApi
    public ResponseEntity<LoginView> login(@RequestParam(value = "enterCd", required = false) String enterCd,
            HttpServletRequest req) {
        return service.login(tenants.tenantIdOf(req), enterCd)
                .map(v -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/api/auth/login-background/{enterCd}/{sha}")
    @PublicApi
    public ResponseEntity<byte[]> loginContent(@PathVariable String enterCd, @PathVariable String sha,
            @RequestParam(value = "size", required = false) String size, HttpServletRequest req) {
        return jpeg(service.loginContent(tenants.tenantIdOf(req), enterCd, sha, "small".equals(size)), IMMUTABLE_PRIVATE);
    }

    /** 서비스 기본 로그인 배경(#412, 회사 코드 입력 전·고객사 배경 없음). 고객사 정보 없음, 없으면 204. */
    @GetMapping("/api/auth/default-login-background")
    @PublicApi
    public ResponseEntity<PhotoRef> defaultLogin() {
        return service.serviceLogin()
                .map(v -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v))
                .orElseGet(() -> ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
    }

    /** 기본 로그인 배경 본문. 주소에 내용 해시가 있어 로그인 배경 본문과 같이 1년 캐시한다. */
    @GetMapping("/api/auth/default-login-background/{sha}")
    @PublicApi
    public ResponseEntity<byte[]> defaultLoginContent(@PathVariable String sha,
            @RequestParam(value = "size", required = false) String size) {
        return jpeg(service.serviceContent(sha, "small".equals(size)), IMMUTABLE_PRIVATE);
    }

    private static ResponseEntity<byte[]> jpeg(byte[] body, CacheControl cache) {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).cacheControl(cache)
                .header("X-Content-Type-Options", "nosniff").body(body);
    }

    @ExceptionHandler(ImageException.class)
    ResponseEntity<Map<String, String>> image(ImageException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }
}
