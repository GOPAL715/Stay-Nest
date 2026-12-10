package com.staynest.api.security;

import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Base64;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * JwtService: entity users earn role/userId claims, generic UserDetails
 * get subject-only tokens, isTokenValid honours subject + expiry, and a
 * non-Base64 dev secret falls back to raw bytes instead of failing.
 */
class JwtServiceTest {

    private final JwtService service = new JwtService();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "secretKey", Base64.getEncoder()
                .encodeToString("0123456789abcdef0123456789abcdef".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        ReflectionTestUtils.setField(service, "accessTokenExpiryMs", 900000L);
    }

    private User entityUser() {
        User user = User.builder()
                .email("gita@example.com").passwordHash("hash")
                .firstName("Gita").lastName("Guest").role(UserRole.HOST).build();
        user.setId(UUID.randomUUID());
        return user;
    }

    @Test
    void entityUserTokenCarriesSubjectAndValidates() {
        User user = entityUser();

        String token = service.generateAccessToken(user);

        assertThat(service.extractUsername(token)).isEqualTo("gita@example.com");
        assertThat(service.isTokenValid(token, user)).isTrue();
        assertThat(service.getAccessTokenExpiryMs()).isEqualTo(900000L);
    }

    @Test
    void genericUserDetailsGetsSubjectOnlyToken() {
        UserDetails details = Mockito.mock(UserDetails.class);
        Mockito.when(details.getUsername()).thenReturn("plain@example.com");

        String token = service.generateAccessToken(details);

        assertThat(service.extractUsername(token)).isEqualTo("plain@example.com");
        assertThat(service.isTokenValid(token, details)).isTrue();
    }

    @Test
    void tokenForDifferentUserIsInvalid() {
        String token = service.generateAccessToken(entityUser());
        UserDetails other = Mockito.mock(UserDetails.class);
        Mockito.when(other.getUsername()).thenReturn("someone-else@example.com");

        assertThat(service.isTokenValid(token, other)).isFalse();
    }

    @Test
    void expiredTokenIsRejectedByParser() {
        ReflectionTestUtils.setField(service, "accessTokenExpiryMs", -1000L);
        User user = entityUser();

        String token = service.generateAccessToken(user);

        // JJWT's parser verifies expiry during parseSignedClaims, so an
        // expired token surfaces as ExpiredJwtException from isTokenValid
        // (callers such as the JWT filter treat any JwtException as invalid).
        assertThrows(io.jsonwebtoken.ExpiredJwtException.class, () -> service.isTokenValid(token, user));
    }

    @Test
    void tamperedTokenIsRejected() {
        String token = service.generateAccessToken(entityUser());

        assertThrows(JwtException.class, () -> service.extractUsername(token + "tampered"));
    }

    @Test
    void plainTextSecretFallsBackToRawBytes() {
        ReflectionTestUtils.setField(service, "secretKey", "plain-dev-secret-not-base64!!-long-enough");
        User user = entityUser();

        String token = service.generateAccessToken(user);

        assertThat(service.isTokenValid(token, user)).isTrue();
    }
}
