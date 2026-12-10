package com.staynest.api.service;

import com.staynest.api.service.impl.RedisRateLimitService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * RedisRateLimitService semantics under test: the window clock starts on
 * the first hit only, counts over the limit are rejected, and — by
 * deliberate design — every Redis failure fails OPEN so a cache outage
 * cannot lock everyone out of auth.
 */
@ExtendWith(MockitoExtension.class)
class RedisRateLimitServiceTest {

    @Mock private StringRedisTemplate redis;
    @Mock private ValueOperations<String, String> valueOperations;

    private RedisRateLimitService service;

    @BeforeEach
    void setUp() {
        // Lenient: retryAfter/reset paths never touch opsForValue().
        org.mockito.Mockito.lenient().when(redis.opsForValue()).thenReturn(valueOperations);
        service = new RedisRateLimitService(redis);
    }

    @Test
    void firstHitStartsWindowExpiry() {
        when(valueOperations.increment("k")).thenReturn(1L);

        assertThat(service.tryAcquire("k", 5, 900)).isTrue();

        verify(redis).expire("k", Duration.ofSeconds(900));
    }

    @Test
    void laterHitsDoNotRestartWindow() {
        when(valueOperations.increment("k")).thenReturn(2L);

        assertThat(service.tryAcquire("k", 5, 900)).isTrue();

        verify(redis, never()).expire(any(), any(Duration.class));
    }

    @Test
    void countAtLimitAllowedCountOverLimitRejected() {
        when(valueOperations.increment("k")).thenReturn(5L);
        assertThat(service.tryAcquire("k", 5, 900)).isTrue();

        when(valueOperations.increment("k")).thenReturn(6L);
        assertThat(service.tryAcquire("k", 5, 900)).isFalse();
    }

    @Test
    void nullCountFailsOpen() {
        when(valueOperations.increment("k")).thenReturn(null);

        assertThat(service.tryAcquire("k", 5, 900)).isTrue();
    }

    @Test
    void redisDownFailsOpen() {
        when(valueOperations.increment("k"))
                .thenThrow(new RedisConnectionFailureException("Connection refused"));

        assertThat(service.tryAcquire("k", 1, 900)).isTrue();
    }

    @Test
    void retryAfterReturnsTtl() {
        when(redis.getExpire("k")).thenReturn(421L);

        assertThat(service.retryAfterSeconds("k")).isEqualTo(421);
    }

    @Test
    void retryAfterMissingOrNegativeTtlIsZero() {
        when(redis.getExpire("missing")).thenReturn(null);
        when(redis.getExpire("expired")).thenReturn(-1L);

        assertThat(service.retryAfterSeconds("missing")).isZero();
        assertThat(service.retryAfterSeconds("expired")).isZero();
    }

    @Test
    void retryAfterRedisDownIsZero() {
        when(redis.getExpire("k")).thenThrow(new RedisConnectionFailureException("down"));

        assertThat(service.retryAfterSeconds("k")).isZero();
    }

    @Test
    void resetDeletesKey() {
        service.reset("k");

        verify(redis).delete("k");
    }

    @Test
    void resetSwallowsRedisErrors() {
        doThrow(new RedisConnectionFailureException("down")).when(redis).delete("k");

        // Must not throw — reset is called on auth success paths.
        service.reset("k");
    }

    @Test
    void keyBuildersPrefixByOperation() {
        assertThat(service.loginKey("a@b.com")).isEqualTo("rl:login:a@b.com");
        assertThat(service.chatKey("user-1")).isEqualTo("rl:ai-chat:user-1");
        assertThat(service.refreshKey("a@b.com")).isEqualTo("rl:refresh:a@b.com");
        assertThat(service.verifyOtpKey("a@b.com")).isEqualTo("rl:verify-otp:a@b.com");
        assertThat(service.resendOtpKey("a@b.com")).isEqualTo("rl:resend-otp:a@b.com");
        assertThat(service.forgotPasswordKey("a@b.com")).isEqualTo("rl:forgot:a@b.com");
        assertThat(service.resetPasswordKey("a@b.com")).isEqualTo("rl:reset:a@b.com");
        assertThat(service.registerKey("a@b.com")).isEqualTo("rl:register:a@b.com");
    }

    @Test
    void expireUsesGivenWindowSeconds() {
        when(valueOperations.increment(eq("k2"))).thenReturn(1L);

        service.tryAcquire("k2", 3, 42);

        verify(redis).expire("k2", Duration.ofSeconds(42));
    }
}
