package com.staynest.api.integration;

import com.staynest.api.entity.RefreshToken;
import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.exception.AuthenticationException;
import com.staynest.api.repository.RefreshTokenRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.security.JwtService;
import com.staynest.api.security.RefreshTokenHasher;
import com.staynest.api.service.AuthService;
import com.staynest.api.service.AuthSession;
import com.staynest.api.service.RateLimitService;
import com.staynest.api.dto.request.LoginRequest;
import com.staynest.api.dto.response.AuthResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves the Phase 3 session-security guarantees against a REAL PostgreSQL
 * database with the real Liquibase schema (V001-V015).
 *
 * <p>These are the properties that matter: the raw token is never persisted,
 * rotation really rotates, and replaying an old token kills the whole family.
 */
class RefreshTokenSecurityIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "refresh_token_security");
    }

    @Autowired private AuthService authService;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RefreshTokenHasher refreshTokenHasher;
    @Autowired private JwtService jwtService;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private static final String PASSWORD = "Str0ngPassword!";

    /** A fresh address per test, so the shared users table never collides. */
    private String email;
    private UUID userId;

    @BeforeEach
    void setUp() {
        email = "session-user-" + UUID.randomUUID() + "@staynest.test";
        transactionTemplate.executeWithoutResult(s -> refreshTokenRepository.deleteAll());

        User user = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email(email)
                // The real BCrypt encoder is used, so login() exercises the
                // genuine password-verification path.
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .firstName("Session").lastName("User")
                .role(UserRole.GUEST).status(UserStatus.ACTIVE)
                .emailVerified(true).failedLoginAttempts(0).build()));
        this.userId = user.getId();
    }

    private AuthSession login() {
        // The dev/test profile uses the in-memory limiter; no interference here.
        return authService.login(LoginRequest.builder().email(email).password(PASSWORD).build());
    }

    @Test
    @DisplayName("login never stores the raw refresh token in the database")
    void rawTokenIsNeverPersisted() {
        String raw = login().rawRefreshToken();

        assertThat(raw).isNotBlank();

        // The column that used to hold the raw value must now be empty.
        String stored = jdbcTemplate.queryForObject(
                "SELECT token FROM refresh_tokens WHERE user_id = ?", String.class, userId);
        assertThat(stored).as("raw token column is null for new sessions").isNull();

        // What is stored is a keyed hash, not the token.
        String hash = jdbcTemplate.queryForObject(
                "SELECT token_hash FROM refresh_tokens WHERE user_id = ?", String.class, userId);
        assertThat(hash).isNotBlank().isNotEqualTo(raw);
        assertThat(refreshTokenHasher.matches(raw, hash)).isTrue();
    }

    @Test
    @DisplayName("the response DTO carries no refresh token at all")
    void responseDtoHasNoRefreshTokenField() {
        AuthResponse response = login().response();

        // Structural assertion, not a value check: the body-safe DTO must have
        // no refresh-token property for Jackson to serialize. This is what makes
        // the leak impossible rather than merely absent today.
        assertThat(Arrays.stream(AuthResponse.class.getDeclaredFields())
                .map(Field::getName))
                .as("AuthResponse must expose no refresh-token field")
                .doesNotContain("refreshToken");
    }

    @Test
    @DisplayName("the database contains no value equal to the issued token")
    void databaseContainsNoRawTokenAnywhere() {
        String raw = login().rawRefreshToken();

        Integer leaks = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refresh_tokens WHERE token = ?", Integer.class, raw);
        assertThat(leaks).as("raw token must not be findable by value").isZero();
    }

    @Test
    @DisplayName("refresh rotates: the new token differs and the old one is revoked")
    void refreshRotatesTheToken() {
        String first = login().rawRefreshToken();
        String secondToken = authService.refreshToken(first).rawRefreshToken();

        assertThat(secondToken).isNotBlank().isNotEqualTo(first);

        // The original session is now revoked and points at its successor.
        RefreshToken original = refreshTokenRepository
                .findByTokenHash(refreshTokenHasher.hash(first)).orElseThrow();
        assertThat(original.isRevoked()).isTrue();
        assertThat(original.getReplacedBy()).isNotNull();
        assertThat(original.getRevokedAt()).isNotNull();

        // The successor is live and in the same rotation family.
        RefreshToken successor = refreshTokenRepository
                .findByTokenHash(refreshTokenHasher.hash(secondToken)).orElseThrow();
        assertThat(successor.isRevoked()).isFalse();
        assertThat(successor.getFamilyId()).isEqualTo(original.getFamilyId());
    }

    @Test
    @DisplayName("reusing a rotated token is rejected")
    void replayOfRotatedTokenIsRejected() {
        String first = login().rawRefreshToken();
        authService.refreshToken(first); // rotates first -> second

        assertThatThrownBy(() -> authService.refreshToken(first))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("revoked");
    }

    @Test
    @DisplayName("reuse detection revokes the ENTIRE token family")
    void reuseDetectionRevokesTheWholeFamily() {
        String first = login().rawRefreshToken();
        String second = authService.refreshToken(first).rawRefreshToken();
        String third = authService.refreshToken(second).rawRefreshToken();

        // `third` is the legitimate session and is still valid at this point.
        assertThat(refreshTokenRepository
                .findByTokenHash(refreshTokenHasher.hash(third)).orElseThrow().isRevoked())
                .as("current token is valid before reuse").isFalse();

        // The attacker replays the stolen first token.
        assertThatThrownBy(() -> authService.refreshToken(first))
                .isInstanceOf(AuthenticationException.class);

        // The legitimate user's current token must now be dead too, forcing a
        // full re-authentication rather than silently continuing the session.
        UUID familyId = refreshTokenRepository
                .findByTokenHash(refreshTokenHasher.hash(third))
                .orElseThrow()
                .getFamilyId();

        // Every token in the family is revoked in the database, including the
        // one the legitimate client is still holding.
        List<RefreshToken> family = refreshTokenRepository.findByFamilyId(familyId);
        Integer activeLeft = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refresh_tokens WHERE family_id = ? AND revoked = false",
                Integer.class, familyId);

        assertThat(activeLeft).as("no active session may remain in the family").isZero();

        assertThat(family).as("family members with their revoked flag")
                .isNotEmpty()
                .extracting(RefreshToken::isRevoked)
                .as("every token in the family is revoked")
                .containsOnly(true);

        // And a subsequent attempt is refused. Called outside any wrapping
        // transaction so REQUIRES_NEW inside the detector is not nested in a
        // transaction that is itself about to roll back.
        String result;
        try {
            authService.refreshToken(third);
            result = "ALLOWED";
        } catch (AuthenticationException e) {
            result = "REJECTED";
        }
        assertThat(result)
                .as("revoked family token is rejected on the next attempt")
                .isEqualTo("REJECTED");
    }

    @Test
    @DisplayName("logout revokes the session so it cannot be refreshed")
    void logoutRevokesTheSession() {
        String token = login().rawRefreshToken();
        authService.logout(token);

        assertThatThrownBy(() -> authService.refreshToken(token))
                .isInstanceOf(AuthenticationException.class);

        RefreshToken session = refreshTokenRepository
                .findByTokenHash(refreshTokenHasher.hash(token)).orElseThrow();
        assertThat(session.isRevoked()).isTrue();
    }

    @Test
    @DisplayName("an expired refresh token is rejected")
    void expiredRefreshTokenIsRejected() {
        String token = login().rawRefreshToken();

        // Force expiry directly in the database.
        jdbcTemplate.update("UPDATE refresh_tokens SET expiry = now() - interval '1 day' "
                + "WHERE token_hash = ?", refreshTokenHasher.hash(token));

        assertThatThrownBy(() -> authService.refreshToken(token))
                .isInstanceOf(AuthenticationException.class)
                .hasMessageContaining("expired");
    }

    @Test
    @DisplayName("an unknown refresh token is rejected without leaking internals")
    void unknownRefreshTokenIsRejected() {
        assertThatThrownBy(() -> authService.refreshToken("totally-made-up-token"))
                .isInstanceOf(AuthenticationException.class)
                .hasMessage("Invalid refresh token");
    }

    @Test
    @DisplayName("access token stays short-lived and is a signed JWT")
    void accessTokenIsShortLivedAndSigned() {
        AuthResponse response = login().response();

        // Configured lifetime is 15 minutes.
        assertThat(response.getExpiresIn()).isEqualTo(900000L);
        assertThat(response.getTokenType()).isEqualTo("Bearer");
        // Three dot-separated JWT segments prove it is signed, not opaque.
        assertThat(response.getAccessToken().split("\\.")).hasSize(3);
    }

    @Test
    @DisplayName("a tampered access token fails signature validation")
    void tamperedAccessTokenIsRejected() {
        String token = login().response().getAccessToken();
        String tampered = token.substring(0, token.length() - 4) + "AAAA";

        assertThatThrownBy(() -> jwtService.extractUsername(tampered))
                .hasMessageContaining("JWT");
    }

    @Test
    @DisplayName("V015 added the hardening columns and the legacy column is nullable")
    void v015SchemaIsApplied() {
        for (String column : List.of("token_hash", "family_id", "replaced_by", "revoked_at")) {
            Integer exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.columns "
                            + "WHERE table_name = 'refresh_tokens' AND column_name = ?",
                    Integer.class, column);
            assertThat(exists).as("column %s exists", column).isEqualTo(1);
        }

        Integer changesets = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM databasechangelog WHERE id LIKE 'V015-%'",
                Integer.class);
        assertThat(changesets).as("both V015 changesets applied").isEqualTo(2);

        Boolean nullable = jdbcTemplate.queryForObject(
                "SELECT is_nullable FROM information_schema.columns "
                        + "WHERE table_name = 'refresh_tokens' AND column_name = 'token'",
                Boolean.class);
        assertThat(nullable).as("legacy token column relaxed to nullable").isTrue();
    }
}
