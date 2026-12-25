package com.glassehr.auth;

import com.glassehr.tenant.TenantModules;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 관리자 비밀번호 초기화(#256). POST /api/admin/users/{loginId}/password-reset — 현재 법인 계정만, 계정·역할 관리 권한
 * (ROLE_MANAGE)과 역할·권한 화면 저장 권한. 응답 본문에만 임시 비밀번호를 한 번 담는다(캐시 금지). 성공하면 그 계정의
 * 세션을 모두 끝낸다. 지원 전환 중에는 막는다(비밀번호·로그인 정보 변경, docs/support-login-design.md 3.2).
 */
@RestController
@RequiresModule(TenantModules.SYSTEM)
@Screen({"tenantRoles", "appUsers"})
@BlockedDuringSupport
public class AdminPasswordResetController {

    public record ResetResponse(String loginId, String temporaryPassword) {
        @Override
        public String toString() {
            return "ResetResponse[loginId=" + loginId + ", temporaryPassword=****]";
        }
    }

    private final AdminPasswordResetService service;
    private final ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions;

    public AdminPasswordResetController(AdminPasswordResetService service,
            ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    @PostMapping("/api/admin/users/{loginId}/password-reset")
    @RequiresPermission(Permission.ROLE_MANAGE)
    public ResponseEntity<ResetResponse> reset(@PathVariable String loginId, AuthUser user) {
        AdminPasswordResetService.Result r = service.reset(user, loginId);
        endSessions(sessions, r.enterCd(), r.loginId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new ResetResponse(r.loginId(), r.temporaryPassword()));
    }

    /**
     * 그 계정(법인:아이디, LoginController.startSession 의 PRINCIPAL_NAME)의 세션을 모두 지운다. 저장소가 없으면 건너뛴다.
     * 비밀번호 찾기 변경(#257)도 이것을 쓴다.
     */
    static void endSessions(ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions,
            String enterCd, String loginId) {
        FindByIndexNameSessionRepository<? extends Session> repo = sessions.getIfAvailable();
        if (repo == null) {
            return;
        }
        repo.findByPrincipalName(enterCd + ":" + loginId).keySet().stream().toList().forEach(repo::deleteById);
    }

    @ExceptionHandler(AdminPasswordResetService.ResetException.class)
    ResponseEntity<Map<String, String>> failed(AdminPasswordResetService.ResetException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }
}
