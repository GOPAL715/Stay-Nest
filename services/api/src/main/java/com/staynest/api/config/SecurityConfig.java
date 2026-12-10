package com.staynest.api.config;

import com.staynest.api.security.JwtAuthenticationFilter;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.cors.CorsConfigurationSource;

import static org.springframework.security.config.Customizer.withDefaults;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final UserDetailsService userDetailsService;
    private final CorsConfigurationSource corsConfigurationSource;

    /**
     * CSRF cookie name. Must stay in sync with the frontends' CSRF reader.
     * Deliberately different from the refresh cookie: they are unrelated
     * values with different exposure, and conflating them would either expose
     * the refresh token to JavaScript or break the double-submit check.
     */
    public static final String CSRF_COOKIE_NAME = "XSRF-TOKEN";

    /**
     * Same-site hardening variant: with the {@code __Host-} prefix browsers
     * only accept the cookie when it is set from the exact host over HTTPS
     * with {@code Path=/} and no {@code Domain} attribute — a sibling
     * subdomain therefore cannot plant ("toss") its own value. Enabled via
     * {@code app.auth.csrf-cookie.host-prefix} only for single-site
     * deployments (see {@link #csrfTokenRepository()}).
     */
    public static final String CSRF_COOKIE_NAME_HOST_PREFIXED = "__Host-XSRF-TOKEN";

    /** Header the SPA echoes the {@link #CSRF_COOKIE_NAME} value in. */
    public static final String CSRF_HEADER_NAME = "X-XSRF-TOKEN";

    private static final String CSRF_COOKIE_PATH = "/api/v1/auth";

    private final String csrfCookieSameSite;
    private final boolean csrfCookieSecure;
    private final boolean csrfCookieHostPrefix;

    public SecurityConfig(
            JwtAuthenticationFilter jwtAuthenticationFilter,
            UserDetailsService userDetailsService,
            CorsConfigurationSource corsConfigurationSource,
            @Value("${app.auth.csrf-cookie.same-site:None}") String csrfCookieSameSite,
            @Value("${app.auth.csrf-cookie.secure:true}") boolean csrfCookieSecure,
            @Value("${app.auth.csrf-cookie.host-prefix:false}") boolean csrfCookieHostPrefix) {
        this.jwtAuthenticationFilter = jwtAuthenticationFilter;
        this.userDetailsService = userDetailsService;
        this.corsConfigurationSource = corsConfigurationSource;
        this.csrfCookieSameSite = csrfCookieSameSite;
        this.csrfCookieSecure = csrfCookieSecure;
        this.csrfCookieHostPrefix = csrfCookieHostPrefix;
    }

    private static final String[] PUBLIC_GET_PATTERNS = {
            "/api/v1/properties",
            "/api/v1/properties/{id}",
            "/api/v1/amenities",
            "/api/v1/reviews/property/{id}"
    };

    private static final String[] PUBLIC_PATTERNS = {
            "/api/v1/auth/login",
            "/api/v1/auth/register",
            "/api/v1/auth/verify-otp",
            "/api/v1/auth/verify-email",
            "/api/v1/auth/resend-otp",
            "/api/v1/auth/forgot-password",
            "/api/v1/auth/reset-password",
            "/api/v1/auth/refresh",
            "/api/v1/auth/logout",
            "/api/v1/auth/csrf",
            "/api/v1/payments/webhook",
            "/v3/api-docs/**",
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/api/v1/docs/**",
            "/webjars/**",
            "/actuator/health",
            "/ws/**",
            "/ws/info/**"
    };

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                // CSRF is applied ONLY to the cookie-driven auth endpoints
                // (refresh / logout). HttpOnly does NOT prevent CSRF, and those
                // two endpoints authenticate purely via an ambient cookie, so
                // they need a token. Every other endpoint is authenticated with
                // a bearer JWT, which a browser cannot attach automatically, so
                // CSRF protection there would add a header requirement across
                // the whole API for no security benefit.
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfTokenRepository())
                        // Spring Security 6 defaults to XorCsrfTokenRequestAttributeHandler,
                        // which BREACH-masks the token as a request ATTRIBUTE for
                        // server-rendered HTML. The SPA never reads that attribute — it
                        // copies the raw XSRF-TOKEN cookie into the X-XSRF-TOKEN header.
                        // The XOR handler would then XOR-decode the header value and fail
                        // to match, so the plain handler is required for a cookie/header
                        // double-submit client. This is the documented Spring Security
                        // configuration for SPAs; it removes no protection, it only
                        // stops masking a value that is deliberately public in a cookie.
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        // Body-credential endpoints have no ambient cookie to
                        // abuse, so they are explicitly out of scope.
                        .ignoringRequestMatchers(
                                "/api/v1/auth/login",
                                "/api/v1/auth/register",
                                "/api/v1/auth/verify-otp",
                                "/api/v1/auth/verify-email",
                                "/api/v1/auth/resend-otp",
                                "/api/v1/auth/forgot-password",
                                "/api/v1/auth/reset-password")
                        .requireCsrfProtectionMatcher(
                                new OrRequestMatcher(
                                        PathPatternRequestMatcher.pathPattern("/api/v1/auth/refresh"),
                                        PathPatternRequestMatcher.pathPattern("/api/v1/auth/logout"))))
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC_PATTERNS).permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.GET,
                                PUBLIC_GET_PATTERNS).permitAll()
                        .anyRequest().authenticated()
                )
                .authenticationProvider(authenticationProvider())
                .headers(headers -> headers
                        // Defensive defaults that cannot break the SPA: the API
                        // serves JSON only, so frame/referrer/sniffing hardening
                        // is free. No CSP is set here because the frontends load
                        // Leaflet tiles and Razorpay from external origins and a
                        // guessed policy would break them; CSP is left to the
                        // hosting layer where the real origins are known.
                        .contentTypeOptions(withDefaults())
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(referrer -> referrer.policy(
                                ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .httpStrictTransportSecurity(hsts -> hsts
                                .includeSubDomains(true)
                                .maxAgeInSeconds(31536000)))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * Double-submit CSRF cookie repository.
     *
     * <h2>How the token flows</h2>
     * The server writes a random token to a <b>non-HttpOnly</b> {@code XSRF-TOKEN}
     * cookie. The SPA reads that cookie and echoes the value in the
     * {@code X-XSRF-TOKEN} header. Spring then requires header == cookie.
     *
     * <h2>Why this cookie is deliberately NOT HttpOnly</h2>
     * The double-submit pattern is only meaningful if the attacker cannot also
     * read the cookie. A cross-site attacker can cause the browser to SEND the
     * cookie, but (same-origin policy) cannot READ it — so it cannot set a
     * matching header. Marking the cookie HttpOnly would break that asymmetry:
     * the client could not read the token to echo it, and the endpoint would
     * become unusable. The CSRF token is not a credential — it authorises
     * nothing on its own; the HttpOnly refresh cookie remains the secret.
     *
     * <h2>Cookie attributes</h2>
     * {@code SameSite=None} is required for the same cross-site reason as the
     * refresh cookie (Vercel → Render), and browsers only accept {@code None}
     * together with {@code Secure}, so {@code Secure} is forced on in that case.
     * The cookie is scoped to {@code /api/v1/auth} — the only place it is used.
     *
     * <h2>Opt-in {@code __Host-} hardening (same-site deployments only)</h2>
     * Plain double-submit has one known gap: an attacker controlling a
     * sibling subdomain can plant a cookie for the parent domain with a
     * known token value ("cookie tossing") and then submit the matching
     * header. Setting {@code app.auth.csrf-cookie.host-prefix=true}
     * switches the cookie to {@code __Host-XSRF-TOKEN}; browsers then only
     * accept it when set over HTTPS from the exact host with
     * {@code Path=/} and no {@code Domain} attribute, which a subdomain
     * cannot satisfy. This REQUIRES a single-site deployment (frontends and
     * API under one registrable domain, HTTPS — localhost excepted) and the
     * SPAs built with {@code VITE_CSRF_COOKIE_NAME=__Host-XSRF-TOKEN}; on
     * the cross-site Vercel → Render topology it must stay off.
     */
    private CookieCsrfTokenRepository csrfTokenRepository() {
        CookieCsrfTokenRepository repository = CookieCsrfTokenRepository.withHttpOnlyFalse();
        repository.setCookieName(csrfCookieHostPrefix ? CSRF_COOKIE_NAME_HOST_PREFIXED : CSRF_COOKIE_NAME);
        repository.setHeaderName(CSRF_HEADER_NAME);
        // __Host- requires Path=/; the default keeps the narrow auth scope.
        repository.setCookiePath(csrfCookieHostPrefix ? "/" : CSRF_COOKIE_PATH);
        // Same rule as the refresh cookie: SameSite=None is only honoured by
        // browsers alongside Secure, so the two are kept consistent rather than
        // trusting configuration that could produce a rejected cookie.
        // __Host- additionally REQUIRES Secure unconditionally.
        boolean forceSecure = csrfCookieSecure || csrfCookieHostPrefix
                || "None".equalsIgnoreCase(csrfCookieSameSite);
        // Spring Security 7 removed setSecure/setCookieMaxAge: cookie
        // attributes now go through the ResponseCookie customizer. maxAge -1
        // keeps the cookie session-scoped, as before.
        repository.setCookieCustomizer(cookie -> cookie
                .sameSite(csrfCookieSameSite)
                .secure(forceSecure)
                .maxAge(-1));
        return repository;
    }

    @Bean
    public AuthenticationProvider authenticationProvider() {
        // Spring Security 7: user details service is a constructor argument.
        DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
        provider.setPasswordEncoder(passwordEncoder());
        return provider;
    }

    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config) throws Exception {
        return config.getAuthenticationManager();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }
}