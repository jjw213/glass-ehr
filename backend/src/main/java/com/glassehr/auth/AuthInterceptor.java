package com.glassehr.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import com.glassehr.menu.ScreenCatalog;
import com.glassehr.ops.OpsApi;
import com.glassehr.tenant.EnterCompany;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.AsyncHandlerInterceptor;
import org.springframework.util.ClassUtils;
import org.springframework.web.servlet.HandlerMapping;

/**
 * /api 아래 모든 요청의 권한 검사(API 단 검사 — 화면 메뉴 숨김과 별개로 서버에서 막는다).
 *
 * <ol>
 *   <li>{@link PublicApi} 메서드(헬스 체크·로그인·로그아웃)는 통과. 단 상태를 바꾸는 요청은 CSRF 헤더를 검사한다.</li>
 *   <li>세션의 로그인 아이디로 사용자를 찾는다(#76). 없거나 사용 중지면 401(남은 세션도 끊는다).
 *       역할은 DB에서 읽고 {@code X-Actor-Role} 헤더는 무시한다.</li>
 *   <li>상태를 바꾸는 요청(GET·HEAD·OPTIONS 외)에 {@code X-Requested-With: XMLHttpRequest} 헤더가 없으면 403(CSRF).</li>
 *   <li>{@link RequiresModule} 모듈을 세션 고객사가 구독하지 않았으면 403 "구독하지 않은 기능이에요"(#154).</li>
 *   <li>{@link RequiresPermission}이 없으면 403(빠뜨린 API가 열리지 않게).</li>
 *   <li>권한 중 하나도 없으면 403.</li>
 *   <li>{@link PrivacyAudit} 메서드에서 막히면 거부 로그를 남긴다.</li>
 * </ol>
 * 통과하면 {@link AuthUser}를 요청 속성에 넣고, 컨트롤러는 {@code AuthUser} 인자로 받아 데이터 범위를 검사한다.
 *
 * <p>{@code X-Actor-Id} 헤더 식별은 {@code test} 프로필에서만, 세션이 없을 때만 받는다. 그 밖의 프로필에서는 무시한다
 * (docs/auth-design.md 8장). 개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준: 인증한 사용자만 접근하게 통제한다.
 *
 * <p>CSRF: 세션 쿠키는 SameSite=Lax 이고, 상태를 바꾸는 요청은 사용자 지정 헤더를 요구한다. 다른 출처의 페이지는
 * CORS 사전 요청 없이 이 헤더를 붙일 수 없고, 이 서버는 CORS 를 열지 않는다.
 */
public class AuthInterceptor implements AsyncHandlerInterceptor {

    @Override
    public void afterConcurrentHandlingStarted(HttpServletRequest req, HttpServletResponse res, Object handler) {
        // 대량의 명세서 PDF를 만드는 비동기 다운로드만 기본 요청 제한 시간보다 길게 허용한다.
        if (handler instanceof HandlerMethod hm && req.isAsyncStarted()) {
            RequiresModule endpoint = hm.getMethodAnnotation(RequiresModule.class);
            if (endpoint != null && endpoint.payrollArchive()) {
                req.getAsyncContext().setTimeout(java.time.Duration.ofMinutes(30).toMillis());
            }
        }
    }

