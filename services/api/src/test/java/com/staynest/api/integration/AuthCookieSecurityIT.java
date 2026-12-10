package com.staynest.api.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.staynest.api.entity.User;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.repository.RefreshTokenRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.security.RefreshTokenCookieService;
import com.staynest.api.security.RefreshTokenHasher;
import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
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
 * Phase 3.1 — proves the HTTP-level authentication-security contract: the
 * refresh token travels ONLY in an HttpOnly cookie, and refresh/logout are
 * genuinely protected by the double-submit CSRF token.
 *
 * <p>Runs against a REAL PostgreSQL server with the real Liquibase schema, so
 * rotation and reuse detection behave as they do in production rather than
 * against a mocked repository.
 *
 * <p>The CSRF checks are driven through genuine headers and cookies rather than
 * Spring Security's {@code csrf()} test post-processor. That helper bypasses
 * the token repository entirely, so using it would assert nothing about the
 * double-submit behaviour the frontends actually depend on.
 */
@AutoConfigureMockMvc
class AuthCookieSecurityIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "auth_cookie_security");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private UserRepository userRepository;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private RefreshTokenHasher refreshTokenHasher;
    @Autowired private RefreshTokenCookieService refreshTokenCookieService;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private org.springframework.security.crypto.password.PasswordEncoder passwordEncoder;

    private static final String PASSWORD = "Str0ngPassword!";
    private static final String REFRESH_COOKIE = RefreshTokenCookieService.COOKIE_NAME;
    private static final String CSRF_COOKIE = "XSRF-TOKEN";
    private static final String CSRF_HEADER = "X-XSRF-TOKEN";

    private String email;
    private UUID userId;

    @BeforeEach
    void setUp() {
        email = "cookie-user-" + UUID.randomUUID() + "@staynest.test";
        transactionTemplate.executeWithoutResult(s -> refreshTokenRepository.deleteAll());

        User user = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email(email)
                .passwordHash(passwordEncoder.encode(PASSWORD))
                .firstName("Cookie").lastName("User")
                .role(UserRole.GUEST).status(UserStatus.ACTIVE)
                .emailVerified(true).failedLoginAttempts(0).build()));
        this.userId = user.getId();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** Perform a real login and return the raw refresh token from the Set-Cookie. */
    private String loginAndCaptureRefreshCookie() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk())
                .andReturn();
        return refreshCookieValue(result);
    }

    private String refreshCookieValue(MvcResult result) {
        Cookie cookie = result.getResponse().getCookie(REFRESH_COOKIE);
        assertThat(cookie).as("refresh cookie must be set").isNotNull();
        return cookie.getValue();
    }

    /** Fetch a fresh CSRF token the same way a browser would. */
    private String fetchCsrfToken() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/auth/csrf"))
                .andExpect(status().isOk())
                .andReturn();
        Cookie cookie = result.getResponse().getCookie(CSRF_COOKIE);
        assertThat(cookie).as("CSRF cookie must be issued").isNotNull();
        return cookie.getValue();
    }

    private Cookie csrfCookie(String value) {
        return new Cookie(CSRF_COOKIE, value);
    }

    private Cookie refreshCookie(String value) {
        return new Cookie(REFRESH_COOKIE, value);
    }

    private boolean isRevoked(String rawToken) {
        return refreshTokenRepository
                .findByTokenHash(refreshTokenHasher.hash(rawToken)).orElseThrow().isRevoked();
    }

    // ── 1–3: login contract ────────────────────────────────────────────────────

    @Test
    @DisplayName("login response contains no refresh token and sets an HttpOnly cookie")
    void loginSetsHttpOnlyCookieAndNoTokenInBody() throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("email", email, "password", PASSWORD))))
                .andExpect(status().isOk())
                // The JSON body must not carry a refresh token anywhere.
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.data.user.email").value(email))
                .andReturn();

        // Belt and braces: the raw value that was just issued must not appear
        // in the body it was issued alongside.
        String raw = refreshCookieValue(result);
        assertThat(result.getResponse().getContentAsString())
                .as("issued token must not appear in the login body")
                .doesNotContain(raw);

        Cookie cookie = result.getResponse().getCookie(REFRESH_COOKIE);
        assertThat(cookie.isHttpOnly())
                .as("refresh cookie must be HttpOnly so JavaScript cannot read it").isTrue();
        assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
        assertThat(cookie.getMaxAge()).as("cookie lives for the token lifetime").isPositive();
    }

    @Test
    @DisplayName("GET /auth/csrf issues a readable, non-HttpOnly CSRF cookie")
    void csrfEndpointIssuesReadableCookie() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/auth/csrf"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.headerName").value(CSRF_HEADER))
                .andReturn();

        Cookie cookie = result.getResponse().getCookie(CSRF_COOKIE);
        assertThat(cookie).isNotNull();
        // Deliberately readable: the double-submit pattern depends on the client
        // being able to read it and echo it in the header.
        assertThat(cookie.isHttpOnly())
                .as("CSRF cookie must be readable so the SPA can echo it").isFalse();
        // The returned value must match the cookie, or the header never could.
        assertThat(objectMapper.readTree(result.getResponse().getContentAsString())
                .at("/data/token").asText()).isEqualTo(cookie.getValue());
    }

    @Test
    @DisplayName("the CSRF cookie is a different value from the refresh cookie")
    void csrfTokenIsNotTheRefreshToken() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        // Conflating them would either expose the refresh token to JavaScript
        // or break the double-submit comparison. They must be unrelated values.
        assertThat(csrf).isNotEqualTo(raw);
        assertThat(CSRF_COOKIE).isNotEqualTo(REFRESH_COOKIE);
    }

    // ── 4–5: refresh contract ──────────────────────────────────────────────────

    @Test
    @DisplayName("refresh with a valid cookie and CSRF pair succeeds and rotates the cookie")
    void refreshSucceedsWithCookieAndCsrf() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        MvcResult result = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.refreshToken").doesNotExist())
                .andExpect(jsonPath("$.data.accessToken").isNotEmpty())
                .andReturn();

        String body = result.getResponse().getContentAsString();
        Cookie rotated = result.getResponse().getCookie(REFRESH_COOKIE);

        assertThat(rotated).as("refresh must rotate the cookie").isNotNull();
        assertThat(rotated.getValue()).as("rotation must issue a different token")
                .isNotEqualTo(raw);
        assertThat(rotated.isHttpOnly()).isTrue();
        // 4/12: the raw token never appears in the refresh JSON.
        assertThat(body).doesNotContain(raw).doesNotContain(rotated.getValue());

        // The presented token is now revoked server-side.
        assertThat(isRevoked(raw))
                .as("rotation must revoke the previous token").isTrue();
    }

    // ── 6–8: refresh rejection paths ───────────────────────────────────────────

    @Test
    @DisplayName("refresh without the CSRF header is rejected")
    void refreshWithoutCsrfHeaderIsRejected() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // The session must be untouched by a rejected request.
        assertThat(isRevoked(raw))
                .as("a CSRF-rejected refresh must not consume the session").isFalse();
    }

    @Test
    @DisplayName("refresh with a header that does not match the cookie is rejected")
    void refreshWithMismatchedCsrfTokenIsRejected() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        // This is the real attack shape: the browser sends the genuine cookie,
        // but the cross-site page supplies a header of its own choosing. The
        // two must match, so this fails.
        //
        // Note that a request supplying a CONSISTENT cookie/header pair of its
        // own is not an attack — the double-submit contract is precisely
        // "these two values agree", and an attacker who can already set
        // arbitrary cookies and headers on the request is not the threat this
        // defence addresses (see the cookie-tossing caveat in the README).
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, "attacker-controlled")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("refresh with a header but no CSRF cookie is rejected")
    void refreshWithHeaderButNoCookieIsRejected() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        // A cross-site attacker can force a header but not read the cookie to
        // match it, so header-only must fail.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("refresh without a refresh cookie is rejected even with valid CSRF")
    void refreshWithoutRefreshCookieIsRejected() throws Exception {
        String csrf = fetchCsrfToken();

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("refresh with a revoked cookie is rejected (reuse detection)")
    void refreshWithRevokedCookieIsRejected() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        // Rotate once so the original token becomes revoked.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("refresh with an expired cookie is rejected and never echoes the token")
    void refreshWithExpiredCookieIsRejected() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        jdbcTemplate.update("UPDATE refresh_tokens SET expiry = now() - interval '1 day' "
                + "WHERE token_hash = ?", refreshTokenHasher.hash(raw));

        MvcResult result = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andReturn();

        // 13: error responses must not leak the presented token or its hash.
        assertThat(result.getResponse().getContentAsString())
                .doesNotContain(raw)
                .doesNotContain(refreshTokenHasher.hash(raw));
    }

    // ── 9–11: logout contract ──────────────────────────────────────────────────

    @Test
    @DisplayName("logout with valid CSRF clears the cookie and revokes the session")
    void logoutWithCsrfClearsCookieAndRevokesSession() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        MvcResult result = mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();

        Cookie cleared = result.getResponse().getCookie(REFRESH_COOKIE);
        assertThat(cleared).as("logout must expire the refresh cookie").isNotNull();
        assertThat(cleared.getMaxAge()).as("cookie must be expired immediately").isZero();
        assertThat(cleared.getValue()).isEmpty();

        // The session must be dead, not merely un-sent.
        assertThat(isRevoked(raw))
                .as("logout must revoke the refresh session server-side").isTrue();

        // And a revoked session cannot mint another access token.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("logout without the CSRF header is rejected")
    void logoutWithoutCsrfHeaderIsRejected() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden());

        // A rejected logout must not have revoked anything.
        assertThat(isRevoked(raw))
                .as("a CSRF-rejected logout must not revoke the session").isFalse();
    }

    @Test
    @DisplayName("logout stays idempotent when no session is presented")
    void logoutIsIdempotentWithoutASession() throws Exception {
        String csrf = fetchCsrfToken();

        // No refresh cookie: the desired end state already holds, so this is a
        // success rather than an error.
        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk());
    }

    // ── 12–13: no leak anywhere ────────────────────────────────────────────────

    @Test
    @DisplayName("no response on any auth path contains a refresh token")
    void noAuthResponseEverCarriesTheRefreshToken() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        // Successful refresh.
        MvcResult ok = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(ok.getResponse().getContentAsString()).doesNotContain(raw);

        // Rejected refresh.
        MvcResult forbidden = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andReturn();
        assertThat(forbidden.getResponse().getContentAsString())
                .doesNotContain(raw)
                .doesNotContain("tokenHash")
                .doesNotContain("familyId");

        // Logout body.
        MvcResult logout = mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(refreshCookie(raw), csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(logout.getResponse().getContentAsString()).doesNotContain(raw);
    }

    @Test
    @DisplayName("a JSON body cannot be used to present a refresh token")
    void refreshTokenInARequestBodyIsIgnored() throws Exception {
        String raw = loginAndCaptureRefreshCookie();
        String csrf = fetchCsrfToken();

        // The old body fallback is gone: even with a perfectly valid token in
        // the body, no cookie means no session. This is what stops the
        // credential from being recoverable by JavaScript.
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(csrfCookie(csrf))
                        .header(CSRF_HEADER, csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                Map.of("refreshToken", raw))))
                .andExpect(status().isUnauthorized());
    }
}
