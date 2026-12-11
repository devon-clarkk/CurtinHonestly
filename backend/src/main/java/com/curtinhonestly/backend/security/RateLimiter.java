package com.curtinhonestly.backend.security;

import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

// Generic in-memory sliding-window rate limiter, keyed by any caller-supplied
// string (e.g. "ip:path"). Not shared across instances - fine for a single
// backend replica; would need a shared store (Redis etc.) behind a load balancer.
//
// Keys whose window has fully elapsed are swept out periodically, so the map
// only holds callers seen within their window. Without the sweep every IP that
// ever hit a limited route stayed in memory forever, which an attacker rotating
// IPv6 addresses could grow without bound.
@Component
public class RateLimiter {

    // Sweep at most this often; the sweep is O(keys), so running it on every
    // call would make each request pay for the whole map.
    static final Duration SWEEP_INTERVAL = Duration.ofMinutes(1);

    private static final class Bucket {
        final Deque<Instant> timestamps = new ArrayDeque<>();
        Duration window = Duration.ZERO;
    }

    private final ConcurrentHashMap<String, Bucket> requestLog = new ConcurrentHashMap<>();
    private final AtomicLong nextSweepAtMillis = new AtomicLong();
    private final Clock clock;

    public RateLimiter() {
        this(Clock.systemUTC());
    }

    RateLimiter(Clock clock) {
        this.clock = clock;
        this.nextSweepAtMillis.set(clock.millis() + SWEEP_INTERVAL.toMillis());
    }

    public boolean tryAcquire(String key, int maxRequests, Duration window) {
        Instant now = clock.instant();
        sweepIfDue(now);
        Instant windowStart = now.minus(window);

        while (true) {
            Bucket bucket = requestLog.computeIfAbsent(key, k -> new Bucket());
            synchronized (bucket) {
                // The sweeper may have removed this bucket between computeIfAbsent and
                // the lock; recording into an orphan would lose the hit, so retry.
                if (requestLog.get(key) != bucket) {
                    continue;
                }
                if (window.compareTo(bucket.window) > 0) {
                    bucket.window = window;
                }
                Deque<Instant> timestamps = bucket.timestamps;
                while (!timestamps.isEmpty() && timestamps.peekFirst().isBefore(windowStart)) {
                    timestamps.pollFirst();
                }
                if (timestamps.size() >= maxRequests) {
                    return false;
                }
                timestamps.addLast(now);
                return true;
            }
        }
    }

    private void sweepIfDue(Instant now) {
        long due = nextSweepAtMillis.get();
        if (now.toEpochMilli() < due
                || !nextSweepAtMillis.compareAndSet(due, now.toEpochMilli() + SWEEP_INTERVAL.toMillis())) {
            return;
        }
        requestLog.forEach((key, bucket) -> {
            synchronized (bucket) {
                Instant newest = bucket.timestamps.peekLast();
                if (newest == null || newest.isBefore(now.minus(bucket.window))) {
                    requestLog.remove(key, bucket);
                }
            }
        });
    }

    // Visible for tests.
    int trackedKeys() {
        return requestLog.size();
    }
}