    public static final String ACTOR_ID_HEADER = "X-Actor-Id";
    /** test 프로필에서 X-Actor-Id 와 함께 받는 법인 헤더. 없으면 C001(#119). */
    public static final String ACTOR_ENTER_HEADER = "X-Actor-Enter";
    /** CSRF 방어용 사용자 지정 헤더와 값. 화면(api/http.ts)이 모든 요청에 붙인다. */
    public static final String CSRF_HEADER = "X-Requested-With";
    public static final String CSRF_HEADER_VALUE = "XMLHttpRequest";
    /** 화면에 적재된 법인. 상태 변경 시 세션의 현재 법인과 같아야 한다. */
    public static final String EXPECTED_ENTER_HEADER = "X-Expected-Enter";
    /** 세션에 넣는 로그인 아이디 속성 이름(LoginController 가 로그인 성공 시 넣는다). */
    public static final String SESSION_LOGIN_ID = "glassehr.auth.loginId";
    /** 세션의 주체 법인(로그인한 법인, 바뀌지 않음). docs/tenant-design.md 4.2 */
    public static final String SESSION_ENTER_CD = "glassehr.auth.enterCd";
    /** 세션의 현재 법인(업무 조회·수정의 법인 조건). 로그인 때 주체 법인으로 넣는다. */
    public static final String SESSION_CURRENT_ENTER_CD = "glassehr.auth.currentEnterCd";
    /** 세션의 현재 고객사(로그인한 법인의 고객사, 바뀌지 않음). docs/saas-design.md 2.3 */
    public static final String SESSION_TENANT_ID = "glassehr.auth.tenantId";
    /**
     * 사용자 지원 전환 중이면 support_login_session.support_id(#197, docs/support-login-design.md 2.2). 위 키들은 관리자 값
     * 그대로 두고 이 키만 더한다. 있으면 요청 주체는 대상자가 된다.
     */
    public static final String SESSION_SUPPORT_ID = "glassehr.support.id";
    /**
     * 관리자가 정해 준 비밀번호로 로그인해 먼저 바꿔야 하는 세션(#256). 값은 Boolean.TRUE. 있으면
     * {@link AllowedWhilePasswordMustChange} API 말고는 403. 비밀번호를 바꾸면 지운다(MyPasswordController).
     */
    public static final String SESSION_PASSWORD_MUST_CHANGE = "glassehr.auth.passwordMustChange";
    public static final String PASSWORD_CHANGE_REQUIRED = "PASSWORD_CHANGE_REQUIRED";
    static final String PASSWORD_CHANGE_REQUIRED_MESSAGE = "비밀번호를 먼저 바꿔 주세요";
    static final String ATTR = AuthUser.class.getName();
    /** 전환 중 막는 동작(#197, 설계 3.2). */
    static final String SUPPORT_BLOCKED = "SUPPORT_BLOCKED";
    static final String SUPPORT_BLOCKED_MESSAGE = "지원 전환 중에는 할 수 없는 작업이에요";
    /** 전환이 끝남(만료·권한 변경, 설계 2.4). 요청은 실행하지 않았다. 화면은 새로 고쳐 관리자 화면으로 돌아간다. */
    static final String SUPPORT_ENDED = "SUPPORT_ENDED";
    static final String SUPPORT_ENDED_MESSAGE = "지원 전환이 끝났어요. 화면을 새로 고치면 내 화면으로 돌아가요";
    private static final String CSRF_REJECT = "요청 출처를 확인할 수 없어요. 화면을 새로 고친 뒤 다시 시도해 주세요";
    private static final String STALE_ENTER_REJECT = "다른 화면에서 회사가 바뀌었어요. 새로 고친 뒤 다시 시도해 주세요";

    /** 구독하지 않은 모듈의 API(#154). */
    static final String MODULE_REJECT = "구독하지 않은 기능이에요";
    /** 읽기 전용 모듈(해지 뒤 정책 기간, #428)의 쓰기 API. */
    static final String MODULE_READ_ONLY_REJECT = "구독이 끝나 읽기 전용이에요. 조회와 내려받기만 할 수 있어요";

    private final AuthUserResolver resolver;
    private final PrivacyAccessLogger privacyLog;
    private final TenantModuleResolver modules;
    private final boolean acceptActorHeader;
    private final SupportSessionGate support;
    private final SupportActionSink actions;

    public AuthInterceptor(AuthUserResolver resolver, PrivacyAccessLogger privacyLog, TenantModuleResolver modules,
            boolean acceptActorHeader) {
        this(resolver, privacyLog, modules, acceptActorHeader, null, null);
    }

