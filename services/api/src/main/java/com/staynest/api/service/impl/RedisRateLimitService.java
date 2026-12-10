package com.staynest.api.service.impl;

import com.staynest.api.service.RateLimitService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Redis-backed rate limiter for the non-dev profiles.
 *
 * <p>Counters live in Redis so the limit is enforced across every application
 * instance — an in-process counter would silently multiply the effective limit
 * by the number of replicas and would reset on every deploy.
 *
 * <p>If Redis is unreachable the limiter <b>fails open</b> (allows the request)
 * rather than locking every user out of authentication. Redis health is
 * already governed by the actuator health endpoint; silently blocking logins
 * because a cache is down would be a worse outage than the risk it mitigates.
 */
@Service
@Primary
@Profile("!dev")
@Slf4j
public class RedisRateLimitService implements RateLimitService {

    private final StringRedisTemplate redis;
    private final ConcurrentHashMap<String, Window> fallback = new ConcurrentHashMap<>();

    private record Window(AtomicInteger count, long expiresAtMillis) {}

    public RedisRateLimitService(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean tryAcquire(String key, int maxAttempts, long windowSeconds) {
        try {
            Long count = redis.opsForValue().increment(key);
            if (count != null && count == 1L) {
                // First hit in this window — start the expiry clock.
                redis.expire(key, Duration.ofSeconds(windowSeconds));
            }
            return count == null || count <= maxAttempts;
        } catch (Exception e) {
            // Fail open; see class javadoc.
            log.warn("Redis unavailable for rate limiting ({}={}), allowing request", e.getMessage(), key);
            return true;
        }
    }

    @Override
    public long retryAfterSeconds(String key) {
        try {
            Long ttl = redis.getExpire(key);
            return ttl == null || ttl < 0 ? 0 : ttl;
        } catch (Exception e) {
            return 0;
        }
    }

    @Override
    public void reset(String key) {
        try {
            redis.delete(key);
        } catch (Exception e) {
            log.debug("Could not reset rate limit counter {}: {}", key, e.getMessage());
        }
    }

    @Override public String loginKey(String id)          { return "rl:login:" + id; }
    @Override public String registerKey(String id)       { return "rl:register:" + id; }
    @Override public String forgotPasswordKey(String id) { return "rl:forgot:" + id; }
    @Override public String resetPasswordKey(String id)  { return "rl:reset:" + id; }
    @Override public String verifyOtpKey(String id)      { return "rl:verify-otp:" + id; }
    @Override public String resendOtpKey(String id)      { return "rl:resend-otp:" + id; }
    @Override public String refreshKey(String id)         { return "rl:refresh:" + id; }
    @Override public String chatKey(String id)            { return "rl:ai-chat:" + id; }
}
