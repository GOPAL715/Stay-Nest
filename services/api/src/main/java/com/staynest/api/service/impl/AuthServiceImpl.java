package com.staynest.api.service.impl;

import com.staynest.api.dto.request.*;
import com.staynest.api.dto.response.AuthResponse;
import com.staynest.api.dto.response.UserResponse;
import com.staynest.api.entity.RefreshToken;
import com.staynest.api.entity.User;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.exception.AuthenticationException;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.exception.RateLimitExceededException;
import com.staynest.api.exception.ResourceNotFoundException;
import com.staynest.api.factory.UserFactory;
import com.staynest.api.mapper.UserMapper;
import com.staynest.api.repository.RefreshTokenRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.security.JwtService;
import com.staynest.api.security.RefreshTokenHasher;
import com.staynest.api.security.RefreshTokenReuseDetector;
import com.staynest.api.service.AuthService;
import com.staynest.api.service.AuthSession;
import com.staynest.api.service.EmailService;
import com.staynest.api.service.LoginAttemptService;
import com.staynest.api.service.RateLimitService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final UserFactory userFactory;
    private final JwtService jwtService;
    private final RefreshTokenHasher refreshTokenHasher;
    private final RefreshTokenReuseDetector reuseDetector;
    private final UserMapper userMapper;
    private final EmailService emailService;
    private final LoginAttemptService loginAttemptService;
    private final RateLimitService rateLimitService;
    private final PasswordEncoder passwordEncoder;

    @Value("${jwt.refresh-token-expiry-ms:604800000}")
    private long refreshTokenExpiryMs;

    @Value("${app.auth.email-verification-required:true}")
    private boolean emailVerificationRequired;

    /** Per-endpoint attempt budgets and window, shared by the OTP/reset flows. */
    @Value("${app.auth.rate-limit.window-seconds:900}")
    private long rateLimitWindowSeconds;

    @Value("${app.auth.rate-limit.login-attempts:5}")
    private int loginMaxAttempts;

    @Value("${app.auth.rate-limit.register-attempts:5}")
    private int registerMaxAttempts;

    @Value("${app.auth.rate-limit.forgot-password-attempts:5}")
    private int forgotPasswordMaxAttempts;

    @Value("${app.auth.rate-limit.reset-password-attempts:5}")
    private int resetPasswordMaxAttempts;

    @Value("${app.auth.rate-limit.verify-otp-attempts:8}")
    private int verifyOtpMaxAttempts;

    @Value("${app.auth.rate-limit.resend-otp-attempts:3}")
    private int resendOtpMaxAttempts;

    @Value("${app.auth.rate-limit.refresh-attempts:30}")
    private int refreshMaxAttempts;

    @Transactional
    @Override
    public AuthSession register(RegisterRequest request) {
        String email = request.getEmail().toLowerCase().trim();
        // IP is deliberately not part of the key: this bounds account creation
        // per address. A separate per-IP limit is applied at the controller.
        enforceRateLimit(rateLimitService.registerKey(email), registerMaxAttempts,
                "Too many registration attempts. Please try again later.");

        log.debug("Register attempt for email: {}", email);
        if (userRepository.existsByEmail(request.getEmail().toLowerCase().trim())) {
            throw new BusinessRuleException("An account with this email already exists");
        }

        String encodedPassword = passwordEncoder.encode(request.getPassword());

        // Generate a 6-digit OTP and store it in the verificationToken field
        String otp = generateOtp();
        log.debug("OTP generated for: {}", request.getEmail());
        User user = userFactory.createNewUser(request, encodedPassword, otp);
        userRepository.save(user);
        log.debug("User saved to DB: id={}", user.getId());

        if (emailVerificationRequired) {
            log.debug("Sending OTP email to: {}", user.getEmail());
            emailService.sendOtpEmail(user.getEmail(), otp);
        } else {
            log.info("Email verification disabled (dev mode) — account auto-activated for: {}", user.getEmail());
        }
        log.info("New user registered: {} ({})", user.getEmail(), user.getId());

        String accessToken = jwtService.generateAccessToken(user);
        IssuedSession refreshToken = createAndSaveRefreshToken(user);

        return buildAuthResponse(accessToken, refreshToken, user);
    }

    @Transactional
    @Override
    public void verifyOtp(VerifyOtpRequest request) {
        String email = request.getEmail().toLowerCase().trim();
        // Brute-forcing a 6-digit OTP is the concern here, so the budget is per
        // account rather than per IP.
        enforceRateLimit(rateLimitService.verifyOtpKey(email), verifyOtpMaxAttempts,
                "Too many verification attempts. Please request a new code and try again later.");

        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new AuthenticationException("Invalid email or OTP"));

        if (user.getVerificationToken() == null || !user.getVerificationToken().equals(request.getOtp())) {
            throw new AuthenticationException("Invalid OTP. Please check your email and try again.");
        }

        if (user.getVerificationTokenExpiry() == null || user.getVerificationTokenExpiry().isBefore(Instant.now())) {
            throw new AuthenticationException("OTP has expired. Please register again to receive a new code.");
        }

        user.markEmailVerified();
        user.updateStatus(UserStatus.ACTIVE);
        userRepository.save(user);
        log.info("Email verified via OTP for user: {}", user.getEmail());
    }

    @Transactional
    @Override
    public void verifyEmail(String token) {
        User user = userRepository.findByVerificationToken(token)
                .orElseThrow(() -> new AuthenticationException("Invalid or expired verification token"));

        if (user.getVerificationTokenExpiry() == null || user.getVerificationTokenExpiry().isBefore(Instant.now())) {
            throw new AuthenticationException("Verification token has expired. Please register again.");
        }

        user.markEmailVerified();
        user.updateStatus(UserStatus.ACTIVE);
        userRepository.save(user);
        log.info("Email verified for user: {}", user.getEmail());
    }

    @Transactional
    @Override
    public AuthSession login(LoginRequest request) {
        String email = request.getEmail().toLowerCase().trim();

        // Two independent limits: a per-account one (credential stuffing
        // against a known address) and the existing per-account lockout below.
        enforceRateLimit(rateLimitService.loginKey(email), loginMaxAttempts,
                "Too many login attempts. Please try again later.");

        if (loginAttemptService.isLocked(email)) {
            throw new AuthenticationException("Account is temporarily locked due to too many failed login attempts. Please try again later.");
        }

        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> {
                    loginAttemptService.recordFailure(email);
                    return new AuthenticationException("Invalid email or password");
                });

        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            loginAttemptService.recordFailure(email);
            throw new AuthenticationException("Invalid email or password");
        }

        if (user.getStatus() == UserStatus.UNVERIFIED) {
            throw new AuthenticationException("Please verify your email address before logging in");
        }

        if (user.getStatus() == UserStatus.INACTIVE || user.getStatus() == UserStatus.DELETED) {
            throw new AuthenticationException("Your account has been deactivated. Please contact support.");
        }

        loginAttemptService.reset(email);

        // Revoke existing refresh tokens
        refreshTokenRepository.deleteByUser(user);

        String accessToken = jwtService.generateAccessToken(user);
        IssuedSession refreshToken = createAndSaveRefreshToken(user);

        log.info("User logged in: {}", user.getEmail());
        return buildAuthResponse(accessToken, refreshToken, user);
    }

    @Transactional
    @Override
    public AuthSession refreshToken(String tokenValue) {
        // Keyed on a short fingerprint of the presented token, never the token
        // itself, so the Redis key cannot be used to recover a credential.
        enforceRateLimit(rateLimitService.refreshKey(refreshTokenHasher.hash(
                        tokenValue == null ? "" : tokenValue).substring(0, 16)),
                refreshMaxAttempts, "Too many token refresh attempts. Please log in again.");

        RefreshToken refreshToken = resolveRefreshToken(tokenValue);

        // Reuse detection. The AuthenticationException thrown below is a
        // RuntimeException, so it ROLLS BACK this transaction. The family
        // revocation must therefore be committed in its own transaction via
        // reuseDetector, or the revocation would be undone the instant we throw,
        // leaving the replayed token's family fully usable.
        if (refreshToken.isRevoked()) {
            UUID familyId = refreshToken.getFamilyId();
            UUID userId = refreshToken.getUser().getId();
            reuseDetector.revokeFamilyForReuse(familyId);
            log.warn("Refresh token reuse detected for user [{}] - revoked all sessions in family [{}]",
                    userId, familyId);
            throw new AuthenticationException(
                    "This session has been revoked for security reasons. Please log in again.");
        }

        if (refreshToken.isExpired()) {
            refreshToken.revoke();
            refreshTokenRepository.save(refreshToken);
            throw new AuthenticationException("Refresh token has expired. Please log in again.");
        }

        User user = refreshToken.getUser();

        // -- Rotate within the same family ------------------------------------
        // Keeping the family id stable is what makes the reuse check above
        // meaningful: the new token inherits the family of the one it replaces.
        String newAccessToken = jwtService.generateAccessToken(user);
        IssuedSession newRefreshToken = createAndSaveRefreshToken(user, refreshToken.getFamilyId());

        refreshToken.markReplacedBy(newRefreshToken.entity().getId());
        refreshToken.revoke();
        refreshTokenRepository.save(refreshToken);

        return buildAuthResponse(newAccessToken, newRefreshToken, user);
    }

    @Transactional
    @Override
    public void logout(String tokenValue) {
        if (tokenValue == null || tokenValue.isBlank()) {
            return; // nothing presented — already logged out
        }
        // Logout is idempotent: an unknown or already-removed session is not an
        // error. The client is asking to end a session, and the desired end
        // state (no active session) already holds.
        findRefreshToken(tokenValue).ifPresent(session -> {
            session.revoke();
            refreshTokenRepository.save(session);
        });
    }

    @Transactional
    @Override
    public void forgotPassword(ForgotPasswordRequest request) {
        String email = request.getEmail().toLowerCase().trim();
        enforceRateLimit(rateLimitService.forgotPasswordKey(email), forgotPasswordMaxAttempts,
                "Too many password reset requests. Please try again later.");

        // Always return success to avoid email enumeration
        userRepository.findByEmail(email).ifPresent(user -> {
            String resetToken = UUID.randomUUID().toString();
            user.setResetToken(resetToken, Instant.now().plusSeconds(3600)); // 1 hour
            userRepository.save(user);
            emailService.sendPasswordResetEmail(user.getEmail(), resetToken);
            log.info("Password reset requested for: {}", email);
        });
    }

    @Transactional
    @Override
    public void resetPassword(ResetPasswordRequest request) {
        enforceRateLimit(rateLimitService.resetPasswordKey("global"), resetPasswordMaxAttempts,
                "Too many password reset attempts. Please try again later.");

        User user = userRepository.findByResetToken(request.getToken())
                .orElseThrow(() -> new AuthenticationException("Invalid or expired reset token"));

        if (user.getResetTokenExpiry() == null || user.getResetTokenExpiry().isBefore(Instant.now())) {
            throw new AuthenticationException("Reset token has expired. Please request a new one.");
        }

        user.updatePassword(passwordEncoder.encode(request.getNewPassword()));
        user.clearResetToken();
        userRepository.save(user);

        // Revoke all refresh tokens for security
        refreshTokenRepository.deleteByUser(user);
        log.info("Password reset successful for: {}", user.getEmail());
    }

    @Transactional
    @Override
    public void resendOtp(String email) {
        String normalized = email.toLowerCase().trim();
        // Sending real mail is the cost being bounded here, so this budget is
        // deliberately tighter than the verify limit.
        enforceRateLimit(rateLimitService.resendOtpKey(normalized), resendOtpMaxAttempts,
                "Too many codes requested. Please try again later.");

        User user = userRepository.findByEmail(normalized)
                .orElseThrow(() -> new AuthenticationException("No account found with this email"));

        if (user.getStatus() == UserStatus.ACTIVE) {
            throw new BusinessRuleException("This account is already verified. Please log in.");
        }

        String newOtp = generateOtp();
        user.setVerificationToken(newOtp, Instant.now().plusSeconds(10 * 60));
        userRepository.save(user);
        emailService.sendOtpEmail(user.getEmail(), newOtp);
        log.info("OTP resent for user: {}", user.getEmail());
    }

    // --- Private helpers ---

    /**
     * Applies an attempt budget, raising 429 when exhausted.
     *
     * <p>The window is bounded rather than a permanent ban, so a user can never
     * be locked out indefinitely.
     */
    private void enforceRateLimit(String key, int maxAttempts, String message) {
        if (!rateLimitService.tryAcquire(key, maxAttempts, rateLimitWindowSeconds)) {
            throw new RateLimitExceededException(message, rateLimitService.retryAfterSeconds(key));
        }
    }

    /**
     * Looks up a presented refresh token without failing when it is absent.
     * Used by logout, which must stay idempotent.
     */
    private Optional<RefreshToken> findRefreshToken(String rawToken) {
        Optional<RefreshToken> byHash = refreshTokenRepository.findByTokenHash(
                refreshTokenHasher.hash(rawToken));
        return byHash.isPresent() ? byHash : refreshTokenRepository.findByToken(rawToken);
    }

    /**
     * Resolves a presented refresh token to its session record.
     *
     * <p>Looks up by keyed hash first. The legacy raw-token lookup is a
     * fallback for sessions issued before V015, whose backfilled hash is plain
     * SHA-256 rather than the runtime HMAC. No raw token is ever logged.
     */
    private RefreshToken resolveRefreshToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new AuthenticationException("Refresh token is required");
        }
        return findRefreshToken(rawToken)
                .orElseThrow(() -> new AuthenticationException("Invalid refresh token"));
    }

    private String generateOtp() {
        SecureRandom random = new SecureRandom();
        int otp = 100000 + random.nextInt(900000); // always 6 digits
        return String.valueOf(otp);
    }

    /** Starts a brand-new rotation family. */
    private IssuedSession createAndSaveRefreshToken(User user) {
        return createAndSaveRefreshToken(user, null);
    }

    /**
     * Issues a refresh session.
     *
     * <p>Only the {@code tokenHash} is persisted. The legacy {@code token}
     * column is left null for new sessions (made nullable in V015) so a
     * database dump never contains a usable credential.
     *
     * @param familyId existing family to join, or null to start a new family
     */
    private IssuedSession createAndSaveRefreshToken(User user, UUID familyId) {
        String rawToken = generateRefreshToken();
        UUID family = familyId != null ? familyId : UUID.randomUUID();

        RefreshToken saved = refreshTokenRepository.save(RefreshToken.builder()
                .user(user)
                .tokenHash(refreshTokenHasher.hash(rawToken))
                .familyId(family)
                .expiry(Instant.now().plusMillis(refreshTokenExpiryMs))
                .revoked(false)
                .build());

        // The raw value leaves the server only in the HTTP response/cookie.
        return new IssuedSession(saved, rawToken);
    }

    /**
     * 256 bits from {@link SecureRandom}, Base64url-encoded.
     *
     * <p>Replaces the previous {@code UUID.randomUUID()} value, which is
     * version-4 but drawn from the same predictable-PRNG class of RNG; 256 bits
     * of SecureRandom is the appropriate entropy for a bearer credential.
     */
    private String generateRefreshToken() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /**
     * A persisted session paired with its one-time raw token.
     *
     * <p>Kept as a local value object so the raw token never has to live on the
     * {@link RefreshToken} entity (which would risk it being flushed to the DB).
     */
    private record IssuedSession(RefreshToken entity, String rawToken) {}

    /**
     * Builds the issued session.
     *
     * <p>The raw refresh token is returned in a SEPARATE holder from the
     * serializable {@link AuthResponse} so it can never reach the JSON body. The
     * controller puts it in the HttpOnly cookie and drops it.
     */
    private AuthSession buildAuthResponse(String accessToken, IssuedSession session, User user) {
        UserResponse userResponse = userMapper.toUserResponse(user);
        AuthResponse response = AuthResponse.builder()
                .accessToken(accessToken)
                .tokenType("Bearer")
                .expiresIn(jwtService.getAccessTokenExpiryMs())
                .user(userResponse)
                .build();
        return new AuthSession(response, session.rawToken());
    }
}