    public AuthInterceptor(AuthUserResolver resolver, PrivacyAccessLogger privacyLog, TenantModuleResolver modules,
            boolean acceptActorHeader, SupportSessionGate support) {
        this(resolver, privacyLog, modules, acceptActorHeader, support, null);
    }

    /**
     * @param modules           고객사가 켠 모듈(#154). {@link RequiresModule} API 를 고객사 구독으로 막는다
     * @param acceptActorHeader {@code X-Actor-Id} 헤더로 사용자를 믿을지. {@code test} 프로필에서만 true(AuthWebConfig).
     * @param support           지원 전환 세션 검사(#197). 없는 화면 테스트 슬라이스에서는 null — 그때 전환 표시가 있는
     *                          세션은 401 로 끊는다(전환을 확인할 수 없으면 관리자 권한으로 열지 않는다)
     * @param actions           지원 전환 중 변경 요청 기록(#198). support 가 있으면 함께 있어야 한다
     */
    public AuthInterceptor(AuthUserResolver resolver, PrivacyAccessLogger privacyLog, TenantModuleResolver modules,
            boolean acceptActorHeader, SupportSessionGate support, SupportActionSink actions) {
        this.resolver = resolver;
        this.privacyLog = privacyLog;
        this.modules = modules;
        this.acceptActorHeader = acceptActorHeader;
        this.support = support;
        this.actions = actions;
    }

    /** 메서드나 컨트롤러 클래스에 {@link BlockedDuringSupport}가 있나. */
    static boolean blockedDuringSupport(HandlerMethod hm) {
        return hm.hasMethodAnnotation(BlockedDuringSupport.class)
                || AnnotatedElementUtils.hasAnnotation(ClassUtils.getUserClass(hm.getBeanType()), BlockedDuringSupport.class);
    }

    private static Long sessionSupportId(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        return session != null && session.getAttribute(SESSION_SUPPORT_ID) instanceof Long id ? id : null;
    }

    /** API 가 속한 모듈. 메서드에 있으면 그것, 없으면 컨트롤러 클래스의 것. 둘 다 없으면 null(공개·인증 API). */
    static String moduleOf(HandlerMethod hm) {
        RequiresModule m = hm.getMethodAnnotation(RequiresModule.class);
        if (m == null) {
            m = AnnotatedElementUtils.findMergedAnnotation(ClassUtils.getUserClass(hm.getBeanType()), RequiresModule.class);
        }
        return m == null ? null : m.value();
    }

    /** API 가 속한 모듈 하위 옵션(#283). 메서드에 있으면 그것, 없으면 컨트롤러 클래스의 것. 없으면 null. */
    static String optionOf(HandlerMethod hm) {
        RequiresModuleOption o = hm.getMethodAnnotation(RequiresModuleOption.class);
        if (o == null) {
            o = AnnotatedElementUtils.findMergedAnnotation(ClassUtils.getUserClass(hm.getBeanType()), RequiresModuleOption.class);
        }
        return o == null ? null : o.value();
    }

    /** 요청한 주체(법인, 아이디). 둘 중 하나라도 없으면 그 값은 null. */
    record Principal(String enterCd, String loginId) {
    }

    /**
     * 세션의 주체 법인·로그인 아이디. 로그인 세션이 없고 test 프로필이면 X-Actor-Id·X-Actor-Enter(없으면 C001) 헤더.
     * 법인이 없는 세션(#119 전 세션)은 사용자를 찾지 않는다(401, 다시 로그인).
     */
    Principal principalOf(HttpServletRequest req) {
        String fromSession = sessionLoginId(req);
        if (fromSession != null) {
            Object home = req.getSession(false).getAttribute(SESSION_ENTER_CD);
            return new Principal(home instanceof String h ? h : null, fromSession);
        }
        if (!acceptActorHeader) {
            return new Principal(null, null);
        }
        String ent = req.getHeader(ACTOR_ENTER_HEADER);
        return new Principal(ent == null ? EnterCompany.DEFAULT_ENTER_CD : ent, req.getHeader(ACTOR_ID_HEADER));
    }

