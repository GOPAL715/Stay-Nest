package com.staynest.api.entity;

import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Direct tests for the User entity's own behaviour: partial-profile
 * updates (null means "leave unchanged"), lockout helpers, and the
 * UserDetails contract the security layer relies on — notably
 * isEnabled() gating on ACTIVE status and isAccountNonLocked() on the
 * lockout instant. (AuthServiceImplTest reaches some of these through
 * the service; this pins them at the entity.)
 */
class UserTest {

    private User user() {
        return User.builder()
                .email("gita@example.com")
                .passwordHash("hash")
                .firstName("Gita")
                .lastName("Guest")
                .phone("9999999999")
                .role(UserRole.GUEST)
                .status(UserStatus.ACTIVE)
                .build();
    }

    @Test
    void updateProfileAppliesNonNullFieldsOnly() {
        User user = user();

        user.updateProfile("Gitanjali", null, null, "https://img.example.com/me.png");

        assertThat(user.getFirstName()).isEqualTo("Gitanjali");
        assertThat(user.getLastName()).isEqualTo("Guest");
        assertThat(user.getPhone()).isEqualTo("9999999999");
        assertThat(user.getProfilePictureUrl()).isEqualTo("https://img.example.com/me.png");
    }

    @Test
    void failedAttemptCountersAndLockout() {
        User user = user();

        user.incrementFailedAttempts();
        user.incrementFailedAttempts();
        user.incrementFailedAttempts();
        assertThat(user.getFailedLoginAttempts()).isEqualTo(3);

        user.resetFailedAttempts();
        assertThat(user.getFailedLoginAttempts()).isZero();

        assertThat(user.isAccountNonLocked()).isTrue();
        user.lockUntil(Instant.now().plusSeconds(60));
        assertThat(user.isAccountNonLocked()).isFalse();
        user.lockUntil(Instant.now().minusSeconds(60));
        assertThat(user.isAccountNonLocked()).isTrue();
    }

    @Test
    void userDetailsContract() {
        User user = user();

        assertThat(user.getUsername()).isEqualTo("gita@example.com");
        assertThat(user.getPassword()).isEqualTo("hash");
        assertThat(user.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_GUEST");
        assertThat(user.isAccountNonExpired()).isTrue();
        assertThat(user.isCredentialsNonExpired()).isTrue();
        assertThat(user.isEnabled()).isTrue();
    }

    @Test
    void isEnabledOnlyForActiveStatus() {
        User user = user();
        for (UserStatus status : UserStatus.values()) {
            user.updateStatus(status);
            assertThat(user.isEnabled()).isEqualTo(status == UserStatus.ACTIVE);
        }
    }

    @Test
    void roleAndStatusMutators() {
        User user = user();

        user.updateRole(UserRole.HOST);
        user.updateStatus(UserStatus.INACTIVE);

        assertThat(user.getRole()).isEqualTo(UserRole.HOST);
        assertThat(user.getStatus()).isEqualTo(UserStatus.INACTIVE);
        assertThat(user.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_HOST");
    }
}
