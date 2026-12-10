package com.staynest.api.factory;

import com.staynest.api.dto.request.RegisterRequest;
import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * UserFactory encodes the registration defaults: normalized email/names,
 * GUEST role, and — depending on the email-verification setting — an
 * UNVERIFIED account with a 10-minute token or an immediately ACTIVE one.
 * (Factory layer of the auth flow; AuthServiceImplTest only reaches it
 * through the service.)
 */
class UserFactoryTest {

    private final UserFactory factory = new UserFactory();

    private RegisterRequest request() {
        return RegisterRequest.builder()
                .firstName("  Gita  ")
                .lastName("  Guest  ")
                .email("  Gita@Example.COM ")
                .password("password123")
                .phone("9999999999")
                .build();
    }

    @Test
    void verificationRequired_createsUnverifiedUserWithToken() {
        ReflectionTestUtils.setField(factory, "emailVerificationRequired", true);
        Instant before = Instant.now();

        User user = factory.createNewUser(request(), "bcrypt-hash", "otp-token-1");

        assertThat(user.getEmail()).isEqualTo("gita@example.com");
        assertThat(user.getFirstName()).isEqualTo("Gita");
        assertThat(user.getLastName()).isEqualTo("Guest");
        assertThat(user.getPasswordHash()).isEqualTo("bcrypt-hash");
        assertThat(user.getRole()).isEqualTo(UserRole.GUEST);
        assertThat(user.getStatus()).isEqualTo(UserStatus.UNVERIFIED);
        assertThat(user.isEmailVerified()).isFalse();
        assertThat(user.getVerificationToken()).isEqualTo("otp-token-1");
        assertThat(user.getVerificationTokenExpiry()).isAfter(before.plusSeconds(9 * 60));
        assertThat(user.getVerificationTokenExpiry()).isBefore(Instant.now().plusSeconds(11 * 60));
        assertThat(user.getFailedLoginAttempts()).isZero();
    }

    @Test
    void verificationDisabled_createsActiveUserWithoutToken() {
        ReflectionTestUtils.setField(factory, "emailVerificationRequired", false);

        User user = factory.createNewUser(request(), "bcrypt-hash", "otp-token-1");

        assertThat(user.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(user.isEmailVerified()).isTrue();
        assertThat(user.getVerificationToken()).isNull();
        assertThat(user.getVerificationTokenExpiry()).isNull();
        assertThat(user.getPhone()).isEqualTo("9999999999");
    }
}
