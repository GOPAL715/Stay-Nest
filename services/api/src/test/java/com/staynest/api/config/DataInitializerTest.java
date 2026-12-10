package com.staynest.api.config;

import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.ApplicationArguments;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DataInitializer bootstrap rules: opt-in only via ADMIN_EMAIL +
 * ADMIN_PASSWORD, idempotent when the account already exists, and the
 * password is only ever stored encoded.
 */
@ExtendWith(MockitoExtension.class)
class DataInitializerTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private ApplicationArguments args;

    @InjectMocks
    private DataInitializer initializer;

    private void configure(String email, String password) {
        ReflectionTestUtils.setField(initializer, "adminEmail", email);
        ReflectionTestUtils.setField(initializer, "adminPassword", password);
    }

    @Test
    void skipsWhenEmailOrPasswordBlank() {
        configure("", "secret");
        initializer.run(args);
        configure("admin@example.com", "  ");
        initializer.run(args);
        configure(null, null);
        initializer.run(args);

        verify(userRepository, never()).save(any());
        verify(userRepository, never()).findByEmail(any());
    }

    @Test
    void existingAdminIsLeftUntouched() {
        configure("admin@example.com", "secret");
        User existing = User.builder().email("admin@example.com").role(UserRole.SUPER_ADMIN).build();
        when(userRepository.findByEmail("admin@example.com")).thenReturn(Optional.of(existing));

        initializer.run(args);

        verify(userRepository, never()).save(any());
    }

    @Test
    void bootstrapsSuperAdminWithEncodedPasswordAndNormalizedEmail() {
        configure("  Admin@Example.COM ", "s3cret-password");
        when(userRepository.findByEmail("admin@example.com")).thenReturn(Optional.empty());
        when(passwordEncoder.encode("s3cret-password")).thenReturn("bcrypt-hash");

        initializer.run(args);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        User admin = captor.getValue();
        assertThat(admin.getEmail()).isEqualTo("admin@example.com");
        assertThat(admin.getPasswordHash()).isEqualTo("bcrypt-hash");
        assertThat(admin.getRole()).isEqualTo(UserRole.SUPER_ADMIN);
        assertThat(admin.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(admin.isEmailVerified()).isTrue();
        assertThat(admin.getFailedLoginAttempts()).isZero();
        assertThat(admin.getFirstName()).isEqualTo("Super");
    }
}
