package com.glassehr.tenant;

import com.glassehr.auth.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 요청이 어느 고객사의 것인지 정한다(#153, docs/saas-design.md 2.3). 순서:
 * <ol>
 *   <li>서브도메인: {@code glassehr.saas.base-domain} 이 설정돼 있고 요청 Host 가 {@code {slug}.{기본 도메인}} 이면 그 고객사.
 *       Host 는 {@link HttpServletRequest#getServerName()} 으로만 읽는다. {@code X-Forwarded-Host} 는 신뢰 프록시 설정
 *       ({@code server.forward-headers-strategy})일 때만 컨테이너가 이 값에 반영하므로, 설정이 없으면 믿지 않는다.
 *       기본 도메인 아래 주소인데 없는 slug 면 다른 방법으로 넘어가지 않고 미식별로 본다.</li>
 *   <li>로그인한 세션: 로그인 때 정한 고객사({@link AuthInterceptor#SESSION_TENANT_ID}).</li>
 *   <li>회사 코드: 로그인 화면에서 확인한 회사 코드의 고객사({@link #SESSION_PRE_LOGIN_TENANT}, 세션에만 둔다).</li>
 * </ol>
 * 고객사는 요청 본문·쿼리로 받지 않는다.
 */
@Component
public class TenantIdentifier {

    /** 로그인 전 회사 코드로 확인한 고객사 ID(세션 속성). 로그인하면 세션을 새로 만들며 {@code SESSION_TENANT_ID} 로 바뀐다. */
    public static final String SESSION_PRE_LOGIN_TENANT = "glassehr.saas.preLoginTenantId";

    /** 어떻게 식별했는가. 화면은 HOST 면 회사 코드 입력 칸을 보여 주지 않는다. */
    public enum Source {
        HOST, SESSION, CODE
    }

    public record Identified(String tenantId, Source source) {
    }

    private final TenantRepository tenants;
    /** 소문자, 앞뒤 점 없음. 비어 있으면 서브도메인 식별을 쓰지 않는다. */
    private final String baseDomain;

    public TenantIdentifier(TenantRepository tenants, @Value("${glassehr.saas.base-domain:}") String baseDomain) {
        this.tenants = tenants;
        String d = baseDomain == null ? "" : baseDomain.strip().toLowerCase(Locale.ROOT);
        while (d.startsWith(".")) {
            d = d.substring(1);
        }
        while (d.endsWith(".")) {
            d = d.substring(0, d.length() - 1);
        }
        this.baseDomain = d;
    }

    /** 회사 코드(slug) 형식: 영문 소문자·숫자·하이픈 3~30자(V051 ck_tenant_slug). */
    public static boolean isValidSlug(String slug) {
        return slug != null && slug.length() >= 3 && slug.length() <= 30 && slug.matches("[a-z0-9-]+");
    }

    /** 입력한 회사 코드를 slug 로(앞뒤 공백 제거·소문자). */
    public static String normalizeCode(String code) {
        return code == null ? "" : code.strip().toLowerCase(Locale.ROOT);
    }

    /** 이 요청의 고객사. 정하지 못하면 empty. */
    public Optional<Identified> identify(HttpServletRequest req) {
        HostMatch host = fromHost(req.getServerName());
        if (host.underBaseDomain()) {
            return host.tenantId().map(t -> new Identified(t, Source.HOST));
        }
        HttpSession session = req.getSession(false);
        if (session != null) {
            if (session.getAttribute(AuthInterceptor.SESSION_LOGIN_ID) instanceof String
                    && session.getAttribute(AuthInterceptor.SESSION_TENANT_ID) instanceof String t) {
                return Optional.of(new Identified(t, Source.SESSION));
            }
            if (session.getAttribute(SESSION_PRE_LOGIN_TENANT) instanceof String t) {
                return Optional.of(new Identified(t, Source.CODE));
            }
        }
        return Optional.empty();
    }

    /** 이 요청의 고객사 ID. 정하지 못하면 null. */
    public String tenantIdOf(HttpServletRequest req) {
        return identify(req).map(Identified::tenantId).orElse(null);
    }

    /** 요청이 기본 도메인 아래 주소인가. 그렇다면 회사 코드 입력으로 바꿀 수 없다. */
    public boolean hostDecides(HttpServletRequest req) {
        return fromHost(req.getServerName()).underBaseDomain();
    }

    private record HostMatch(boolean underBaseDomain, Optional<String> tenantId) {
    }

    private HostMatch fromHost(String serverName) {
        if (baseDomain.isEmpty() || serverName == null) {
            return new HostMatch(false, Optional.empty());
        }
        String host = serverName.strip().toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) {
            host = host.substring(0, host.length() - 1);
        }
        String suffix = "." + baseDomain;
        if (!host.endsWith(suffix)) {
            return new HostMatch(false, Optional.empty());
        }
        String slug = host.substring(0, host.length() - suffix.length());
        // 한 단계 서브도메인만 고객사로 본다(a.b.기본도메인 은 미식별).
        if (!isValidSlug(slug)) {
            return new HostMatch(true, Optional.empty());
        }
        return new HostMatch(true, tenants.findBySlug(slug).map(Tenant::getTenantId));
    }
}
