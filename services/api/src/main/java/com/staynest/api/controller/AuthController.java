package com.staynest.api.controller;

import com.staynest.api.dto.request.*;
import com.staynest.api.dto.request.VerifyOtpRequest;
import com.staynest.api.dto.response.AuthResponse;
import com.staynest.api.dto.response.CsrfResponse;
import com.staynest.api.exception.AuthenticationException;
import com.staynest.api.security.RefreshTokenCookieService;
import com.staynest.api.service.AuthService;
import com.staynest.api.service.AuthSession;
import com.staynest.api.util.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Auth", description = "Authentication — register, login, token refresh, email verification, password reset")
public class AuthController {

    private final AuthService authService;
    private final RefreshTokenCookieService refreshTokenCookieService;

    @PostMapping("/register")
    @Operation(summary = "Register a new user account. The refresh token is set as an "
            + "HttpOnly cookie only; it is never included in the response body.")
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "201", description = "Registration successful. Verification email sent."),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Validation errors"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Email already registered")
    })
    public ResponseEntity<ApiResponse<AuthResponse>> register(
            @Valid @RequestBody RegisterRequest request,
            HttpServletRequest servletRequest,
            HttpServletResponse servletResponse) {
        AuthSession session = authService.register(request);
        // Delivered exactly like login: the cookie is the ONLY channel. The
        // account is not usable until the email is verified, but the session is
        // still issued, so it must be carried by the same HttpOnly cookie rather
        // than being written into the registration body.
        refreshTokenCookieService.write(servletResponse, session.rawRefreshToken());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(session.response(),
                        "Registration successful. Please verify your email.",
                        servletRequest.getRequestURI()));
    }

    @PostMapping("/resend-otp")
    @Operation(summary = "Resend OTP verification code to email")
    public ResponseEntity<ApiResponse<Void>> resendOtp(
            @RequestParam String email,
            HttpServletRequest request) {
        authService.resendOtp(email);
        return ResponseEntity.ok(ApiResponse.success("A new verification code has been sent to your email.", request.getRequestURI()));
    }

    @PostMapping("/verify-otp")
    @Operation(summary = "Verify email using 6-digit OTP sent to customer inbox")
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "OTP verified. Account activated."),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Invalid or expired OTP")
    })
    public ResponseEntity<ApiResponse<Void>> verifyOtp(
            @Valid @RequestBody VerifyOtpRequest otpRequest,
            HttpServletRequest request) {
        authService.verifyOtp(otpRequest);
        return ResponseEntity.ok(ApiResponse.success("Email verified successfully. You can now log in.", request.getRequestURI()));
    }

    @GetMapping("/verify-email")
    @Operation(summary = "Verify email address using token from email link")
    public ResponseEntity<ApiResponse<Void>> verifyEmail(
            @RequestParam String token,
            HttpServletRequest request) {
        authService.verifyEmail(token);
        return ResponseEntity.ok(ApiResponse.success("Email verified successfully. You can now log in.", request.getRequestURI()));
    }

    /**
     * Issues the double-submit CSRF token.
     *
     * <h2>Why this endpoint is required</h2>
     * Spring Security 6 defers loading the CSRF token until something actually
     * reads it ({@code DeferredCsrfToken}). With protection scoped to
     * refresh/logout only, no other request resolves the token, so a cold page
     * load would reach {@code POST /auth/refresh} with no {@code XSRF-TOKEN}
     * cookie at all and be rejected. The SPA calls this once on startup to
     * materialise the cookie before it needs it.
     *
     * <p>This is a new endpoint only because the existing configuration
     * genuinely needs it — an existing public endpoint cannot be relied on
     * (the user may already hold a cookie and the SPA must not depend on
     * login having happened). The token is not a credential: it authorises
     * nothing by itself and is readable by JavaScript by design, so returning
     * it exposes nothing.
     */
    @GetMapping("/csrf")
    @Operation(summary = "Issue the CSRF token cookie (double-submit token for refresh/logout)")
    public ResponseEntity<ApiResponse<CsrfResponse>> csrf(
            CsrfToken csrfToken,
            HttpServletRequest request) {
        return ResponseEntity.ok(ApiResponse.success(
                CsrfResponse.builder()
                        .token(csrfToken.getToken())
                        .headerName(csrfToken.getHeaderName())
                        .build(),
                "CSRF token issued", request.getRequestURI()));
    }

    @PostMapping("/login")
    @Operation(summary = "Login with email and password. The refresh token is returned "
            + "only as an HttpOnly cookie, never in the response body.")
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Login successful"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Invalid credentials or account locked"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "429", description = "Too many attempts")
    })
    public ResponseEntity<ApiResponse<AuthResponse>> login(
            @Valid @RequestBody LoginRequest loginRequest,
            HttpServletRequest request,
            HttpServletResponse response) {
        AuthSession session = authService.login(loginRequest);
        // The raw refresh token leaves the server ONLY through this HttpOnly
        // cookie. AuthResponse has no refresh-token field, so the JSON body
        // cannot leak it even if the DTO changes later.
        refreshTokenCookieService.write(response, session.rawRefreshToken());
        return ResponseEntity.ok(ApiResponse.success(
                session.response(), "Login successful", request.getRequestURI()));
    }

    @PostMapping("/refresh")
    @Operation(summary = "Rotate the refresh token (from the HttpOnly cookie) and issue a new access token")
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Token refreshed; the rotated token is set as a new HttpOnly cookie"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Missing CSRF token"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "401", description = "Invalid, expired or replayed refresh token"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Missing or invalid CSRF token")
    })
    public ResponseEntity<ApiResponse<AuthResponse>> refresh(
            HttpServletRequest request,
            HttpServletResponse response) {
        // Cookie ONLY. The old JSON-body fallback is gone: accepting the token
        // in a body would hand the credential back to JavaScript, which is the
        // exact thing the HttpOnly cookie removes.
        String presented = refreshTokenCookieService.read(request);
        if (presented == null) {
            throw new AuthenticationException("No refresh session was presented");
        }

        AuthSession session = authService.refreshToken(presented);
        // Rotate the cookie so the browser holds only the newest session.
        refreshTokenCookieService.write(response, session.rawRefreshToken());
        return ResponseEntity.ok(ApiResponse.success(
                session.response(), "Token refreshed successfully", request.getRequestURI()));
    }

    @PostMapping("/logout")
    @Operation(summary = "Revoke the refresh session and clear the cookie (logout)")
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Logged out; refresh cookie expired"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "403", description = "Missing or invalid CSRF token")
    })
    public ResponseEntity<ApiResponse<Void>> logout(
            HttpServletRequest request,
            HttpServletResponse response) {
        // Idempotent: a missing, unknown or already-revoked session still ends
        // in the desired state, so this returns 200. The cookie is always
        // cleared, and the response body carries no token.
        authService.logout(refreshTokenCookieService.read(request));
        refreshTokenCookieService.clear(response);
        return ResponseEntity.ok(ApiResponse.success("Logged out successfully", request.getRequestURI()));
    }

    @PostMapping("/forgot-password")
    @Operation(summary = "Request a password reset email")
    public ResponseEntity<ApiResponse<Void>> forgotPassword(
            @Valid @RequestBody ForgotPasswordRequest forgotRequest,
            HttpServletRequest request) {
        authService.forgotPassword(forgotRequest);
        return ResponseEntity.ok(ApiResponse.success(
                "If an account exists with this email, a reset link has been sent.",
                request.getRequestURI()));
    }

    @PostMapping("/reset-password")
    @Operation(summary = "Reset password using token from email")
    public ResponseEntity<ApiResponse<Void>> resetPassword(
            @Valid @RequestBody ResetPasswordRequest resetRequest,
            HttpServletRequest request) {
        authService.resetPassword(resetRequest);
        return ResponseEntity.ok(ApiResponse.success("Password reset successful. Please log in with your new password.", request.getRequestURI()));
    }
}
