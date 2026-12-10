package com.staynest.api.service;

import com.staynest.api.dto.request.UpdateProfileRequest;
import com.staynest.api.dto.response.UserResponse;
import com.staynest.api.entity.User;
import com.staynest.api.exception.ResourceNotFoundException;
import com.staynest.api.mapper.UserMapper;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.impl.UserServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * UserServiceImpl had no tests (JaCoCo: 13/14 lines missed).
 */
@ExtendWith(MockitoExtension.class)
class UserServiceImplTest {

    @Mock private UserRepository userRepository;
    @Mock private UserMapper userMapper;

    @InjectMocks
    private UserServiceImpl service;

    private User user() {
        User u = User.builder()
                .email("gita@example.com").firstName("Gita").lastName("Guest")
                .phone("9999999999").build();
        u.setId(UUID.randomUUID());
        return u;
    }

    @Test
    void getProfileReturnsMappedUser() {
        User user = user();
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(userMapper.toUserResponse(user))
                .thenReturn(UserResponse.builder().id(user.getId()).firstName("Gita").build());

        UserResponse response = service.getProfile(user.getId());

        assertThat(response.getFirstName()).isEqualTo("Gita");
    }

    @Test
    void getProfileUnknownUserThrowsNotFound() {
        when(userRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.getProfile(UUID.randomUUID()));
        verify(userMapper, never()).toUserResponse(any());
    }

    @Test
    void updateProfileAppliesFieldsAndSaves() {
        User user = user();
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(userMapper.toUserResponse(user)).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            return UserResponse.builder().id(u.getId()).firstName(u.getFirstName())
                    .lastName(u.getLastName()).phone(u.getPhone()).build();
        });
        UpdateProfileRequest request = UpdateProfileRequest.builder()
                .firstName("Gitanjali").lastName("Sharma").phone("8888888888")
                .profilePictureUrl("https://img.example.com/me.png")
                .build();

        UserResponse response = service.updateProfile(user.getId(), request);

        assertThat(user.getFirstName()).isEqualTo("Gitanjali");
        assertThat(response.getFirstName()).isEqualTo("Gitanjali");
        assertThat(response.getPhone()).isEqualTo("8888888888");
        verify(userRepository).save(user);
    }

    @Test
    void updateProfileUnknownUserThrowsAndNeverSaves() {
        when(userRepository.findById(any())).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.updateProfile(
                UUID.randomUUID(), UpdateProfileRequest.builder().firstName("X").build()));
        verify(userRepository, never()).save(any());
    }
}
