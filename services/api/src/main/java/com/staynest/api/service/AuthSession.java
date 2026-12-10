package com.staynest.api.service;

import com.staynest.api.dto.response.AuthResponse;

/**
 * An issued authentication session: the JSON-safe response plus the raw refresh
 * token, which is delivered ONLY as an HttpOnly cookie.
 *
 * <h2>Why the raw token is not a field on {@link AuthResponse}</h2>
 * {@code AuthResponse} is serialized straight into the HTTP body. Keeping the
 * refresh token on that type meant a single {@code @JsonProperty} or a DTO
 * refactor could put a long-lived credential into JSON, where any XSS can read
 * it — the exact hole the HttpOnly cookie was introduced to close. Holding the
 * two apart in different types makes the leak structurally impossible: the type
 * that reaches Jackson has no refresh-token field to serialize.
 *
 * @param response         body-safe DTO (access token, expiry, user)
 * @param rawRefreshToken  one-time raw token; write it to the cookie, never
 *                         into a body, a log line or an exception message
 */
public record AuthSession(AuthResponse response, String rawRefreshToken) {
}