/**
 * csrf — the double-submit CSRF token used by /auth/refresh and /auth/logout.
 *
 * ## Why this exists
 *
 * Those two endpoints are authenticated purely by the ambient HttpOnly refresh
 * cookie, so they are the only ones a third-party site could trigger against a
 * logged-in browser. `HttpOnly` does not prevent that — the browser still
 * attaches the cookie to a cross-site request. The defence is the double-submit
 * pattern: the server sets a SECOND cookie, `XSRF-TOKEN`, and requires the
 * request to echo its value in the `X-XSRF-TOKEN` header.
 *
 * A cross-site attacker can make the browser SEND cookies but the same-origin
 * policy stops it READING them, so it cannot set a matching header. That
 * asymmetry is the entire protection, and it is why this cookie is readable by
 * JavaScript while the refresh cookie is not.
 *
 * ## Why the bootstrap request exists
 *
 * Spring Security only materialises the CSRF cookie when something resolves the
 * token, and with protection scoped to refresh/logout no other request does. A
 * cold page load would otherwise reach POST /auth/refresh with no CSRF cookie
 * and be rejected. `GET /auth/csrf` is called once to make the cookie exist
 * before it is needed. The token is not a secret — it grants nothing on its own.
 *
 * ## What this must never do
 *
 * Read or write the REFRESH token. That cookie is HttpOnly by design; touching
 * it from JavaScript would undo the entire model.
 */

/** Cookie the server sets. Must match `SecurityConfig.CSRF_COOKIE_NAME`. */
export const CSRF_COOKIE_NAME = 'XSRF-TOKEN';

/** Header the token is echoed in. Must match `SecurityConfig.CSRF_HEADER_NAME`. */
export const CSRF_HEADER_NAME = 'X-XSRF-TOKEN';

const API_BASE_URL = import.meta.env.VITE_API_BASE_URL as string ?? '';

function resolveUrl(url: string): string {
  if (url.startsWith('http://') || url.startsWith('https://')) return url;
  return `${API_BASE_URL}${url}`;
}

/**
 * Read one cookie from `document.cookie`.
 *
 * The refresh cookie is HttpOnly and therefore invisible here by design; this
 * only ever sees the deliberately-readable CSRF cookie.
 */
function readCookie(name: string): string | null {
  if (typeof document === 'undefined' || !document.cookie) return null;
  for (const part of document.cookie.split(';')) {
    const separator = part.indexOf('=');
    if (separator === -1) continue;
    if (part.slice(0, separator).trim() === name) {
      const value = decodeURIComponent(part.slice(separator + 1).trim());
      if (value) return value;
    }
  }
  return null;
}

/** The current CSRF token, or null if the server has not issued one yet. */
export function getCsrfToken(): string | null {
  return readCookie(CSRF_COOKIE_NAME);
}

/**
 * Ensure a CSRF cookie exists, fetching one if needed.
 *
 * Single-flight: concurrent callers await the same request, mirroring the
 * refresh single-flight in apiFetch. A failure resolves to null rather than
 * throwing — the protected request will then be sent without the header and
 * rejected by the server, which is a correct and safe outcome. Swallowing it
 * here keeps an unreachable bootstrap from crashing an unrelated page render.
 */
let bootstrapInFlight: Promise<string | null> | null = null;

export async function ensureCsrfToken(): Promise<string | null> {
  const existing = getCsrfToken();
  if (existing) return existing;

  if (bootstrapInFlight) return bootstrapInFlight;

  bootstrapInFlight = (async () => {
    try {
      const response = await fetch(resolveUrl('/api/v1/auth/csrf'), {
        method: 'GET',
        headers: { Accept: 'application/json' },
        // The token arrives as a cookie, so this response must be credentialed.
        credentials: 'include',
      });
      if (!response.ok) return null;
      // Read the cookie back rather than trusting the response body, so the
      // header always carries exactly the value the server will compare against.
      return getCsrfToken();
    } catch {
      return null;
    } finally {
      bootstrapInFlight = null;
    }
  })();

  return bootstrapInFlight;
}

/**
 * Build the CSRF header for a request, bootstrapping the token if necessary.
 *
 * Returns an empty object when no token is available, so the request is sent
 * without the header and the server rejects it — a loud, correct failure rather
 * than a silently weakened one.
 */
export async function csrfHeaders(): Promise<Record<string, string>> {
  const token = await ensureCsrfToken();
  return token ? { [CSRF_HEADER_NAME]: token } : {};
}

/** Test seam: clears the single-flight state between test cases. */
export function __resetCsrfBootstrap(): void {
  bootstrapInFlight = null;
}
