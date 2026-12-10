package com.staynest.api.service;

import com.staynest.api.service.impl.InMemoryRateLimitService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * InMemoryRateLimitService had no tests (JaCoCo: 26/26 lines missed).
 * Window expiry is exercised with a sub-second window rather than sleeps
 * of real seconds to keep the suite fast and non-flaky.
 */
class InMemoryRateLimitServiceTest {

    private final InMemoryRateLimitService service = new InMemoryRateLimitService();

    @Test
    void allowsUpToMaxAttemptsThenBlocks() {
        assertThat(service.tryAcquire("k", 3, 60)).isTrue();
        assertThat(service.tryAcquire("k", 3, 60)).isTrue();
        assertThat(service.tryAcquire("k", 3, 60)).isTrue();
        assertThat(service.tryAcquire("k", 3, 60)).isFalse();
        assertThat(service.tryAcquire("k", 3, 60)).isFalse();
    }

    @Test
    void keysAreIndependent() {
        assertThat(service.tryAcquire("a", 1, 60)).isTrue();
        assertThat(service.tryAcquire("a", 1, 60)).isFalse();
        assertThat(service.tryAcquire("b", 1, 60)).isTrue();
    }

    @Test
    void expiredWindowStartsFresh() throws InterruptedException {
        assertThat(service.tryAcquire("k", 1, 0)).isTrue();
        // windowSeconds=0 => expiresAt == now, so the next call already sees
        // an expired window and resets the counter.
        assertThat(service.tryAcquire("k", 1, 0)).isTrue();
    }

    @Test
    void retryAfterSeconds_reportsRemainingWindow() {
        service.tryAcquire("k", 5, 60);

        long retryAfter = service.retryAfterSeconds("k");

        assertThat(retryAfter).isBetween(59L, 61L);
    }

    @Test
    void retryAfterSeconds_unknownKeyIsZero() {
        assertThat(service.retryAfterSeconds("never-seen")).isZero();
    }

    @Test
    void retryAfterSeconds_expiredWindowIsZero() throws InterruptedException {
        service.tryAcquire("k", 5, 0);
        Thread.sleep(5);

        assertThat(service.retryAfterSeconds("k")).isZero();
    }

    @Test
    void resetClearsCounter() {
        service.tryAcquire("k", 1, 60);
        assertThat(service.tryAcquire("k", 1, 60)).isFalse();

        service.reset("k");

        assertThat(service.tryAcquire("k", 1, 60)).isTrue();
        assertThat(service.retryAfterSeconds("k")).isBetween(59L, 61L);
    }

    @Test
    void keyBuildersPrefixByOperation() {
        assertThat(service.loginKey("a@b.com")).isEqualTo("rl:login:a@b.com");
        assertThat(service.registerKey("a@b.com")).isEqualTo("rl:register:a@b.com");
        assertThat(service.forgotPasswordKey("a@b.com")).isEqualTo("rl:forgot:a@b.com");
        assertThat(service.resetPasswordKey("a@b.com")).isEqualTo("rl:reset:a@b.com");
        assertThat(service.verifyOtpKey("a@b.com")).isEqualTo("rl:verify-otp:a@b.com");
        assertThat(service.resendOtpKey("a@b.com")).isEqualTo("rl:resend-otp:a@b.com");
        assertThat(service.refreshKey("a@b.com")).isEqualTo("rl:refresh:a@b.com");
        assertThat(service.chatKey("user-1")).isEqualTo("rl:ai-chat:user-1");
    }
}
