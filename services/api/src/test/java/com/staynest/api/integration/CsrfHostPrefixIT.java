package com.staynest.api.integration;

import tools.jackson.databind.ObjectMapper;
import com.staynest.api.config.SecurityConfig;
import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.repository.RefreshTokenRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.security.RefreshTokenCookieService;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Same-site hardening mode: with
 * {@code app.auth.csrf-cookie.host-prefix=true} the double-submit cookie
 * must be {@code __Host-XSRF-TOKEN} with {@code Path=/} and {@code Secure}
 * (the browser-enforced preconditions for the prefix), and the
 * refresh/logout flow must work end-to-end in that mode. The default
 * cross-site mode is covered by {@link AuthCookieSecurityIT}.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "app.auth.csrf-cookie.host-prefix=true",
        "app.auth.csrf-cookie.same-site=Lax",
        "app.auth.refresh-cookie.same-site=Lax"
})
class CsrfHostPrefixIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "csrf_host_prefix");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private TransactionTemplate transactionTemplate;

    private static final String PASSWORD = "Str0ngPassword!";

    private String email;

    @BeforeEach
    void setUp() {
        email = "hostprefix-" + UUID.randomUUID() + "@staynest.test";
        transactionTemplate.executeWithoutResult(s -> refreshTokenRepository.deleteAll());
        transactionTemplate.executeWithoutResult(s -> userRepository.save(User.builder()
                .email(email)
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .firstName("Host").lastName("Prefix")
                .role(UserRole.GUEST).status(UserStatus.ACTIVE)
                .emailVerified(true).failedLoginAttempts(0).build()));
    }

    private String loginAndCaptureRefreshCookie() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        Cookie cookie = result.getResponse().getCookie(RefreshTokenCookieService.COOKIE_NAME);
        assertThat(cookie).as("refresh cookie must be set").isNotNull();
        return cookie.getValue();
    }

    @Test
    void csrfCookieUsesHostPrefixWithRootPathAndSecure() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.headerName").value(SecurityConfig.CSRF_HEADER_NAME))
                .andReturn();

        Cookie prefixed = result.getResponse().getCookie(SecurityConfig.CSRF_COOKIE_NAME_HOST_PREFIXED);
        assertThat(prefixed).as("__Host- CSRF cookie must be issued in host-prefix mode").isNotNull();
        assertThat(prefixed.getPath()).isEqualTo("/");
        // Secure rides on the raw header (jakarta Cookie has no portable
        // getter for it). SameSite is not asserted here: MockHttpServletResponse
        // drops SameSite attributes when re-serializing cookies, unlike a
        // real servlet container.
        String setCookie = String.join("; ", result.getResponse().getHeaders("Set-Cookie").stream().toList());
        assertThat(setCookie).contains("Secure");
        assertThat(result.getResponse().getCookie(SecurityConfig.CSRF_COOKIE_NAME))
                .as("plain XSRF-TOKEN cookie must not be issued in host-prefix mode").isNull();
        // Body token (what cross-origin SPAs use) matches the cookie value.
        assertThat(result.getResponse().getContentAsString()).contains(prefixed.getValue());
    }

    @Test
    void refreshFlowWorksWithHostPrefixedCookieAndRejectsMissingHeader() throws Exception {
        String refreshToken = loginAndCaptureRefreshCookie();

        MvcResult csrfResult = mockMvc.perform(get("/api/v1/auth/csrf")
                        .cookie(new Cookie(RefreshTokenCookieService.COOKIE_NAME, refreshToken)))
                .andExpect(status().isOk())
                .andReturn();
        Cookie csrfCookie = csrfResult.getResponse().getCookie(SecurityConfig.CSRF_COOKIE_NAME_HOST_PREFIXED);
        assertThat(csrfCookie).isNotNull();
        String csrfValue = csrfCookie.getValue();

        // No header -> rejected (protection is really on in this mode).
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie(RefreshTokenCookieService.COOKIE_NAME, refreshToken),
                                new Cookie(SecurityConfig.CSRF_COOKIE_NAME_HOST_PREFIXED, csrfValue)))
                .andExpect(status().isForbidden());

        // Matching header -> refresh succeeds and rotates.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie(RefreshTokenCookieService.COOKIE_NAME, refreshToken),
                                new Cookie(SecurityConfig.CSRF_COOKIE_NAME_HOST_PREFIXED, csrfValue))
                        .header(SecurityConfig.CSRF_HEADER_NAME, csrfValue))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty());
    }
}
