package com.staynest.api.service.impl;

import com.staynest.api.service.RateLimitService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory rate limiter — <b>dev profile only</b>.
 *
 * <p>Used where Redis is not available (local development). This is a
 * per-JVM counter, so it is NOT safe for a multi-instance deployment; the
 * Redis-backed implementation is used everywhere else.
 */
@Service
@Profile("dev")
@Slf4j
public class InMemoryRateLimitService implements RateLimitService {

    private final ConcurrentHashMap<String, Window> counters = new ConcurrentHashMap<>();

    private record Window(AtomicInteger count, long expiresAtMillis) {}

    @Override
    public boolean tryAcquire(String key, int maxAttempts, long windowSeconds) {
        long now = System.currentTimeMillis();
        Window window = counters.compute(key, (k, existing) -> {
            if (existing == null || existing.expiresAtMillis() <= now) {
                return new Window(new AtomicInteger(1), now + windowSeconds * 1000);
            }
            existing.count().incrementAndGet();
            return existing;
        });
        return window.count().get() <= maxAttempts;
    }

    @Override
    public long retryAfterSeconds(String key) {
        Window window = counters.get(key);
        if (window == null) {
            return 0;
        }
        long remaining = window.expiresAtMillis() - System.currentTimeMillis();
        return remaining <= 0 ? 0 : (remaining / 1000) + 1;
    }

    @Override
    public void reset(String key) {
        counters.remove(key);
    }

    @Override public String loginKey(String id)               { return "rl:login:" + id; }
    @Override public String registerKey(String id)            { return "rl:register:" + id; }
    @Override public String forgotPasswordKey(String id)      { return "rl:forgot:" + id; }
    @Override public String resetPasswordKey(String id)       { return "rl:reset:" + id; }
    @Override public String verifyOtpKey(String id)           { return "rl:verify-otp:" + id; }
    @Override public String resendOtpKey(String id)           { return "rl:resend-otp:" + id; }
    @Override public String refreshKey(String id)              { return "rl:refresh:" + id; }
    @Override public String chatKey(String id)                 { return "rl:ai-chat:" + id; }

    /**
     * Documented default budgets. Redis implementation reads the same values
     * from configuration so the two paths cannot silently diverge.
     */
    public static final Duration WINDOW = Duration.ofMinutes(15);
}
