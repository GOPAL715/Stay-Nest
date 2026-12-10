package com.staynest.api.service;

import com.staynest.api.dto.request.*;
import com.staynest.api.dto.response.AuthResponse;
import com.staynest.api.dto.response.UserResponse;
import com.staynest.api.entity.RefreshToken;
import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.exception.AuthenticationException;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.exception.RateLimitExceededException;
import com.staynest.api.factory.UserFactory;
import com.staynest.api.mapper.UserMapper;
import com.staynest.api.repository.RefreshTokenRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.security.JwtService;
import com.staynest.api.security.RefreshTokenHasher;
import com.staynest.api.security.RefreshTokenReuseDetector;
import com.staynest.api.service.impl.AuthServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceImplTest {

    // --- Mocks ---

    @Mock
    private UserRepository userRepository;

    @Mock
    private RefreshTokenRepository refreshTokenRepository;

    @Mock
    private UserFactory userFactory;

    @Mock
    private JwtService jwtService;

    @Mock
    private UserMapper userMapper;

    @Mock
    private EmailService emailService;

    @Mock
    private LoginAttemptService loginAttemptService;

    /**
     * Phase 3: a real hasher so tests exercise the actual hashing path.
     *
     * <p>Not a Mockito @Spy: the class has no no-arg constructor, and @Spy on an
     * instance-initialised field interacts badly with strict stubs. It is passed
     */
    private final RefreshTokenHasher refreshTokenHasher =
            new RefreshTokenHasher("unit-test-secret-that-is-long-enough-for-hmac-sha256");

    @Mock
    private RateLimitService rateLimitService;

    /** Real collaborator: reuse detection must commit despite the rollback. */
    private final RefreshTokenReuseDetector reuseDetector =
            new RefreshTokenReuseDetector(refreshTokenRepository);

    @Mock
    private PasswordEncoder passwordEncoder;

    // --- Subject under test ---

    /**
     * Constructed explicitly rather than via {@code @InjectMocks}.
     *
     * <p>AuthServiceImpl gained two collaborators in Phase 3
     * ({@code RefreshTokenHasher}, {@code RateLimitService}) and now has ten
     * constructor parameters, which is at the limit where Mockito's implicit
     * constructor selection becomes unreliable. Explicit construction makes the
     * wiring obvious and keeps the test stable as dependencies are added.
     */
    private AuthServiceImpl authService;

    @BeforeEach
    void setUp() {
        authService = new AuthServiceImpl(
                userRepository,
                refreshTokenRepository,
                userFactory,
                jwtService,
                refreshTokenHasher,
                reuseDetector,
                userMapper,
                emailService,
                loginAttemptService,
                rateLimitService,
                passwordEncoder);

        ReflectionTestUtils.setField(authService, "refreshTokenExpiryMs", 604800000L);
        ReflectionTestUtils.setField(authService, "emailVerificationRequired", true);
        // Rate limiting is not the subject of these pre-existing auth tests, so
        // every attempt is allowed by default. Limiting behaviour is covered
        // separately in the security integration tests.
        ReflectionTestUtils.setField(authService, "rateLimitWindowSeconds", 900L);
        ReflectionTestUtils.setField(authService, "loginMaxAttempts", 5);
        ReflectionTestUtils.setField(authService, "registerMaxAttempts", 5);
        ReflectionTestUtils.setField(authService, "forgotPasswordMaxAttempts", 5);
        ReflectionTestUtils.setField(authService, "resetPasswordMaxAttempts", 5);
        ReflectionTestUtils.setField(authService, "verifyOtpMaxAttempts", 8);
        ReflectionTestUtils.setField(authService, "resendOtpMaxAttempts", 3);
        ReflectionTestUtils.setField(authService, "refreshMaxAttempts", 30);

        lenient().when(rateLimitService.tryAcquire(any(), anyInt(), anyLong()))
                .thenReturn(true);
        lenient().when(rateLimitService.retryAfterSeconds(any())).thenReturn(0L);

        // The key-factory methods are also mocks, so they would otherwise return
        // null; the matchers above use any() rather than anyString() for that
        // reason. Stub them to realistic values so the service sees a real key.
        lenient().when(rateLimitService.loginKey(anyString())).thenAnswer(i -> "rl:login:" + i.getArgument(0));
        lenient().when(rateLimitService.registerKey(anyString())).thenAnswer(i -> "rl:register:" + i.getArgument(0));
        lenient().when(rateLimitService.forgotPasswordKey(anyString())).thenAnswer(i -> "rl:forgot:" + i.getArgument(0));
        lenient().when(rateLimitService.resetPasswordKey(anyString())).thenAnswer(i -> "rl:reset:" + i.getArgument(0));
        lenient().when(rateLimitService.verifyOtpKey(anyString())).thenAnswer(i -> "rl:verify-otp:" + i.getArgument(0));
        lenient().when(rateLimitService.resendOtpKey(anyString())).thenAnswer(i -> "rl:resend-otp:" + i.getArgument(0));
        lenient().when(rateLimitService.refreshKey(anyString())).thenAnswer(i -> "rl:refresh:" + i.getArgument(0));
    }


    // --- Constants ---

    private static final String TEST_EMAIL       = "john.doe@example.com";
    private static final String TEST_PASSWORD    = "SecurePass@123";
    private static final String TEST_ACCESS_TOKEN  = "access-token-value";
    private static final String TEST_REFRESH_TOKEN = "refresh-token-value";

    // =========================================================================
    // Helper factories
    // =========================================================================

    private User mockUser(UserStatus status) {
        return User.builder()
                .email(TEST_EMAIL)
                .passwordHash("$2a$10$hashed")
                .firstName("John")
                .lastName("Doe")
                .phone("+919876543210")
                .role(UserRole.GUEST)
                .status(status)
                .emailVerified(status == UserStatus.ACTIVE)
                .failedLoginAttempts(0)
                .build();
    }

    private RefreshToken mockRefreshToken(User user, boolean revoked, boolean expired) {
        Instant expiry = expired ? Instant.now().minusSeconds(60) : Instant.now().plusSeconds(604800);
        return RefreshToken.builder()
                .user(user)
                .token(TEST_REFRESH_TOKEN)
                .expiry(expiry)
                .revoked(revoked)
                .build();
    }

    private UserResponse mockUserResponse() {
        return UserResponse.builder()
                .id(UUID.randomUUID())
                .email(TEST_EMAIL)
                .firstName("John")
                .lastName("Doe")
                .role(UserRole.GUEST)
                .status(UserStatus.ACTIVE)
                .emailVerified(true)
                .build();
    }

    private RegisterRequest registerRequest() {
        return RegisterRequest.builder()
                .firstName("John")
                .lastName("Doe")
                .email(TEST_EMAIL)
                .password(TEST_PASSWORD)
                .phone("+919876543210")
                .build();
    }

    private LoginRequest loginRequest() {
        return LoginRequest.builder()
                .email(TEST_EMAIL)
                .password(TEST_PASSWORD)
                .build();
    }

    // =========================================================================
    // register
    // =========================================================================

    @Test
    void register_success_savesUserSendsVerificationEmailAndReturnsAuthResponse() {
        // arrange
        RegisterRequest request = registerRequest();
        User user = mockUser(UserStatus.UNVERIFIED);
        RefreshToken savedRefreshToken = mockRefreshToken(user, false, false);

        when(userRepository.existsByEmail(TEST_EMAIL)).thenReturn(false);
        when(passwordEncoder.encode(TEST_PASSWORD)).thenReturn("$2a$10$hashed");
        when(userFactory.createNewUser(eq(request), anyString(), anyString())).thenReturn(user);
        when(userRepository.save(user)).thenReturn(user);
        when(jwtService.generateAccessToken(user)).thenReturn(TEST_ACCESS_TOKEN);
        when(refreshTokenRepository.save(any(RefreshToken.class))).thenReturn(savedRefreshToken);
        when(jwtService.getAccessTokenExpiryMs()).thenReturn(900000L);
        when(userMapper.toUserResponse(user)).thenReturn(mockUserResponse());

        // act
        AuthSession session = authService.register(request);
        AuthResponse response = session.response();

        // assert
        assertThat(response).isNotNull();
        assertThat(response.getAccessToken()).isEqualTo(TEST_ACCESS_TOKEN);
        assertThat(response.getTokenType()).isEqualTo("Bearer");

        // Phase 3: the server now generates its own 256-bit random refresh
        // token, so the value is no longer a caller-supplied constant. What
        // matters is that it is a non-blank value that was never persisted,
        // and that it is held OUTSIDE the body-safe DTO.
        assertThat(session.rawRefreshToken())
                .as("a fresh random refresh token is issued")
                .isNotBlank()
                .isNotEqualTo(TEST_REFRESH_TOKEN);

        // The raw token must not be written to the database — only its hash.
        org.mockito.ArgumentCaptor<RefreshToken> captor =
                org.mockito.ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokenRepository).save(captor.capture());
        assertThat(captor.getValue().getToken())
                .as("raw refresh token must never be persisted").isNull();
        assertThat(captor.getValue().getTokenHash())
                .as("only the hash is persisted")
                .isNotBlank()
                .isNotEqualTo(session.rawRefreshToken());
        assertThat(captor.getValue().getFamilyId())
                .as("a new session starts its own rotation family").isNotNull();

        verify(userRepository).save(user);
        verify(emailService).sendOtpEmail(eq(TEST_EMAIL), anyString());
        verify(jwtService).generateAccessToken(user);
    }

    @Test
    void register_duplicateEmail_throwsBusinessRuleException() {
        // arrange
        when(userRepository.existsByEmail(TEST_EMAIL)).thenReturn(true);

        // act & assert
        assertThrows(BusinessRuleException.class, () -> authService.register(registerRequest()));

        verify(userRepository, never()).save(any());
        verify(emailService, never()).sendOtpEmail(anyString(), anyString());
    }

    // =========================================================================
    // verifyEmail
    // =========================================================================

    @Test
    void verifyEmail_success_marksEmailVerifiedAndSetsStatusActive() {
        // arrange
        User user = User.builder()
                .email(TEST_EMAIL)
                .passwordHash("$2a$10$hashed")
                .firstName("John")
                .lastName("Doe")
                .role(UserRole.GUEST)
                .status(UserStatus.UNVERIFIED)
                .emailVerified(false)
                .verificationToken("valid-token")
                .verificationTokenExpiry(Instant.now().plusSeconds(3600))
                .failedLoginAttempts(0)
                .build();

        when(userRepository.findByVerificationToken("valid-token")).thenReturn(Optional.of(user));
        when(userRepository.save(user)).thenReturn(user);

        // act
        authService.verifyEmail("valid-token");

        // assert
        assertThat(user.isEmailVerified()).isTrue();
        assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
        verify(userRepository).save(user);
    }

    @Test
    void verifyEmail_invalidToken_throwsAuthenticationException() {
        // arrange
        when(userRepository.findByVerificationToken("bad-token")).thenReturn(Optional.empty());

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.verifyEmail("bad-token"));

        verify(userRepository, never()).save(any());
    }

    @Test
    void verifyEmail_expiredToken_throwsAuthenticationException() {
        // arrange
        User user = User.builder()
                .email(TEST_EMAIL)
                .passwordHash("$2a$10$hashed")
                .firstName("John")
                .lastName("Doe")
                .role(UserRole.GUEST)
                .status(UserStatus.UNVERIFIED)
                .emailVerified(false)
                .verificationToken("expired-token")
                .verificationTokenExpiry(Instant.now().minusSeconds(3600)) // already expired
                .failedLoginAttempts(0)
                .build();

        when(userRepository.findByVerificationToken("expired-token")).thenReturn(Optional.of(user));

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.verifyEmail("expired-token"));

        verify(userRepository, never()).save(any());
    }

    // =========================================================================
    // login
    // =========================================================================

    @Test
    void login_success_deletesOldTokensAndReturnsAuthResponse() {
        // arrange
        User user = mockUser(UserStatus.ACTIVE);
        RefreshToken savedRefreshToken = mockRefreshToken(user, false, false);

        when(loginAttemptService.isLocked(TEST_EMAIL)).thenReturn(false);
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(TEST_PASSWORD, user.getPasswordHash())).thenReturn(true);
        when(jwtService.generateAccessToken(user)).thenReturn(TEST_ACCESS_TOKEN);
        when(refreshTokenRepository.save(any(RefreshToken.class))).thenReturn(savedRefreshToken);
        when(jwtService.getAccessTokenExpiryMs()).thenReturn(900000L);
        when(userMapper.toUserResponse(user)).thenReturn(mockUserResponse());

        // act
        AuthResponse response = authService.login(loginRequest()).response();

        // assert
        assertThat(response).isNotNull();
        assertThat(response.getAccessToken()).isEqualTo(TEST_ACCESS_TOKEN);
        verify(refreshTokenRepository).deleteByUser(user);
        verify(loginAttemptService).reset(TEST_EMAIL);
    }

    @Test
    void login_accountLocked_throwsAuthenticationException() {
        // arrange
        when(loginAttemptService.isLocked(TEST_EMAIL)).thenReturn(true);

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.login(loginRequest()));

        verify(userRepository, never()).findByEmail(anyString());
    }

    @Test
    void login_wrongPassword_recordsFailureAndThrowsAuthenticationException() {
        // arrange
        User user = mockUser(UserStatus.ACTIVE);

        when(loginAttemptService.isLocked(TEST_EMAIL)).thenReturn(false);
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(TEST_PASSWORD, user.getPasswordHash())).thenReturn(false);

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.login(loginRequest()));

        verify(loginAttemptService).recordFailure(TEST_EMAIL);
        verify(jwtService, never()).generateAccessToken(any());
    }

    @Test
    void login_unverifiedUser_throwsAuthenticationException() {
        // arrange
        User user = mockUser(UserStatus.UNVERIFIED);

        when(loginAttemptService.isLocked(TEST_EMAIL)).thenReturn(false);
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(TEST_PASSWORD, user.getPasswordHash())).thenReturn(true);

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.login(loginRequest()));

        verify(jwtService, never()).generateAccessToken(any());
    }

    @Test
    void login_inactiveUser_throwsAuthenticationException() {
        // arrange
        User user = mockUser(UserStatus.INACTIVE);

        when(loginAttemptService.isLocked(TEST_EMAIL)).thenReturn(false);
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(user));
        when(passwordEncoder.matches(TEST_PASSWORD, user.getPasswordHash())).thenReturn(true);

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.login(loginRequest()));

        verify(jwtService, never()).generateAccessToken(any());
    }

    // =========================================================================
    // refreshToken
    // =========================================================================

    @Test
    void refreshToken_success_revokesOldAndReturnsNewAuthResponse() {
        // arrange
        User user = mockUser(UserStatus.ACTIVE);
        RefreshToken existingToken = mockRefreshToken(user, false, false);
        RefreshToken newRefreshToken = mockRefreshToken(user, false, false);

        when(refreshTokenRepository.findByToken(TEST_REFRESH_TOKEN)).thenReturn(Optional.of(existingToken));
        // first save() persists the revoked old token; second save() persists the new token
        when(refreshTokenRepository.save(any(RefreshToken.class)))
                .thenReturn(existingToken)
                .thenReturn(newRefreshToken);
        when(jwtService.generateAccessToken(user)).thenReturn(TEST_ACCESS_TOKEN);
        when(jwtService.getAccessTokenExpiryMs()).thenReturn(900000L);
        when(userMapper.toUserResponse(user)).thenReturn(mockUserResponse());

        // act
        AuthResponse response = authService.refreshToken(TEST_REFRESH_TOKEN).response();

        // assert
        assertThat(response).isNotNull();
        assertThat(response.getAccessToken()).isEqualTo(TEST_ACCESS_TOKEN);
        assertThat(existingToken.isRevoked()).isTrue();
        verify(refreshTokenRepository, times(2)).save(any(RefreshToken.class));
    }

    @Test
    void refreshToken_revokedToken_throwsAuthenticationException() {
        // arrange
        User user = mockUser(UserStatus.ACTIVE);
        RefreshToken revokedToken = mockRefreshToken(user, true, false);

        when(refreshTokenRepository.findByToken(TEST_REFRESH_TOKEN)).thenReturn(Optional.of(revokedToken));

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.refreshToken(TEST_REFRESH_TOKEN));

        verify(jwtService, never()).generateAccessToken(any());
    }

    @Test
    void refreshToken_expiredToken_isRevokedNotDeletedAndThrowsAuthenticationException() {
        // arrange
        User user = mockUser(UserStatus.ACTIVE);
        RefreshToken expiredToken = mockRefreshToken(user, false, true);

        when(refreshTokenRepository.findByToken(TEST_REFRESH_TOKEN)).thenReturn(Optional.of(expiredToken));

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.refreshToken(TEST_REFRESH_TOKEN));

        // Phase 3: an expired session is now REVOKED rather than deleted, so the
        // attempt stays auditable and replaying it is detectable.
        assertThat(expiredToken.isRevoked()).isTrue();
        verify(refreshTokenRepository).save(expiredToken);
        verify(refreshTokenRepository, never()).delete(any());
        verify(jwtService, never()).generateAccessToken(any());
    }

    // =========================================================================
    // logout
    // =========================================================================

    @Test
    void logout_success_revokesToken() {
        // arrange
        User user = mockUser(UserStatus.ACTIVE);
        RefreshToken token = mockRefreshToken(user, false, false);

        when(refreshTokenRepository.findByToken(TEST_REFRESH_TOKEN)).thenReturn(Optional.of(token));
        when(refreshTokenRepository.save(token)).thenReturn(token);

        // act
        authService.logout(TEST_REFRESH_TOKEN);

        // assert
        assertThat(token.isRevoked()).isTrue();
        verify(refreshTokenRepository).save(token);
    }

    @Test
    void logout_unknownToken_noExceptionThrown() {
        // arrange — no session exists for this token
        when(refreshTokenRepository.findByToken("unknown-token")).thenReturn(Optional.empty());

        // act & assert — logout is idempotent and must not fail when the token
        // is already gone (e.g. the session expired or was revoked elsewhere).
        authService.logout("unknown-token");

        verify(refreshTokenRepository, never()).save(any());
    }

    @Test
    void logout_blankToken_isANoOp() {
        // A logout with no token at all (e.g. the cookie was already cleared)
        // must succeed rather than fail.
        authService.logout(null);
        authService.logout("   ");

        verify(refreshTokenRepository, never()).save(any());
    }

    // =========================================================================
    // forgotPassword
    // =========================================================================

    @Test
    void forgotPassword_userExists_setsResetTokenAndSendsEmail() {
        // arrange
        User user = mockUser(UserStatus.ACTIVE);
        ForgotPasswordRequest request = ForgotPasswordRequest.builder().email(TEST_EMAIL).build();

        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(user));
        when(userRepository.save(user)).thenReturn(user);

        // act
        authService.forgotPassword(request);

        // assert
        assertThat(user.getResetToken()).isNotNull();
        verify(emailService).sendPasswordResetEmail(eq(TEST_EMAIL), anyString());
        verify(userRepository).save(user);
    }

    @Test
    void forgotPassword_userNotFound_noExceptionThrown() {
        // arrange — anti-enumeration: must not throw even when user absent
        ForgotPasswordRequest request = ForgotPasswordRequest.builder().email("unknown@example.com").build();

        when(userRepository.findByEmail("unknown@example.com")).thenReturn(Optional.empty());

        // act & assert
        authService.forgotPassword(request);

        verify(emailService, never()).sendPasswordResetEmail(anyString(), anyString());
        verify(userRepository, never()).save(any());
    }

    // =========================================================================
    // resetPassword
    // =========================================================================

    @Test
    void resetPassword_success_updatesPasswordAndClearsResetToken() {
        // arrange
        String resetToken = "valid-reset-token";
        String newPassword = "NewSecurePass@456";

        User user = User.builder()
                .email(TEST_EMAIL)
                .passwordHash("$2a$10$oldhash")
                .firstName("John")
                .lastName("Doe")
                .role(UserRole.GUEST)
                .status(UserStatus.ACTIVE)
                .emailVerified(true)
                .resetToken(resetToken)
                .resetTokenExpiry(Instant.now().plusSeconds(3600))
                .failedLoginAttempts(0)
                .build();

        ResetPasswordRequest request = ResetPasswordRequest.builder()
                .token(resetToken)
                .newPassword(newPassword)
                .build();

        when(userRepository.findByResetToken(resetToken)).thenReturn(Optional.of(user));
        when(passwordEncoder.encode(newPassword)).thenReturn("$2a$10$newhash");
        when(userRepository.save(user)).thenReturn(user);

        // act
        authService.resetPassword(request);

        // assert
        assertThat(user.getPasswordHash()).isEqualTo("$2a$10$newhash");
        assertThat(user.getResetToken()).isNull();
        assertThat(user.getResetTokenExpiry()).isNull();
        verify(userRepository).save(user);
        verify(refreshTokenRepository).deleteByUser(user);
    }

    @Test
    void resetPassword_expiredToken_throwsAuthenticationException() {
        // arrange
        String resetToken = "expired-reset-token";

        User user = User.builder()
                .email(TEST_EMAIL)
                .passwordHash("$2a$10$oldhash")
                .firstName("John")
                .lastName("Doe")
                .role(UserRole.GUEST)
                .status(UserStatus.ACTIVE)
                .emailVerified(true)
                .resetToken(resetToken)
                .resetTokenExpiry(Instant.now().minusSeconds(3600)) // already expired
                .failedLoginAttempts(0)
                .build();

        ResetPasswordRequest request = ResetPasswordRequest.builder()
                .token(resetToken)
                .newPassword("NewSecurePass@456")
                .build();

        when(userRepository.findByResetToken(resetToken)).thenReturn(Optional.of(user));

        // act & assert
        assertThrows(AuthenticationException.class, () -> authService.resetPassword(request));

        verify(userRepository, never()).save(any());
        verify(passwordEncoder, never()).encode(anyString());
    }

    // =========================================================================
    // Additional branch coverage (2026-12-10): verifyOtp, resendOtp,
    // registration without email verification, login unknown-email,
    // blank refresh token, rate-limit exhaustion, invalid reset token.
    // =========================================================================

    private VerifyOtpRequest otpRequest(String otp) {
        // VerifyOtpRequest has no builder/setters (Jackson-only DTO).
        VerifyOtpRequest request = new VerifyOtpRequest();
        ReflectionTestUtils.setField(request, "email", TEST_EMAIL);
        ReflectionTestUtils.setField(request, "otp", otp);
        return request;
    }

    private User unverifiedUserWithOtp(String token, Instant expiry) {
        return User.builder()
                .email(TEST_EMAIL)
                .passwordHash("$2a$10$hashed")
                .firstName("John").lastName("Doe")
                .role(UserRole.GUEST).status(UserStatus.UNVERIFIED)
                .emailVerified(false)
                .verificationToken(token)
                .verificationTokenExpiry(expiry)
                .failedLoginAttempts(0)
                .build();
    }

    @Test
    void register_emailVerificationDisabled_skipsOtpEmail() {
        ReflectionTestUtils.setField(authService, "emailVerificationRequired", false);
        RegisterRequest request = registerRequest();
        User user = mockUser(UserStatus.ACTIVE);
        when(userRepository.existsByEmail(TEST_EMAIL)).thenReturn(false);
        when(passwordEncoder.encode(TEST_PASSWORD)).thenReturn("$2a$10$hashed");
        when(userFactory.createNewUser(eq(request), anyString(), anyString())).thenReturn(user);
        when(userRepository.save(user)).thenReturn(user);
        when(jwtService.generateAccessToken(user)).thenReturn(TEST_ACCESS_TOKEN);
        when(refreshTokenRepository.save(any(RefreshToken.class)))
                .thenReturn(mockRefreshToken(user, false, false));
        when(jwtService.getAccessTokenExpiryMs()).thenReturn(900000L);
        when(userMapper.toUserResponse(user)).thenReturn(mockUserResponse());

        AuthSession session = authService.register(request);

        assertThat(session.response().getAccessToken()).isEqualTo(TEST_ACCESS_TOKEN);
        verify(emailService, never()).sendOtpEmail(anyString(), anyString());
    }

    @Test
    void verifyOtp_success_marksVerifiedAndActivates() {
        User user = unverifiedUserWithOtp("123456", Instant.now().plusSeconds(600));
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(user));
        when(userRepository.save(user)).thenReturn(user);

        authService.verifyOtp(otpRequest("123456"));

        assertThat(user.isEmailVerified()).isTrue();
        assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
        verify(userRepository).save(user);
    }

    @Test
    void verifyOtp_unknownEmailAndWrongOrMissingCodeRejected() {
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.empty());
        assertThrows(AuthenticationException.class, () -> authService.verifyOtp(
                otpRequest("123456")));

        User wrongCode = unverifiedUserWithOtp("111111", Instant.now().plusSeconds(600));
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(wrongCode));
        assertThrows(AuthenticationException.class, () -> authService.verifyOtp(
                otpRequest("222222")));

        User noToken = unverifiedUserWithOtp(null, Instant.now().plusSeconds(600));
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(noToken));
        assertThrows(AuthenticationException.class, () -> authService.verifyOtp(
                otpRequest("222222")));

        verify(userRepository, never()).save(any());
    }

    @Test
    void verifyOtp_expiredOrExpiryMissingRejected() {
        User expired = unverifiedUserWithOtp("123456", Instant.now().minusSeconds(60));
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(expired));
        assertThrows(AuthenticationException.class, () -> authService.verifyOtp(
                otpRequest("123456")));

        User noExpiry = unverifiedUserWithOtp("123456", null);
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(noExpiry));
        assertThrows(AuthenticationException.class, () -> authService.verifyOtp(
                otpRequest("123456")));
    }

    @Test
    void verifyOtp_rateLimitedThrows429Type() {
        when(rateLimitService.tryAcquire(eq("rl:verify-otp:" + TEST_EMAIL), anyInt(), anyLong()))
                .thenReturn(false);
        when(rateLimitService.retryAfterSeconds(anyString())).thenReturn(42L);

        RateLimitExceededException ex = assertThrows(RateLimitExceededException.class,
                () -> authService.verifyOtp(otpRequest("123456")));
        assertThat(ex.getMessage()).contains("Too many verification attempts");
        verify(userRepository, never()).findByEmail(anyString());
    }

    @Test
    void login_unknownEmailRecordsFailure() {
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.empty());

        assertThrows(AuthenticationException.class, () -> authService.login(loginRequest()));
        verify(loginAttemptService).recordFailure(TEST_EMAIL);
    }

    @Test
    void refreshToken_blankOrNullRejected() {
        assertThrows(AuthenticationException.class, () -> authService.refreshToken("  "));
        assertThrows(AuthenticationException.class, () -> authService.refreshToken(null));
        verify(refreshTokenRepository, never()).findByTokenHash(anyString());
    }

    @Test
    void resetPassword_invalidTokenRejected() {
        when(userRepository.findByResetToken("nope")).thenReturn(Optional.empty());

        assertThrows(AuthenticationException.class, () -> authService.resetPassword(
                ResetPasswordRequest.builder().token("nope").newPassword("NewSecurePass@456").build()));
        verify(passwordEncoder, never()).encode(anyString());
    }

    @Test
    void resendOtp_successRotatesCodeAndEmails() {
        User user = unverifiedUserWithOtp("000000", Instant.now().plusSeconds(600));
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(user));
        when(userRepository.save(user)).thenReturn(user);

        authService.resendOtp(TEST_EMAIL);

        assertThat(user.getVerificationToken()).isNotEqualTo("000000");
        assertThat(user.getVerificationToken()).matches("\\d{6}");
        assertThat(user.getVerificationTokenExpiry()).isAfter(Instant.now());
        verify(emailService).sendOtpEmail(eq(TEST_EMAIL), argThat(otp -> otp.matches("\\d{6}")));
        verify(userRepository).save(user);
    }

    @Test
    void resendOtp_unknownEmailAndAlreadyActiveRejected() {
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.empty());
        assertThrows(AuthenticationException.class, () -> authService.resendOtp(TEST_EMAIL));

        User active = mockUser(UserStatus.ACTIVE);
        when(userRepository.findByEmail(TEST_EMAIL)).thenReturn(Optional.of(active));
        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> authService.resendOtp(TEST_EMAIL));
        assertThat(ex.getMessage()).contains("already verified");
        verify(emailService, never()).sendOtpEmail(anyString(), anyString());
    }

    @Test
    void resendOtp_rateLimitedThrows() {
        when(rateLimitService.tryAcquire(eq("rl:resend-otp:" + TEST_EMAIL), anyInt(), anyLong()))
                .thenReturn(false);
        when(rateLimitService.retryAfterSeconds(anyString())).thenReturn(7L);

        assertThrows(RateLimitExceededException.class, () -> authService.resendOtp(TEST_EMAIL));
        verify(userRepository, never()).findByEmail(anyString());
    }
}