    /**
     * 현재 법인. 로그인 세션이면 세션의 현재 법인(그룹 관리자 전환 때만 주체 법인과 다르다. 다르면 resolver 가 전환 권한을
     * 다시 확인한다). 세션이 없는 test 프로필 헤더 요청은 전환이 없어 주체 법인과 같다.
     */
    static String currentEnterOf(HttpServletRequest req, Principal who) {
        if (sessionLoginId(req) != null) {
            return req.getSession(false).getAttribute(SESSION_CURRENT_ENTER_CD) instanceof String c ? c : null;
        }
        return who.enterCd();
    }

    /** 비밀번호를 먼저 바꿔야 하는 세션인가(#256). */
    public static boolean passwordMustChange(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        return session != null && Boolean.TRUE.equals(session.getAttribute(SESSION_PASSWORD_MUST_CHANGE));
    }

    private static String sessionLoginId(HttpServletRequest req) {
        HttpSession session = req.getSession(false);
        return session != null && session.getAttribute(SESSION_LOGIN_ID) instanceof String id ? id : null;
    }

    /**
     * 읽기 전용 모듈에서 허용하는 조회인가(#428). GET·HEAD 는 조회({@link ChangesState} 가 붙은 것 빼고), 그 밖의 메서드는
     * {@link ReadOnlyQuery} 가 붙은 것만 조회.
     */
    static boolean isQuery(HttpServletRequest req, HandlerMethod hm) {
        if (!changesState(req)) {
            return !hm.hasMethodAnnotation(ChangesState.class);
        }
        return hm.hasMethodAnnotation(ReadOnlyQuery.class);
    }

    private static boolean changesState(HttpServletRequest req) {
        String m = req.getMethod();
        return !("GET".equals(m) || "HEAD".equals(m) || "OPTIONS".equals(m));
    }

