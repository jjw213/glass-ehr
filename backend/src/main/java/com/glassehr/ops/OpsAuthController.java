package com.glassehr.ops;

import com.glassehr.auth.PublicApi;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영자 로그인·로그아웃·현재 운영자(#176). 고객사 로그인(/api/auth/login)과 따로다.
 * 비밀번호와 TOTP 코드를 한 요청으로 받고, 둘 다 맞을 때만 세션을 만든다(TOTP 없이 로그인 불가).
 */
@RestController
@OpsApi
public class OpsAuthController {

    public record LoginRequest(String loginId, String password, String totpCode) {
    }

    public record Me(String loginId) {
    }

    private static final DateTimeFormatter HM = DateTimeFormatter.ofPattern("HH:mm");
    private static final String BAD = "아이디, 비밀번호 또는 인증 코드가 맞지 않아요";
    private static final int MAX_INPUT = 200;

    private final OpsAccountService accounts;
    private final OpsAudit audit;

    public OpsAuthController(OpsAccountService accounts, OpsAudit audit) {
        this.accounts = accounts;
        this.audit = audit;
    }

    @PostMapping("/api/ops/auth/login")
    @PublicApi
    public ResponseEntity<?> login(@RequestBody(required = false) LoginRequest body, HttpServletRequest req) {
        if (body == null || isBlank(body.loginId()) || body.password() == null || body.password().isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "아이디와 비밀번호를 입력해 주세요");
        }
        if (isBlank(body.totpCode())) {
            return error(HttpStatus.BAD_REQUEST, "인증 앱의 6자리 코드를 입력해 주세요");
        }
        if (body.loginId().length() > MAX_INPUT || body.password().length() > MAX_INPUT
                || body.totpCode().length() > MAX_INPUT) {
            return error(HttpStatus.UNAUTHORIZED, BAD);
        }
        OpsAccountService.Result r = accounts.login(body.loginId(), body.password(), body.totpCode().strip(),
                req.getRemoteAddr());
        if (r.outcome() == OpsAccountService.Outcome.LOCKED) {
            return error(HttpStatus.LOCKED, "로그인에 여러 번 실패해 계정이 잠겼어요. " + r.lockedUntil().format(HM)
                    + " 이후 다시 시도해 주세요");
        }
        if (r.outcome() != OpsAccountService.Outcome.OK) {
            return error(HttpStatus.UNAUTHORIZED, BAD);
        }
        // 세션 고정 방지 + 고객사 세션 속성이 남지 않게 새 세션으로 시작한다.
        HttpSession old = req.getSession(false);
        if (old != null) {
            old.invalidate();
        }
        HttpSession session = req.getSession(true);
        session.setAttribute(OpsAuthInterceptor.SESSION_OPS_LOGIN_ID, r.loginId());
        // 고객사 세션의 PRINCIPAL_NAME(법인:아이디)과 겹치지 않게 앞에 표시를 붙인다.
        session.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "ops:" + r.loginId());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Me(r.loginId()));
    }

    @PostMapping("/api/ops/auth/logout")
    @PublicApi
    public ResponseEntity<Void> logout(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        if (session != null) {
            String id = OpsAuthInterceptor.sessionOpsId(req);
            if (id != null) {
                audit.record(id, null, OpsAudit.Action.LOGOUT, null, req.getRemoteAddr());
                session.invalidate(); // 운영자 세션만 끊는다(고객사 세션이면 건드리지 않는다)
            }
        }
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/api/ops/auth/me")
    public ResponseEntity<Me> me(OpsUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Me(user.loginId()));
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String msg) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("error", msg));
    }
}
