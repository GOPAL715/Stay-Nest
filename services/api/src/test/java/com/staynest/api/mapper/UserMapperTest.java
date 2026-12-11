package com.staynest.api.mapper;

import com.staynest.api.dto.response.UserResponse;
import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Direct test of the MapStruct-generated UserMapperImpl — every service
 * test mocks this mapper, so its null guard and field mappings were
 * previously only exercised incidentally through ITs.
 */
class UserMapperTest {

    private final UserMapper mapper = new UserMapperImpl();

    @Test
    void nullUserMapsToNull() {
        assertThat(mapper.toUserResponse(null)).isNull();
    }

    @Test
    void mapsAllExposedFields() {
        Instant created = Instant.parse("2026-01-01T00:00:00Z");
        User user = User.builder()
                .email("gita@example.com")
                .passwordHash("must-not-leak")
                .firstName("Gita").lastName("Guest")
                .phone("9999999999")
                .profilePictureUrl("https://img.example.com/me.png")
                .role(UserRole.HOST)
                .status(UserStatus.ACTIVE)
                .emailVerified(true)
                .createdAt(created)
                .build();
        user.setId(UUID.randomUUID());

        UserResponse response = mapper.toUserResponse(user);

        assertThat(response.getId()).isEqualTo(user.getId());
        assertThat(response.getEmail()).isEqualTo("gita@example.com");
        assertThat(response.getFirstName()).isEqualTo("Gita");
        assertThat(response.getLastName()).isEqualTo("Guest");
        assertThat(response.getPhone()).isEqualTo("9999999999");
        assertThat(response.getProfilePictureUrl()).isEqualTo("https://img.example.com/me.png");
        assertThat(response.getRole()).isEqualTo(UserRole.HOST);
        assertThat(response.getStatus()).isEqualTo(UserStatus.ACTIVE);
        assertThat(response.isEmailVerified()).isTrue();
        assertThat(response.getCreatedAt()).isEqualTo(created);
    }
}
