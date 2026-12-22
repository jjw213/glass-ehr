package com.glassehr.auth;

import com.glassehr.tenant.TenantIdentifier;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인 화면 비밀번호 찾기(#257). 모두 로그인 없이 부르는 API 다(상태를 바꾸는 요청은 CSRF 헤더 검사).
 * <ul>
 *   <li>GET /api/password-reset/available — {enabled}. 꺼져 있으면 화면은 "회사 관리자에게 초기화를 요청해 주세요".</li>
 *   <li>POST /api/password-reset/request {enterCd, loginId} — 200 {result: SENT|SSO_REQUIRED, message}. 없는 계정·메일 없는
 *       계정·정상 계정은 같은 응답. 고객사는 로그인 화면과 같이 서브도메인·회사 코드로 정한다(본문으로 받지 않음).
 *       400 입력 없음·고객사 미식별, 429 요청 횟수 초과, 503 {code: MAIL_DISABLED} 발송 기능 꺼짐.</li>
 *   <li>GET /api/password-reset/rule?token= — 링크가 유효하면 그 법인 비밀번호 규칙, 아니면 400 {code: INVALID_TOKEN}.</li>
 *   <li>POST /api/password-reset/confirm {token, newPassword} — 204. 그 계정 세션을 모두 끝낸다.
 *       400 {code: INVALID_TOKEN | POLICY_VIOLATION}.</li>
 * </ul>
 */
@RestController
// 비밀번호 변경 API 라 지원 전환 세션에서는 막는다(SupportBlockCoverageTest 경로 규칙, 설계 3.1). 로그인 전 호출에는 영향 없다.
@BlockedDuringSupport
public class PasswordResetController {

    static final String SENT_MESSAGE = "등록된 메일이 있으면 비밀번호 재설정 링크를 보냈어요. 메일함을 확인해 주세요";
    static final String SSO_MESSAGE = "이 회사는 회사 계정(SSO)으로 로그인해요. 로그인 화면에서 '회사 계정으로 로그인'을 눌러 주세요";

    public record ResetRequest(String enterCd, String loginId) {
    }

    /** 요청 본문. 비밀번호·토큰이 로그에 찍히지 않게 toString 을 가린다. */
    public record ConfirmRequest(String token, String newPassword) {
        @Override
        public String toString() {
            return "ConfirmRequest[****]";
        }
    }

    public record RequestResponse(PasswordResetService.Outcome result, String message) {
    }

    private final PasswordResetService service;
    private final PasswordResetMailer mailer;
    private final TenantIdentifier tenants;
    private final ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions;

    public PasswordResetController(PasswordResetService service, PasswordResetMailer mailer, TenantIdentifier tenants,
            ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions) {
        this.service = service;
        this.mailer = mailer;
        this.tenants = tenants;
        this.sessions = sessions;
    }

    @GetMapping("/api/password-reset/available")
    @PublicApi
    public Map<String, Boolean> available() {
        return Map.of("enabled", service.enabled());
    }

    @PostMapping("/api/password-reset/request")
    @PublicApi
    public ResponseEntity<?> request(@RequestBody(required = false) ResetRequest body, HttpServletRequest req) {
        String tenantId = tenants.tenantIdOf(req);
        if (service.enabled() && tenantId == null) {
            return error(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "회사 코드를 먼저 입력해 주세요");
        }
        PasswordResetService.RequestResult r = service.request(tenantId, body == null ? null : body.enterCd(),
                body == null ? null : body.loginId(), req.getRemoteAddr());
        // 트랜잭션이 끝난 뒤 따로 보낸다(응답 시간이 계정 존재 여부를 드러내지 않게).
        r.mail().ifPresent(mailer::sendAsync);
        String message = r.outcome() == PasswordResetService.Outcome.SSO_REQUIRED ? SSO_MESSAGE : SENT_MESSAGE;
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new RequestResponse(r.outcome(), message));
    }

    @GetMapping("/api/password-reset/rule")
    @PublicApi
    public ResponseEntity<PasswordResetService.Rule> rule(@RequestParam(required = false) String token,
            HttpServletRequest req) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.rule(hostTenant(req), token));
    }

    @PostMapping("/api/password-reset/confirm")
    @PublicApi
    public ResponseEntity<Void> confirm(@RequestBody(required = false) ConfirmRequest body, HttpServletRequest req) {
        PasswordResetService.Changed c = service.confirm(hostTenant(req), body == null ? null : body.token(),
                body == null ? null : body.newPassword(), req.getRemoteAddr());
        AdminPasswordResetController.endSessions(sessions, c.enterCd(), c.loginId());
        return ResponseEntity.noContent().build();
    }

    /** 요청 주소(서브도메인)로 정해진 고객사. 세션·회사 코드로 정한 고객사는 링크 확인에 쓰지 않는다. */
    private String hostTenant(HttpServletRequest req) {
        return tenants.identify(req).filter(i -> i.source() == TenantIdentifier.Source.HOST)
                .map(TenantIdentifier.Identified::tenantId).orElse(null);
    }

    @ExceptionHandler(PasswordResetService.ResetException.class)
    ResponseEntity<Map<String, String>> failed(PasswordResetService.ResetException e) {
        return error(e.status(), e.code(), e.getMessage());
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String code, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message, "code", code));
    }
}
