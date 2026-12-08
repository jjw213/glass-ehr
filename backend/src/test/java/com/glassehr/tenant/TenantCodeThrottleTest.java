package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** 회사 코드 확인 IP별 실패 제한(#153): 3번 실패·10분 창. */
class TenantCodeThrottleTest {

    private static final Instant T0 = Instant.parse("2026-11-29T00:00:00Z");

    /** 시각을 바꿀 수 있는 시계. */
    private static final class MutableClock extends Clock {
        private Instant now = T0;

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Test
    void 정해진_횟수만큼_틀리면_창이_끝날_때까지_막는다() {
        MutableClock clock = new MutableClock();
        TenantCodeThrottle th = new TenantCodeThrottle(3, Duration.ofMinutes(10), clock);
        th.recordFailure("1.1.1.1");
        th.recordFailure("1.1.1.1");
        assertThat(th.blocked("1.1.1.1")).isFalse();
        th.recordFailure("1.1.1.1");
        assertThat(th.blocked("1.1.1.1")).isTrue();
        assertThat(th.blocked("2.2.2.2")).isFalse();

        clock.now = T0.plus(Duration.ofMinutes(10)).minusSeconds(1);
        assertThat(th.blocked("1.1.1.1")).isTrue();
        clock.now = T0.plus(Duration.ofMinutes(10));
        assertThat(th.blocked("1.1.1.1")).isFalse();
        // 창이 끝난 뒤 실패는 1번부터 다시 센다.
        th.recordFailure("1.1.1.1");
        assertThat(th.blocked("1.1.1.1")).isFalse();
    }

    @Test
    void 잘못된_설정은_시작할_때_거부한다() {
        assertThatThrownBy(() -> new TenantCodeThrottle(0, Duration.ofMinutes(1), Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TenantCodeThrottle(3, Duration.ZERO, Clock.systemUTC()))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
