package com.staynest.api.security;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Issues and clears the refresh-token cookie.
 *
 * <h2>Why the refresh token lives in an HttpOnly cookie</h2>
 * The refresh token is a long-lived bearer credential. When it is readable by
 * JavaScript (as it was, in {@code localStorage}) any XSS anywhere on the
 * origin can exfiltrate a 7-day session. {@code HttpOnly} removes it from the
 * JavaScript reach entirely.
 *
 * <h2>SameSite choice</h2>
 * The customer and admin apps are served from a different origin to the API
 * (Vercel → Render), so the cookie is cross-site and {@code SameSite=None} is
 * required for it to be sent at all. Browsers only accept
 * {@code SameSite=None} together with {@code Secure}, so {@code Secure} is
 * enabled whenever {@code None} is used — {@code None} without {@code Secure}
 * is rejected by browsers and would be a security hole if it were not.
 *
 * <p>For same-site deployments (single host) set
 * {@code app.auth.refresh-cookie.same-site=Lax} for a tighter posture, and
 * {@code Secure} stays on in production.
 */
@Component
public class RefreshTokenCookieService {

    public static final String COOKIE_NAME = "staynest_refresh";

    private final String sameSite;
    private final boolean secure;
    private final long maxAgeSeconds;

    public RefreshTokenCookieService(
            @Value("${app.auth.refresh-cookie.same-site:None}") String sameSite,
            @Value("${app.auth.refresh-cookie.secure:true}") boolean secure,
            @Value("${jwt.refresh-token-expiry-ms:604800000}") long maxAgeMillis) {
        this.sameSite = sameSite;
        // SameSite=None is only honoured by browsers alongside Secure, so the
        // two flags are kept consistent rather than trusting configuration.
        this.secure = secure || "None".equalsIgnoreCase(sameSite);
        this.maxAgeSeconds = maxAgeMillis / 1000;
    }

    public void write(HttpServletResponse response, String rawToken) {
        Cookie cookie = new Cookie(COOKIE_NAME, rawToken);
        cookie.setHttpOnly(true);          // never exposed to JavaScript
        cookie.setSecure(secure);
        cookie.setPath("/api/v1/auth");    // narrowest useful scope
        cookie.setMaxAge((int) maxAgeSeconds);
        cookie.setAttribute("SameSite", sameSite);
        response.addCookie(cookie);
    }

    /** Reads the presented token from the cookie, or null when absent. */
    public String read(HttpServletRequest request) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (COOKIE_NAME.equals(cookie.getName()) && cookie.getValue() != null
                    && !cookie.getValue().isBlank()) {
                return cookie.getValue();
            }
        }
        return null;
    }

    /** Expires the cookie in the browser. */
    public void clear(HttpServletResponse response) {
        Cookie cookie = new Cookie(COOKIE_NAME, "");
        cookie.setHttpOnly(true);
        cookie.setSecure(secure);
        cookie.setPath("/api/v1/auth");
        cookie.setMaxAge(0);               // immediate expiry
        cookie.setAttribute("SameSite", sameSite);
        response.addCookie(cookie);
    }
}
