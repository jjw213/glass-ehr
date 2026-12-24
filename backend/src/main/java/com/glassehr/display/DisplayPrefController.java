package com.glassehr.display;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.ScreenExempt;
import com.glassehr.display.DisplayPrefService.DisplayException;
import com.glassehr.display.DisplayPrefService.DisplayView;
import com.glassehr.display.DisplayPrefService.SaveRequest;
import com.glassehr.display.DisplayPrefService.ThemeRequest;
import com.glassehr.tenant.TenantModules;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내 화면 설정(#390). 로그인한 사용자 본인의 값만 읽고 쓴다(대상 사용자를 요청으로 받지 않음).
 * <ul>
 *   <li>GET /api/me/display — 적용할 배경 장면·야간 모드와 회사 고정 여부(로그인 뒤 초기 데이터에서 부름)</li>
 *   <li>PUT /api/me/display {scene, night} — 내 값 저장. 회사가 고정했으면 409, 지원 전환 중이면 403</li>
 *   <li>PUT /api/me/display/theme {accent, glass, fontSize} — 내 테마 저장(#392, null = 회사 기본값). 409·403 같음</li>
 * </ul>
 * 회사 기본값·고정은 회사 설정 화면의 '화면 디자인' 묶음(법인 설정 API, EMP_WRITE)에서 바꾼다.
 */
@RestController
public class DisplayPrefController {

    private final DisplayPrefService service;

    public DisplayPrefController(DisplayPrefService service) {
        this.service = service;
    }

    // 홈(필수 모듈)과 같이 항상 켜져 있다.
    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @GetMapping("/api/me/display")
    @ScreenExempt("내 화면 설정(부트스트랩·설정 화면 공통)")
    public DisplayView my(AuthUser user) {
        return service.view(user);
    }

    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @BlockedDuringSupport
    @PutMapping("/api/me/display")
    @ScreenExempt("내 화면 설정 저장(설정 화면·모바일 메뉴 공통)")
    public DisplayView save(@RequestBody(required = false) SaveRequest req, AuthUser user) {
        return service.save(user, req);
    }

    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @BlockedDuringSupport
    @PutMapping("/api/me/display/theme")
    @ScreenExempt("내 화면 테마 저장(설정 화면)")
    public DisplayView saveTheme(@RequestBody(required = false) ThemeRequest req, AuthUser user) {
        return service.saveTheme(user, req);
    }

    @ExceptionHandler(DisplayException.class)
    ResponseEntity<Map<String, String>> failed(DisplayException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "요청 형식이 올바르지 않아요"));
    }
}
