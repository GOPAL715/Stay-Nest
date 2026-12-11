package com.staynest.api.security;

import com.staynest.api.entity.User;
import com.staynest.api.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.core.userdetails.UsernameNotFoundException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * UserDetailsServiceImpl is a thin find-or-throw adapter, but its
 * not-found branch is what the JWT filter's catch-and-continue path
 * relies on — pinned here directly.
 */
class UserDetailsServiceImplTest {

    private final UserRepository userRepository = Mockito.mock(UserRepository.class);
    private final UserDetailsServiceImpl service = new UserDetailsServiceImpl(userRepository);

    @Test
    void loadsExistingUser() {
        User user = User.builder().email("gita@example.com").passwordHash("hash").build();
        Mockito.when(userRepository.findByEmail("gita@example.com")).thenReturn(Optional.of(user));

        assertThat(service.loadUserByUsername("gita@example.com")).isSameAs(user);
    }

    @Test
    void unknownEmailThrowsUsernameNotFound() {
        Mockito.when(userRepository.findByEmail("ghost@example.com")).thenReturn(Optional.empty());

        UsernameNotFoundException ex = assertThrows(UsernameNotFoundException.class,
                () -> service.loadUserByUsername("ghost@example.com"));
        assertThat(ex.getMessage()).contains("ghost@example.com");
    }
}
