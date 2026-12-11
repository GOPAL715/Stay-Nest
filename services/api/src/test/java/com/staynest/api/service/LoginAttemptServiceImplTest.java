package com.staynest.api.service;

import com.staynest.api.service.impl.LoginAttemptServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Direct tests for the lockout state machine in LoginAttemptServiceImpl
 * (AuthServiceImplTest exercises it only incidentally). Threshold and
 * lockout duration are set via reflection because the production fields
 * are @Value-injected.
 */
class LoginAttemptServiceImplTest {

    private LoginAttemptServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new LoginAttemptServiceImpl();
        ReflectionTestUtils.setField(service, "maxAttempts", 3);
        ReflectionTestUtils.setField(service, "lockoutDurationMinutes", 15);
    }

    @Test
    void locksAfterMaxAttemptsFailures() {
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");
        assertThat(service.isLocked("a@example.com")).isFalse();

        service.recordFailure("a@example.com");

        assertThat(service.isLocked("a@example.com")).isTrue();
    }

    @Test
    void emailsAreCaseInsensitive() {
        service.recordFailure("User@Example.com");
        service.recordFailure("user@example.com");
        service.recordFailure("USER@EXAMPLE.COM");

        assertThat(service.isLocked("uSeR@eXaMpLe.CoM")).isTrue();
    }

    @Test
    void unknownEmailIsNotLocked() {
        assertThat(service.isLocked("nobody@example.com")).isFalse();
    }

    @Test
    void resetUnlocksImmediately() {
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");
        assertThat(service.isLocked("a@example.com")).isTrue();

        service.reset("a@example.com");

        assertThat(service.isLocked("a@example.com")).isFalse();
        // Counter also cleared: one new failure must not re-lock.
        service.recordFailure("a@example.com");
        assertThat(service.isLocked("a@example.com")).isFalse();
    }

    @Test
    void attemptsAreTrackedPerEmail() {
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");

        assertThat(service.isLocked("a@example.com")).isTrue();
        assertThat(service.isLocked("b@example.com")).isFalse();
    }

    @Test
    void expiredLockoutIsClearedWhenNextFailureIsRecorded() throws Exception {
        // Lock the account with a zero-minute lockout (already expired),
        // then record a fresh failure: recordFailure must drop the stale
        // lock and start counting from zero rather than extending it.
        ReflectionTestUtils.setField(service, "lockoutDurationMinutes", 0);
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");
        Thread.sleep(5);

        ReflectionTestUtils.setField(service, "lockoutDurationMinutes", 15);
        service.recordFailure("a@example.com");

        // Count restarted at 1 (< maxAttempts=3): not locked. Without the
        // expiry reset the stale count would have re-locked immediately.
        assertThat(service.isLocked("a@example.com")).isFalse();
        service.recordFailure("a@example.com");
        assertThat(service.isLocked("a@example.com")).isFalse();
    }

    @Test
    void expiredLockoutClearsOnNextFailureAndUnlocks() throws Exception {
        // White-box: backdate an existing lock by reaching into the cache
        // via a zero-minute lockout (lockedUntil == now, i.e. already due).
        ReflectionTestUtils.setField(service, "lockoutDurationMinutes", 0);
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");
        service.recordFailure("a@example.com");
        Thread.sleep(5);

        // isLocked sees the expired lock, evicts it and reports unlocked.
        assertThat(service.isLocked("a@example.com")).isFalse();

        // And the next failure starts a fresh count (not an instant re-lock
        // from the old count) when the lockout window is back to normal.
        ReflectionTestUtils.setField(service, "lockoutDurationMinutes", 15);
        service.recordFailure("a@example.com");
        assertThat(service.isLocked("a@example.com")).isFalse();
    }
}