    /**
     * CSRF 헤더 검사. test 프로필에서 세션 없이 X-Actor-Id 로 보낸 요청은 그 헤더 자체가 사용자 지정 헤더라
     * 같은 효과가 있어 통과시킨다(쿠키를 쓰지 않으므로 다른 출처 페이지가 사용자 권한으로 보낼 수도 없다).
     */
    private boolean csrfHeaderOk(HttpServletRequest req) {
        if (CSRF_HEADER_VALUE.equals(req.getHeader(CSRF_HEADER))) {
            return true;
        }
        return acceptActorHeader && req.getHeader(ACTOR_ID_HEADER) != null && sessionLoginId(req) == null;
    }

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) throws IOException {
        if (!(handler instanceof HandlerMethod hm)) {
            return true; // 정적 자원·404 처리 등. 컨트롤러 메서드가 아니면 데이터를 돌려주지 않는다.
        }
        // 운영자 API 는 고객사 검사로 열지 않는다(#176). 경로를 /api/ops 밖에 잘못 붙여도 고객사 세션으로 못 부른다.
        if (AnnotatedElementUtils.hasAnnotation(ClassUtils.getUserClass(hm.getBeanType()), OpsApi.class)) {
            return reject(res, HttpStatus.UNAUTHORIZED, "로그인이 필요해요");
        }
        // 지원 전환 중 차단 대상인 공개 API는 아래 세션 검증과 차단 기록 절차를 거친다.
        if (hm.hasMethodAnnotation(PublicApi.class) && !(sessionSupportId(req) != null && blockedDuringSupport(hm))) {
            if (changesState(req) && !csrfHeaderOk(req)) {
                return reject(res, HttpStatus.FORBIDDEN, CSRF_REJECT);
            }
            return true;
        }
        PrivacyAudit audit = hm.getMethodAnnotation(PrivacyAudit.class);
        Principal who = principalOf(req);
        Optional<AuthUser> found;
        try {
            found = resolver.resolve(who.enterCd(), who.loginId(), currentEnterOf(req, who), req.getRemoteAddr());
        } catch (TenantUnavailableException e) {
            // 고객사 정지·해지·체험 종료: 남은 세션도 끊고 안내한다(#151, docs/saas-design.md 2.2).
            if (audit != null) {
                privacyLog.logAnonymousDenied(who.enterCd(), who.loginId(), req.getRemoteAddr(), targetEmpId(req),
                        audit.item(), audit.action(), req.getRequestURI());
            }
            if (sessionLoginId(req) != null) {
                req.getSession(false).invalidate();
            }
            return reject(res, HttpStatus.UNAUTHORIZED, TenantUnavailableException.MESSAGE);
        }
        // 세션의 고객사와 지금 법인의 고객사가 다르면(법인이 다른 고객사로 옮겨짐) 남은 세션을 쓰지 못하게 한다.
        // 고객사 속성이 없는 세션(#151 전 로그인)은 DB 의 법인 → 고객사를 그대로 쓴다.
        if (found.isPresent() && sessionLoginId(req) != null
                && req.getSession(false).getAttribute(SESSION_TENANT_ID) instanceof String t
                && !t.equals(found.get().tenantId())) {
            found = Optional.empty();
        }
        if (found.isEmpty()) {
            if (audit != null) {
                privacyLog.logAnonymousDenied(who.enterCd(), who.loginId(), req.getRemoteAddr(), targetEmpId(req),
                        audit.item(),
                        audit.action(), req.getRequestURI());
            }
            if (sessionLoginId(req) != null) {
                req.getSession(false).invalidate(); // 사용 중지·삭제된 사용자의 남은 세션
            }
            return reject(res, HttpStatus.UNAUTHORIZED, "로그인이 필요해요");
        }
        if (changesState(req) && !csrfHeaderOk(req)) {
            return reject(res, HttpStatus.FORBIDDEN, CSRF_REJECT);
        }
        AuthUser user = found.get();
        // 관리자가 정해 준 비밀번호로 들어온 세션은 비밀번호를 바꾸기 전까지 내 정보·내 비밀번호 변경만 쓴다(#256).
        if (passwordMustChange(req) && !hm.hasMethodAnnotation(AllowedWhilePasswordMustChange.class)) {
            if (audit != null) {
                privacyLog.log(user, targetEmpId(req), audit.item(), audit.action(), PrivacyAccessLog.Result.DENIED,
                        req.getRequestURI());
            }
            return reject(res, HttpStatus.FORBIDDEN, PASSWORD_CHANGE_REQUIRED, PASSWORD_CHANGE_REQUIRED_MESSAGE);
        }
        // 사용자 지원 전환 중(#197, 설계 2.2·2.4): 관리자 본인은 위에서 확인했다. 전환을 재검사해 대상자로 바꾸고,
        // 끝났으면(만료·권한 변경) 전환 표시를 지우고 요청을 실행하지 않는다. 다음 요청부터 관리자 본인 세션이다.
        Long supportId = sessionSupportId(req);
        if (supportId != null) {
            if (support == null) {
                req.getSession(false).invalidate();
                return reject(res, HttpStatus.UNAUTHORIZED, "로그인이 필요해요");
            }
            Optional<AuthUser> subject = support.subjectFor(user, supportId, req.getRemoteAddr());
            if (subject.isEmpty()) {
                req.getSession(false).removeAttribute(SESSION_SUPPORT_ID);
                return reject(res, HttpStatus.CONFLICT, SUPPORT_ENDED, SUPPORT_ENDED_MESSAGE);
            }
            user = subject.get();
        }
        String expectedEnter = req.getHeader(EXPECTED_ENTER_HEADER);
        if (changesState(req) && expectedEnter != null && !expectedEnter.equals(user.enterCd())) {
            recordRejected(user, req, HttpStatus.CONFLICT, false);
            return reject(res, HttpStatus.CONFLICT, STALE_ENTER_REJECT);
        }
        // 고객사가 구독하지 않은 모듈의 API 는 서버에서 막는다(#154, docs/saas-design.md 2.4 — 메뉴만 숨기지 않는다).
        // 모듈 하위 옵션(#283)도 같은 응답으로 막는다. 옵션 목록은 부모 모듈이 꺼지면 이미 빠져 있다.
        // 읽기 전용 모듈(#428, 해지 뒤 정책 기간)은 조회만 허용하고 쓰기는 안내 문구와 함께 403. 옵션은 부모가 읽기 전용이면 꺼진 것.
        String module = moduleOf(hm);
        String option = optionOf(hm);
        String moduleReject = null;
        if (module != null && !modules.enabledModules(user.tenantId()).contains(module)) {
            boolean readOnly = modules.readOnlyModules(user.tenantId()).containsKey(module);
            if (!readOnly) {
                moduleReject = MODULE_REJECT;
            } else if (TenantModules.PAYROLL.equals(module)) {
                RequiresModule endpoint = hm.getMethodAnnotation(RequiresModule.class);
                if (endpoint == null || !endpoint.payrollArchive() || !isQuery(req, hm)) {
                    moduleReject = MODULE_READ_ONLY_REJECT;
                } else {
                    req.setAttribute(RequiresModule.ARCHIVE_ONLY, true);
                }
            } else if (!isQuery(req, hm) && !hm.hasMethodAnnotation(FinalCloseWrite.class)) {
                // 마지막 달 마감(#430)은 읽기 전용 기간에도 허용 — 종료일이 속한 달까지인지는 서비스가 본다.
                moduleReject = MODULE_READ_ONLY_REJECT;
            }
        }
        if (moduleReject == null && option != null && !modules.enabledOptions(user.tenantId()).contains(option)) {
            moduleReject = MODULE_REJECT;
        }
        if (moduleReject != null) {
            if (audit != null) {
                privacyLog.log(user, targetEmpId(req), audit.item(), audit.action(), PrivacyAccessLog.Result.DENIED,
                        req.getRequestURI());
            }
            recordRejected(user, req, HttpStatus.FORBIDDEN, false);
            return reject(res, HttpStatus.FORBIDDEN, moduleReject);
        }
        // 전환 중 막는 동작은 권한 검사 바로 앞 이 한 곳에서 막는다(설계 3.2). 화면 버튼 비활성화는 보조다.
        if (user.support() != null && blockedDuringSupport(hm)) {
            recordRejected(user, req, HttpStatus.FORBIDDEN, true);
            return reject(res, HttpStatus.FORBIDDEN, SUPPORT_BLOCKED, SUPPORT_BLOCKED_MESSAGE);
        }
        RequiresPermission rp = hm.getMethodAnnotation(RequiresPermission.class);
        boolean allowed = rp != null && ((rp.value().length == 0 && rp.orViewScreen().isEmpty())
                || user.hasAny(rp.value())
                || (!rp.orViewScreen().isEmpty() && user.can(rp.orViewScreen(), ScreenAction.VIEW)));
        if (!allowed) {
            if (audit != null) {
                privacyLog.log(user, targetEmpId(req), audit.item(), audit.action(), PrivacyAccessLog.Result.DENIED,
                        req.getRequestURI());
            }
            recordRejected(user, req, HttpStatus.FORBIDDEN, false);
            return reject(res, HttpStatus.FORBIDDEN, "이 기능을 쓸 권한이 없어요");
        }
        // 화면 권한(#247, docs/menu-permission-design.md 5.1): 기능 권한 검사를 통과한 뒤 화면 × 동작을 함께 검사한다.
        if (!screenAllowed(hm, req, user)) {
            if (audit != null) {
                privacyLog.log(user, targetEmpId(req), audit.item(), audit.action(), PrivacyAccessLog.Result.DENIED,
                        req.getRequestURI());
            }
            recordRejected(user, req, HttpStatus.FORBIDDEN, false);
            return reject(res, HttpStatus.FORBIDDEN, SCREEN_REJECT);
        }
        req.setAttribute(ATTR, user);
        return true;
    }

    static final String SCREEN_REJECT = "이 화면 권한이 없어요";

    /**
     * 화면 검사(설계 5.1, 단계 적용 목록은 #252 에서 없앴다). {@link ScreenExempt} 면 통과, {@link Screen} 이 없으면 거부(기본 거부), 있으면 나열한 화면 중 하나라도
     * 그 동작이 되면 허용한다.
     */
    static boolean screenAllowed(HandlerMethod hm, HttpServletRequest req, AuthUser user) {
        return screenAllowed(ClassUtils.getUserClass(hm.getBeanType()), hm.getMethod(), req.getMethod(), user);
    }

    /** {@link #screenAllowed(HandlerMethod, HttpServletRequest, AuthUser)} 를 컨트롤러 클래스·메서드로(표시 검사 테스트용). */
    static boolean screenAllowed(Class<?> controller, java.lang.reflect.Method method, String httpMethod, AuthUser user) {
        // 메서드 표시가 클래스 표시보다 앞선다.
        if (AnnotatedElementUtils.hasAnnotation(method, ScreenExempt.class)) {
            return true;
        }
        Screen s = AnnotatedElementUtils.findMergedAnnotation(method, Screen.class);
        if (s == null) {
            if (AnnotatedElementUtils.hasAnnotation(controller, ScreenExempt.class)) {
                return true;
            }
            s = AnnotatedElementUtils.findMergedAnnotation(controller, Screen.class);
        }
        if (s != null) {
            for (ScreenAction action : s.action()) {
                if (user.canAny(s.value(), action.resolve(httpMethod))) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 지원 전환 중 preHandle 에서 거부한 변경 요청을 거부 직전에 남긴다(#198, 설계 4.1). afterCompletion 은 preHandle 이
     * true 를 돌려준 요청에만 불리므로 여기서 따로 남긴다. 전환이 아니거나 조회 요청이면 아무것도 안 한다.
     */
    private void recordRejected(AuthUser user, HttpServletRequest req, HttpStatus status, boolean blocked) {
        if (user.support() != null && changesState(req) && actions != null) {
            actions.record(user, req, status.value(), blocked);
        }
    }

    /**
     * 지원 전환 중 GET·HEAD·OPTIONS 를 뺀 요청은 끝난 뒤 결과와 함께 남긴다(#198, 설계 4.1). 서비스가 빠뜨릴 수 없게
     * 이 한 곳에서 남긴다. 처리되지 않은 예외로 끝났는데 상태가 아직 성공이면 500 으로 본다.
     * 기록 자체가 실패하면 Spring 이 예외를 로그로 남긴다(응답은 이미 나갔다).
     */
    @Override
    public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
        if (actions == null || !changesState(req) || !(req.getAttribute(ATTR) instanceof AuthUser user)
                || user.support() == null) {
            return;
        }
        int status = res.getStatus();
        if (ex != null && status < 400) {
            status = HttpStatus.INTERNAL_SERVER_ERROR.value();
        }
        actions.record(user, req, status, false);
    }

    /** 경로 변수 empId(숫자일 때만). */
    private static Long targetEmpId(HttpServletRequest req) {
        Object vars = req.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (vars instanceof Map<?, ?> m && m.get("empId") instanceof String s) {
            try {
                return Long.valueOf(s);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static boolean reject(HttpServletResponse res, HttpStatus status, String msg) throws IOException {
        res.setStatus(status.value());
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.getWriter().write("{\"error\":\"" + msg + "\"}"); // msg 는 위의 고정 문구(따옴표 없음)
        return false;
    }

    /** 화면이 구분해 처리할 코드를 함께 보낸다(code·msg 모두 위의 고정 문구). */
    private static boolean reject(HttpServletResponse res, HttpStatus status, String code, String msg) throws IOException {
        res.setStatus(status.value());
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setContentType(MediaType.APPLICATION_JSON_VALUE);
        res.getWriter().write("{\"code\":\"" + code + "\",\"error\":\"" + msg + "\"}");
        return false;
    }
}
