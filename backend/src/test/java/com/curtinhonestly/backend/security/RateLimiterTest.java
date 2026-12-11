package com.curtinhonestly.backend.security;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimiterTest {

    /** A clock the test moves by hand. */
    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-12-11T00:00:00Z");

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Test
    void blocksAfterTheLimitAndRecoversOnceTheWindowPasses() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(clock);

        assertThat(limiter.tryAcquire("ip:/x", 2, Duration.ofMinutes(1))).isTrue();
        assertThat(limiter.tryAcquire("ip:/x", 2, Duration.ofMinutes(1))).isTrue();
        assertThat(limiter.tryAcquire("ip:/x", 2, Duration.ofMinutes(1))).isFalse();

        clock.advance(Duration.ofSeconds(61));
        assertThat(limiter.tryAcquire("ip:/x", 2, Duration.ofMinutes(1))).isTrue();
    }

    @Test
    void keysWhoseWindowHasPassedAreSweptOut() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(clock);

        for (int i = 0; i < 1_000; i++) {
            limiter.tryAcquire("ip-" + i + ":/x", 5, Duration.ofMinutes(1));
        }
        assertThat(limiter.trackedKeys()).isEqualTo(1_000);

        // Past both the per-key window and the sweep interval, the next call sweeps.
        clock.advance(RateLimiter.SWEEP_INTERVAL.plusSeconds(61));
        limiter.tryAcquire("fresh:/x", 5, Duration.ofMinutes(1));

        assertThat(limiter.trackedKeys()).isEqualTo(1);
    }

    @Test
    void keysStillInsideTheirWindowSurviveTheSweep() {
        MutableClock clock = new MutableClock();
        RateLimiter limiter = new RateLimiter(clock);

        limiter.tryAcquire("long:/x", 1, Duration.ofMinutes(10));
        clock.advance(RateLimiter.SWEEP_INTERVAL.plusSeconds(1));
        limiter.tryAcquire("other:/x", 1, Duration.ofMinutes(10));

        // Still blocked: the sweep must not have forgotten the earlier hit.
        assertThat(limiter.tryAcquire("long:/x", 1, Duration.ofMinutes(10))).isFalse();
    }
}
