package com.glassehr.openapi;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * API 키별 분당 호출 한도(#203). 1분 고정 창(분이 바뀌면 다시 센다). 한도는 키마다 발급 때 정한다(tenant_api_key.rate_limit_per_min).
 * 서버 한 대 기준 메모리에 둔다(TenantCodeThrottle 과 같은 방식).
 */
@Component
public class ApiKeyRateLimiter {

    private static final int CLEANUP_THRESHOLD = 10_000;

    private record Window(long minute, int count) {
    }

    private final Map<Long, Window> byKey = new ConcurrentHashMap<>();
    private final Clock clock;

    @Autowired
    public ApiKeyRateLimiter() {
        this(Clock.systemUTC());
    }

    ApiKeyRateLimiter(Clock clock) {
        this.clock = clock;
    }

    /** 호출 한 번을 센다. 이번 분에 한도를 넘으면 false(세지 않는다). */
    public boolean tryAcquire(long keyId, int limitPerMin) {
        long minute = Instant.now(clock).getEpochSecond() / 60;
        if (byKey.size() > CLEANUP_THRESHOLD) {
            byKey.values().removeIf(w -> w.minute() != minute);
        }
        AtomicBoolean ok = new AtomicBoolean(true);
        byKey.compute(keyId, (k, w) -> {
            if (w == null || w.minute() != minute) {
                return new Window(minute, 1);
            }
            if (w.count() >= limitPerMin) {
                ok.set(false);
                return w;
            }
            return new Window(minute, w.count() + 1);
        });
        return ok.get();
    }
}
