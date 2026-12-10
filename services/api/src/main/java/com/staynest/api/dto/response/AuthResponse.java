package com.staynest.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

@Getter
@Builder
@AllArgsConstructor
@Schema(description = "Authentication response containing the access token and user details. "
        + "The refresh token is never included here — it is delivered only as an HttpOnly cookie.")
public class AuthResponse {

    @Schema(description = "JWT access token (short-lived)")
    private String accessToken;

    @Schema(description = "Token type", example = "Bearer")
    @Builder.Default
    private String tokenType = "Bearer";

    @Schema(description = "Access token expiry in milliseconds", example = "900000")
    private long expiresIn;

    @Schema(description = "Authenticated user details")
    private UserResponse user;
}
