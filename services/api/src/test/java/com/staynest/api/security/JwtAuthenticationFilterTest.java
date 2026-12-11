package com.staynest.api.security;

import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * JwtAuthenticationFilter behaviour without a servlet container: header
 * passthrough rules, the catch-and-continue path for invalid tokens
 * (lines previously uncovered), and authentication population on a
 * valid token.
 */
class JwtAuthenticationFilterTest {

    private final JwtService jwtService = Mockito.mock(JwtService.class);
    private final UserDetailsService userDetailsService = Mockito.mock(UserDetailsService.class);
    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(jwtService, userDetailsService);
    private final FilterChain chain = Mockito.mock(FilterChain.class);

    @BeforeEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void resetContext() {
        SecurityContextHolder.clearContext();
    }

    private MockHttpServletRequest requestWithHeader(String value) {
        var request = new MockHttpServletRequest();
        if (value != null) {
            request.addHeader("Authorization", value);
        }
        return request;
    }

    @Test
    void noAuthorizationHeaderPassesThroughUnauthenticated() throws Exception {
        filter.doFilter(requestWithHeader(null), new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(jwtService, never()).extractUsername(any());
    }

    @Test
    void nonBearerSchemePassesThrough() throws Exception {
        filter.doFilter(requestWithHeader("Basic abc"), new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        verify(jwtService, never()).extractUsername(any());
    }

    @Test
    void invalidTokenIsSwallowedAndChainContinuesUnauthenticated() throws Exception {
        when(jwtService.extractUsername("bad-token")).thenThrow(new RuntimeException("JWT signature invalid"));

        // Must not throw: the filter logs and continues the chain.
        filter.doFilter(requestWithHeader("Bearer bad-token"), new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void validTokenPopulatesSecurityContext() throws Exception {
        User user = User.builder()
                .email("gita@example.com").passwordHash("hash")
                .firstName("Gita").lastName("Guest").role(UserRole.GUEST).build();
        user.setId(UUID.randomUUID());
        when(jwtService.extractUsername("good-token")).thenReturn("gita@example.com");
        when(userDetailsService.loadUserByUsername("gita@example.com")).thenReturn(user);
        when(jwtService.isTokenValid("good-token", user)).thenReturn(true);

        filter.doFilter(requestWithHeader("Bearer good-token"), new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
        var auth = SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getPrincipal()).isSameAs(user);
    }

    @Test
    void validTokenForUnknownUserDoesNotAuthenticate() throws Exception {
        when(jwtService.extractUsername("good-token")).thenReturn("ghost@example.com");
        when(userDetailsService.loadUserByUsername("ghost@example.com"))
                .thenThrow(new org.springframework.security.core.userdetails.UsernameNotFoundException("nope"));

        filter.doFilter(requestWithHeader("Bearer good-token"), new MockHttpServletResponse(), chain);

        verify(chain).doFilter(any(), any());
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
}
