package com.glassehr.support;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenExempt;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import com.glassehr.auth.SupportContext;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 사용자 지원 전환 API(#197, docs/support-login-design.md 2.3).
 * <ul>
 *   <li>GET  /api/support-login/eligibility — 관리자 본인이 전환할 수 있는지와 이유(#243)</li>
 *   <li>GET  /api/support-login/candidates?q= — 전환할 수 있는 대상자 검색과 이유별 제외 인원(USER_SUPPORT_LOGIN)</li>
 *   <li>POST /api/support-login {subjectLoginId, reason} — 시작(USER_SUPPORT_LOGIN). 세션 ID 를 다시 발급한다</li>
 *   <li>GET  /api/support-login/current — 띠 표시용 전환 상태, 전환 중이 아니면 204</li>
 *   <li>POST /api/support-login/end — 종료(MANUAL). 전환 중이 아니면 204</li>
 * </ul>
 * 시작·검색은 전환 중에 막는다(다시 전환 금지, 3.1). 종료·상태는 어느 모듈을 구독하든 쓸 수 있어야 해서 모듈이 없다.
 */
@RestController
@RequestMapping("/api/support-login")
@Screen("settings") // 후보·자격·시작은 설정 화면(설계 7장). 상태·종료는 메서드에서 @ScreenExempt
public class SupportLoginController {

    private final SupportLoginService service;

    public SupportLoginController(SupportLoginService service) {
        this.service = service;
    }

    public record StartRequest(String subjectLoginId, String reason) {
    }

    @GetMapping("/candidates")
    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.USER_SUPPORT_LOGIN)
    @BlockedDuringSupport
    public ResponseEntity<SupportLoginService.CandidateResult> candidates(@RequestParam(name = "q", required = false) String q,
            AuthUser user, HttpServletRequest req) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.candidates(user, q, req.getRemoteAddr()));
    }

    /** 검색 전 자격 확인(#243): 관리자 본인이 전환을 시작할 수 있는지와 안 되는 이유·다음 할 일. */
    @GetMapping("/eligibility")
    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.USER_SUPPORT_LOGIN)
    @BlockedDuringSupport
    public ResponseEntity<SupportLoginService.Eligibility> eligibility(AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.eligibility(user));
    }

    @PostMapping
    @RequiresModule(TenantModules.SYSTEM)
    @RequiresPermission(Permission.USER_SUPPORT_LOGIN)
    @BlockedDuringSupport
    public ResponseEntity<?> start(@RequestBody(required = false) StartRequest body, AuthUser user, HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        if (session == null || session.getAttribute(AuthInterceptor.SESSION_LOGIN_ID) == null) {
            // test 프로필 헤더 요청(세션 없음)은 전환을 둘 곳이 없다.
            return error(HttpStatus.BAD_REQUEST, "로그인한 뒤에 지원 전환을 할 수 있어요");
        }
        StartRequest b = body == null ? new StartRequest(null, null) : body;
        SupportLoginService.Started s = service.start(user, b.subjectLoginId(), b.reason(), req.getRemoteAddr());
        // 세션 고정 방지: 로그인과 같이 세션 ID 를 다시 발급한다(2.3). 관리자 세션 키는 그대로 두고 전환 키만 더한다(2.2).
        req.changeSessionId();
        session.setAttribute(AuthInterceptor.SESSION_SUPPORT_ID, s.supportId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(s);
    }

    @GetMapping("/current")
    @ScreenExempt("지원 전환 상태(전환 중 모든 화면, 대상자 화면 권한과 무관)")
    @RequiresPermission
    public ResponseEntity<SupportContext.Status> current(AuthUser user) {
        if (user.support() == null) {
            return ResponseEntity.noContent().build();
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(user.support().status(user.loginId(), service.now()));
    }

    @PostMapping("/end")
    @ScreenExempt("지원 전환 종료(전환 중 모든 화면의 배너, 대상자 화면 권한과 무관)")
    @RequiresPermission
    public ResponseEntity<Void> end(AuthUser user, HttpServletRequest req) {
        if (user.support() != null) {
            service.end(user.enterCd(), user.support().supportId(), SupportLoginService.END_MANUAL);
            HttpSession session = req.getSession(false);
            if (session != null) {
                session.removeAttribute(AuthInterceptor.SESSION_SUPPORT_ID);
                req.changeSessionId();
            }
        }
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(SupportLoginException.class)
    ResponseEntity<Map<String, String>> rejected(SupportLoginException e) {
        return error(e.status(), e.getMessage());
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
