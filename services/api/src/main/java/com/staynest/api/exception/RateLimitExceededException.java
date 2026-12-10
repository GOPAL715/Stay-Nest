package com.staynest.api.exception;

import org.springframework.http.HttpStatus;

/**
 * Raised when an authentication endpoint exceeds its attempt budget.
 *
 * <p>Maps to 429 so callers can distinguish "slow down" from "wrong
 * credentials" (401). The message is deliberately generic and never reveals
 * whether an account exists.
 */
public class RateLimitExceededException extends ApplicationException {

    private final long retryAfterSeconds;

    public RateLimitExceededException(String message, long retryAfterSeconds) {
        super(message, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMIT_EXCEEDED");
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
