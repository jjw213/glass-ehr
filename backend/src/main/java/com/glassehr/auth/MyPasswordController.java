package com.glassehr.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내 비밀번호 변경(#255). 로그인한 사용자 모두가 어느 모듈을 구독하든 쓴다(인증 API, 화면 권한과 무관).
 * <ul>
 *   <li>GET /api/me/password — 규칙 안내(법인 최소 길이)와 이 세션에서 바꿀 수 있는지(메뉴 표시용)</li>
 *   <li>POST /api/me/password {currentPassword, newPassword} — 204. 지금 세션은 두고 같은 계정의 다른 세션은 모두 끝낸다</li>
 * </ul>
 * 비밀번호 원문은 응답·로그에 남기지 않는다. 지원 전환(대리 접속) 중에는 둘 다 403(화면은 메뉴를 숨긴다).
 */
@RestController
@BlockedDuringSupport
public class MyPasswordController {

    /** 요청 본문. 원문이 로그에 찍히지 않게 toString 을 가린다. */
    public record ChangeRequest(String currentPassword, String newPassword) {
        @Override
        public String toString() {
            return "ChangeRequest[****]";
        }
    }

    private final MyPasswordService service;
    private final ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions;

    public MyPasswordController(MyPasswordService service,
            ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    @GetMapping("/api/me/password")
    @RequiresPermission
    @ScreenExempt("내 비밀번호 변경 안내(모든 화면 공통 사용자 메뉴)")
    @AllowedWhilePasswordMustChange
    public ResponseEntity<MyPasswordService.Rule> rule(AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.rule(user));
    }

    @PostMapping("/api/me/password")
    @RequiresPermission
    @ScreenExempt("내 비밀번호 변경(모든 화면 공통 사용자 메뉴)")
    @AllowedWhilePasswordMustChange
    public ResponseEntity<Void> change(@RequestBody(required = false) ChangeRequest body, AuthUser user,
            HttpServletRequest req) {
        service.change(user, body == null ? null : body.currentPassword(), body == null ? null : body.newPassword());
        endOtherSessions(user, req);
        // 바꿨으니 변경 강제(#256)를 풀어 지금 세션으로 다른 화면을 쓴다. DB 표시는 서비스가 'N' 으로 바꿨다.
        HttpSession session = req.getSession(false);
        if (session != null) {
            session.removeAttribute(AuthInterceptor.SESSION_PASSWORD_MUST_CHANGE);
        }
        return ResponseEntity.noContent().build();
    }

    /**
     * 같은 계정(주체 법인:아이디, LoginController.startSession 의 PRINCIPAL_NAME)의 다른 세션을 지운다. 지금 세션은 둔다.
     * 세션 저장소가 없는 테스트 슬라이스에서는 건너뛴다.
     */
    private void endOtherSessions(AuthUser user, HttpServletRequest req) {
        FindByIndexNameSessionRepository<? extends Session> repo = sessions.getIfAvailable();
        if (repo == null) {
            return;
        }
        HttpSession current = req.getSession(false);
        String currentId = current == null ? null : current.getId();
        List<String> others = repo.findByPrincipalName(user.homeEnterCd() + ":" + user.loginId()).keySet().stream()
                .filter(id -> !id.equals(currentId)).toList();
        others.forEach(repo::deleteById);
    }

    @ExceptionHandler(MyPasswordService.ChangeException.class)
    ResponseEntity<Map<String, String>> failed(MyPasswordService.ChangeException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }
}
