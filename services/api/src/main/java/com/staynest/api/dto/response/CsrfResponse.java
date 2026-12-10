package com.staynest.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

/**
 * The double-submit CSRF token issued by {@code GET /api/v1/auth/csrf}.
 *
 * <p>Deliberately returned to the client. The CSRF token is not a credential:
 * it authorises nothing on its own, and the double-submit pattern requires the
 * browser to be able to read it in order to echo it in {@code X-XSRF-TOKEN}.
 * The value that actually authenticates the session — the refresh token —
 * remains HttpOnly and is never part of this response.
 */
@Getter
@Builder
@AllArgsConstructor
@Schema(description = "CSRF token for double-submit protection on /auth/refresh and /auth/logout")
public class CsrfResponse {

    @Schema(description = "Token value. Echo it in the header named by headerName.")
    private String token;

    @Schema(description = "Header the token must be sent in", example = "X-XSRF-TOKEN")
    private String headerName;
}