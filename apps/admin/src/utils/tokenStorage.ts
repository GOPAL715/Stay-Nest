/**
 * Token storage helpers.
 *
 * Session security model (Phase 3 / 3.1):
 * - The ACCESS token is held in a module-level variable only — never written to
 *   localStorage or sessionStorage. It disappears when the tab closes, so an XSS
 *   payload that runs at an arbitrary later time finds nothing to steal, and a
 *   persistent store is never left behind for other scripts on the origin.
 * - The REFRESH token is an HttpOnly cookie set by the server and is NEVER
 *   returned in any JSON response. JavaScript cannot read it, which is the
 *   whole point: it used to live in localStorage, where any XSS could
 *   exfiltrate a long-lived credential.
 *
 * Because the access token is not persisted, a page reload starts
 * unauthenticated and the AuthProvider immediately calls POST /auth/refresh;
 * the browser attaches the cookie and the server replies with a new access
 * token. That single round trip on startup is the deliberate trade for removing
 * durable token storage.
 *
 * There is deliberately NO refresh-token accessor here any more. The previous
 * `getRefreshToken`/`setRefreshToken`/`clearRefreshToken` were no-ops that
 * existed only as a migration marker; keeping them invites a future caller to
 * believe JavaScript can read the token. Their absence is the guarantee.
 */

// ─── In-memory access token ───────────────────────────────────────────────────

let _accessToken: string | null = null;

/** Return the current in-memory access token, or null if not set. */
export function getAccessToken(): string | null {
  return _accessToken;
}

/** Store the access token in memory. */
export function setAccessToken(token: string): void {
  _accessToken = token;
}

/** Clear the in-memory access token. */
export function clearAccessToken(): void {
  _accessToken = null;
}

// ─── Combined helpers ─────────────────────────────────────────────────────────

/**
 * Record a newly issued access token.
 *
 * The refresh token is NOT a parameter: the server delivers it as an HttpOnly
 * cookie, so there is nothing for this function to store.
 */
export function setTokens(accessToken: string): void {
  setAccessToken(accessToken);
}

/** Clear the in-memory access token (logout). */
export function clearTokens(): void {
  clearAccessToken();
}

/** Return true if the user is currently authenticated (has an access token in memory). */
export function isAuthenticated(): boolean {
  return _accessToken !== null;
}
