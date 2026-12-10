package com.staynest.api.service;

/**
 * Fixed-window rate limiting for the authentication endpoints.
 *
 * <p>Protected operations need limiting that holds across every application
 * instance, so the production implementation is Redis-backed. An in-memory
 * fallback exists for the {@code dev} profile only, where Redis is not
 * required — it is deliberately not enabled in any shared deployment.
 *
 * <p>Counters are transient operational state. They are intentionally NOT
 * duplicated into PostgreSQL: durable, auditable session state lives there,
 * while these are short-lived security counters.
 */
public interface RateLimitService {

    /**
     * Registers an attempt against {@code key}.
     *
     * @return true when the attempt is allowed, false when the limit is hit
     */
    boolean tryAcquire(String key, int maxAttempts, long windowSeconds);

    /** Seconds the caller must wait before retrying, or 0 when not limited. */
    long retryAfterSeconds(String key);

    /** Clears the counter for a key (called on a successful login). */
    void reset(String key);

    // ── Canonical keys ────────────────────────────────────────────────────────
    // Grouped per action so one abusive flow cannot exhaust another's budget.

    String loginKey(String identifier);

    String registerKey(String identifier);

    String forgotPasswordKey(String identifier);

    String resetPasswordKey(String identifier);

    String verifyOtpKey(String identifier);

    String resendOtpKey(String identifier);

    String refreshKey(String identifier);

    String chatKey(String identifier);
}
