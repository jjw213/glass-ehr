package com.glassehr.auth;

import com.glassehr.tenant.TenantModules;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인 계정 관리(#444). 권한: 계정·역할 관리(ROLE_MANAGE, 역할 부여·비밀번호 초기화와 같은 권한)와 화면 appUsers.
 * 계정 만들기·사용 중지·잠금 풀기는 로그인 정보 변경이라 지원 전환 중에는 막는다(docs/support-login-design.md 3.2).
 * 만들기 응답에만 임시 비밀번호를 한 번 담는다(캐시 금지).
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@Screen("appUsers")
public class AppUserAdminController {

    private final AppUserAdminService service;
    private final PasswordResetMailer mailer;
    private final ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions;

    public AppUserAdminController(AppUserAdminService service, PasswordResetMailer mailer,
            ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions) {
        this.service = service;
        this.mailer = mailer;
        this.sessions = sessions;
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @GetMapping("/api/admin/app-users")
    public List<AppUserAdminService.Row> list(@RequestParam(required = false) String filter,
            @RequestParam(required = false) String q, AuthUser user) {
        AppUserAdminService.Filter f;
        try {
            f = filter == null || filter.isBlank() ? AppUserAdminService.Filter.ALL
                    : AppUserAdminService.Filter.valueOf(filter);
        } catch (IllegalArgumentException e) {
            throw new AppUserAdminService.AccountException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "필터 값이 올바르지 않아요");
        }
        return service.list(user, f, q);
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PostMapping("/api/admin/app-users")
    @BlockedDuringSupport
    public ResponseEntity<List<AppUserAdminService.Created>> create(
            @RequestBody(required = false) AppUserAdminService.CreateRequest req, AuthUser user) {
        AppUserAdminService.CreateResult r = service.create(user, req);
        // 트랜잭션이 끝난 뒤(토큰 저장 확정 후) 보낸다.
        r.mails().forEach(mailer::sendAsync);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(r.created());
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PostMapping("/api/admin/app-users/{loginId}/deactivate")
    @BlockedDuringSupport
    public ResponseEntity<Void> deactivate(@PathVariable String loginId, AuthUser user) {
        service.setActive(user, loginId, false);
        AdminPasswordResetController.endSessions(sessions, user.enterCd(), loginId.strip());
        return ResponseEntity.noContent().build();
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PostMapping("/api/admin/app-users/{loginId}/activate")
    @BlockedDuringSupport
    public ResponseEntity<Void> activate(@PathVariable String loginId, AuthUser user) {
        service.setActive(user, loginId, true);
        return ResponseEntity.noContent().build();
    }

    @RequiresPermission(Permission.ROLE_MANAGE)
    @PostMapping("/api/admin/app-users/{loginId}/unlock")
    @BlockedDuringSupport
    public ResponseEntity<Void> unlock(@PathVariable String loginId, AuthUser user) {
        service.unlock(user, loginId);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(AppUserAdminService.AccountException.class)
    ResponseEntity<Map<String, String>> failed(AppUserAdminService.AccountException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }
}
