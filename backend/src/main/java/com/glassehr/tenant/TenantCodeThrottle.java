package com.glassehr.tenant;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 회사 코드 확인 IP별 실패 횟수 제한(#153). 한 IP 가 {@code glassehr.saas.code-check-max-failures} 번 틀리면
 * 첫 실패부터 {@code glassehr.saas.code-check-window} 동안 맞는 코드도 받지 않는다(코드 목록을 차례로 넣어 보는 것을 막는다).
 * 성공해도 횟수를 지우지 않는다(아는 코드를 섞어 넣어 제한을 풀 수 없게). 두 값은 법정 수치가 아니라 운영 설정이다.
 * 서버 한 대 기준 메모리에 둔다. IP 는 {@code HttpServletRequest#getRemoteAddr()} 이라 프록시 뒤에서는
 * {@code server.forward-headers-strategy} 를 켜야 실제 접속 IP 로 센다.
 */
@Component
public class TenantCodeThrottle {

    /** 기록을 정리할 IP 수 기준(메모리가 끝없이 늘지 않게). */
    private static final int CLEANUP_THRESHOLD = 10_000;

    private record Window(Instant start, int failures) {
    }

    private final Map<String, Window> byIp = new ConcurrentHashMap<>();
    private final int maxFailures;
    private final Duration window;
    private final Clock clock;

    @Autowired
    public TenantCodeThrottle(@Value("${glassehr.saas.code-check-max-failures:10}") int maxFailures,
            @Value("${glassehr.saas.code-check-window:10m}") Duration window) {
        this(maxFailures, window, Clock.systemUTC());
    }

    TenantCodeThrottle(int maxFailures, Duration window, Clock clock) {
        if (maxFailures < 1 || window.isNegative() || window.isZero()) {
            throw new IllegalArgumentException(
                    "glassehr.saas.code-check-max-failures 는 1 이상, code-check-window 는 0보다 커야 해요");
        }
        this.maxFailures = maxFailures;
        this.window = window;
        this.clock = clock;
    }

    /** 지금 이 IP 의 회사 코드 확인을 막는가. */
    public boolean blocked(String ip) {
        Window w = byIp.get(key(ip));
        return w != null && !expired(w, clock.instant()) && w.failures() >= maxFailures;
    }

    /** 실패 한 번을 센다. */
    public void recordFailure(String ip) {
        Instant now = clock.instant();
        if (byIp.size() > CLEANUP_THRESHOLD) {
            byIp.values().removeIf(w -> expired(w, now));
        }
        byIp.compute(key(ip), (k, w) -> w == null || expired(w, now) ? new Window(now, 1)
                : new Window(w.start(), w.failures() + 1));
    }

    private boolean expired(Window w, Instant now) {
        return !now.isBefore(w.start().plus(window));
    }

    private static String key(String ip) {
        return ip == null ? "" : ip;
    }
}
