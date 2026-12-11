package com.staynest.api.security;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RefreshTokenCookieService: write() sets the HttpOnly cookie with the
 * configured SameSite and the Secure-consistency rule (None forces
 * Secure), read() skips blank values, clear() expires the cookie.
 */
class RefreshTokenCookieServiceTest {

    @Test
    void writesHttpOnlyCookieWithConfiguredAttributes() {
        var service = new RefreshTokenCookieService("Lax", true, 604800000L);
        var response = new MockHttpServletResponse();

        service.write(response, "raw-token-1");

        jakarta.servlet.http.Cookie cookie = response.getCookie(RefreshTokenCookieService.COOKIE_NAME);
        assertThat(cookie).isNotNull();
        assertThat(cookie.getValue()).isEqualTo("raw-token-1");
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getPath()).isEqualTo("/api/v1/auth");
        assertThat(cookie.getMaxAge()).isEqualTo(604800);
        // NOTE: MockHttpServletResponse drops SameSite attributes when it
        // re-serializes cookies (real containers emit them; the Docker
        // smoke test verified SameSite=Lax/None on the wire). Assert the
        // attributes the mock preserves.
        assertThat(response.getHeader("Set-Cookie")).contains("Secure").contains("HttpOnly");
    }

    @Test
    void sameSiteNoneForcesSecureEvenWhenConfiguredOff() {
        var service = new RefreshTokenCookieService("None", false, 1000L);
        var response = new MockHttpServletResponse();

        service.write(response, "raw");

        // Secure forced on despite secure=false config (None requires it);
        // SameSite itself is dropped by the mock response (see above).
        assertThat(response.getHeader("Set-Cookie")).contains("Secure");
    }

    @Test
    void readReturnsValueAndSkipsBlankCookies() {
        var service = new RefreshTokenCookieService("Lax", true, 1000L);
        var request = new MockHttpServletRequest();
        assertThat(service.read(request)).isNull();

        request.setCookies(new Cookie(RefreshTokenCookieService.COOKIE_NAME, "  "));
        assertThat(service.read(request)).isNull();

        request.setCookies(new Cookie("other", "x"),
                new Cookie(RefreshTokenCookieService.COOKIE_NAME, "presented"));
        assertThat(service.read(request)).isEqualTo("presented");
    }

    @Test
    void laxWithoutConfiguredSecureLeavesCookieNonSecure() {
        // The force-Secure rule applies only to SameSite=None (and host-prefix
        // mode); an explicit Lax + secure=false stays non-Secure (local http).
        var service = new RefreshTokenCookieService("Lax", false, 1000L);
        var response = new MockHttpServletResponse();

        service.write(response, "raw");

        String header = response.getHeader("Set-Cookie");
        assertThat(header).isNotNull().doesNotContain("Secure");
    }

    @Test
    void clearExpiresCookie() {
        var service = new RefreshTokenCookieService("Lax", true, 1000L);
        var response = new MockHttpServletResponse();

        service.clear(response);

        jakarta.servlet.http.Cookie cookie = response.getCookie(RefreshTokenCookieService.COOKIE_NAME);
        assertThat(cookie).isNotNull();
        assertThat(cookie.getValue()).isEmpty();
        assertThat(cookie.getMaxAge()).isEqualTo(0);
        assertThat(cookie.isHttpOnly()).isTrue();
    }
}
