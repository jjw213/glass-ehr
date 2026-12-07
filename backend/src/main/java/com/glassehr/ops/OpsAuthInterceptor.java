package com.glassehr.ops;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.PublicApi;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * {@code /api/ops/**} 운영자 API 검사(#176, docs/saas-design.md 2장).
 *
 * <ol>
 *   <li>{@link OpsApi} 컨트롤러가 아니면 401(고객사 업무 API 를 운영자 경로로 부를 수 없다).</li>
 *   <li>상태를 바꾸는 요청은 CSRF 헤더({@code X-Requested-With: XMLHttpRequest})가 없으면 403.</li>
 *   <li>{@link PublicApi}(운영자 로그인·로그아웃)는 통과.</li>
 *   <li>세션에 운영자 아이디가 없거나(고객사 세션 포함) 사용 중지된 운영자면 401. 고객사 세션 속성은 보지 않는다.</li>
 * </ol>
 * 고객사 세션은 운영자 속성이 없어 401 이고, 운영자 세션은 고객사 속성이 없어 고객사 API 에서 401 이다
 * (로그인할 때마다 세션을 새로 만들어 두 속성이 한 세션에 같이 있지 않다).
 */
public class OpsAuthInterceptor implements HandlerInterceptor {

    /** 운영자 세션 속성(운영자 아이디). 고객사 세션 속성({@code glassehr.auth.*})과 따로다. */
    public static final String SESSION_OPS_LOGIN_ID = "glassehr.ops.loginId";
    static final String ATTR = OpsUser.class.getName();

    private final OpsAccountService accounts;

    public OpsAuthInterceptor(OpsAccountService accounts) {
        this.accounts = accounts;
    }

    static boolean isOpsHandler(HandlerMethod hm) {
        return AnnotatedElementUtils.hasAnnotation(ClassUtils.getUserClass(hm.getBeanType()), OpsApi.class);
    }

    /** 세션의 운영자 아이디. 없으면 null. */
    static String sessionOpsId(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        return s != null && s.getAttribute(SESSION_OPS_LOGIN_ID) instanceof String id ? id : null;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod hm)) {
            return true;
        }
        if (!isOpsHandler(hm)) {
            return reject(res, HttpStatus.UNAUTHORIZED, "운영자 API 가 아니에요");
        }
        String m = req.getMethod();
        boolean changes = !("GET".equals(m) || "HEAD".equals(m) || "OPTIONS".equals(m));
        if (changes && !AuthInterceptor.CSRF_HEADER_VALUE.equals(req.getHeader(AuthInterceptor.CSRF_HEADER))) {
            return reject(res, HttpStatus.FORBIDDEN, "요청 출처를 확인할 수 없어요. 화면을 새로 고친 뒤 다시 시도해 주세요");
        }
        if (hm.hasMethodAnnotation(PublicApi.class)) {
            return true;
        }
        String id = sessionOpsId(req);
        if (id == null || !accounts.isActive(id)) {
            if (id != null) {
                req.getSession(false).invalidate(); // 사용 중지된 운영자의 남은 세션
            }
            return reject(res, HttpStatus.UNAUTHORIZED, "운영자 로그인이 필요해요");
        }
        req.setAttribute(ATTR, new OpsUser(id));
        return true;
    }

    private static boolean reject(HttpServletResponse res, HttpStatus status, String msg) throws IOException {
        res.setStatus(status.value());
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.getWriter().write("{\"error\":\"" + msg + "\"}"); // msg 는 위의 고정 문구(따옴표 없음)
        return false;
    }
}
