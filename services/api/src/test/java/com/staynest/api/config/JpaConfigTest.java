package com.staynest.api.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * AuditorAware resolution: anonymous/absent authentication falls back to
 * "system" (what JPA auditing stamps for pre-auth writes), a UserDetails
 * principal contributes its username, and any other principal type falls
 * through to Authentication.getName().
 */
class JpaConfigTest {

    private final JpaConfig config = new JpaConfig();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void noAuthenticationAuditsAsSystem() {
        SecurityContextHolder.clearContext();
        assertThat(config.auditorAware().getCurrentAuditor()).contains("system");
    }

    @Test
    void userDetailsPrincipalAuditsAsUsername() {
        var principal = User.withUsername("gita@example.com").password("hash").authorities("ROLE_GUEST").build();
        var auth = new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities());
        SecurityContextHolder.getContext().setAuthentication(auth);

        assertThat(config.auditorAware().getCurrentAuditor()).contains("gita@example.com");
    }

    @Test
    void nonUserDetailsPrincipalAuditsAsAuthenticationName() {
        var auth = new UsernamePasswordAuthenticationToken("plain-string-principal", null, List.of());
        SecurityContextHolder.getContext().setAuthentication(auth);

        assertThat(config.auditorAware().getCurrentAuditor()).contains("plain-string-principal");
    }
}
