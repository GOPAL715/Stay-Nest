/**
 * apiFetch — JWT-interceptor fetch wrapper.
 *
 * API base URL is read from VITE_API_BASE_URL in .env so no proxy is needed.
 * All relative /api paths are prefixed with the base URL automatically.
 */

import {
  getAccessToken,
  setAccessToken,
  clearTokens,
} from '../utils/tokenStorage';
import { CSRF_HEADER_NAME, getCsrfToken, csrfHeaders } from '../utils/csrf';

// ─── Base URL ─────────────────────────────────────────────────────────────────

const API_BASE_URL = import.meta.env.VITE_API_BASE_URL as string ?? '';

/** Resolve a path like /api/v1/auth/login → {API_BASE_URL}/api/v1/auth/login */
function resolveUrl(url: string): string {
  if (url.startsWith('http://') || url.startsWith('https://')) return url;
  return `${API_BASE_URL}${url}`;
}

// ─── CSRF-protected endpoints ─────────────────────────────────────────────────

/**
 * Endpoints authenticated purely by the ambient refresh cookie, and therefore
 * CSRF-protected by the server. These are the ONLY requests that carry the
 * `X-XSRF-TOKEN` header — every other endpoint is authenticated by a bearer
 * JWT, which a browser cannot attach automatically, so a CSRF header there
 * would be noise.
 */
const CSRF_PROTECTED_PATHS = ['/api/v1/auth/refresh', '/api/v1/auth/logout'];

function requiresCsrf(url: string): boolean {
  return CSRF_PROTECTED_PATHS.some((path) => url.includes(path));
}

// ─── Types ────────────────────────────────────────────────────────────────────

interface RefreshResponse {
  success: boolean;
  data: {
    // The refresh token is intentionally absent: it is an HttpOnly cookie the
    // browser attaches by itself and JavaScript can never read.
    accessToken: string;
  };
}

// ─── Refresh (single-flight) ──────────────────────────────────────────────────

/**
 * The in-flight refresh promise, if any.
 *
 * When several requests receive a 401 at once (a page load that fans out, a
 * dashboard mounting several widgets), they must not each trigger their own
 * refresh. Every caller awaits this same promise, so exactly one HTTP request is
 * made and all of them retry with the resulting token.
 *
 * Without this, N parallel 401s produce N refreshes. Because the server rotates
 * refresh tokens, the first would succeed and the rest would be treated as token
 * REUSE — which correctly revokes the whole family and logs the user out.
 */
let refreshInFlight: Promise<boolean> | null = null;

/** True while a refresh is running, so we never recurse into another one. */
let isRefreshing = false;

/**
 * Performs at most one concurrent refresh.
 *
 * @returns true when a new access token is available
 */
async function refreshAccessToken(): Promise<boolean> {
  // Join a refresh already in progress instead of starting another.
  //
  // This check MUST come before the isRefreshing guard: callers that arrive
  // while a refresh is running need to WAIT for the new token, not bail out
  // with false and surface their own stale 401 to the user.
  if (refreshInFlight) {
    return refreshInFlight;
  }

  if (isRefreshing) {
    // This request IS the refresh call; it must never refresh itself again.
    return false;
  }

  isRefreshing = true;
  const refreshPromise = (async () => {
    try {
      // The token comes from a cookie, so the header may need bootstrapping
      // first. Read it synchronously when it is already there, so the common
      // case costs no extra round trip.
      const csrf = getCsrfToken() ? { [CSRF_HEADER_NAME]: getCsrfToken() as string } : await csrfHeaders();

      const response = await fetch(resolveUrl('/api/v1/auth/refresh'), {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', ...csrf },
        // The refresh token is an HttpOnly cookie; the browser attaches it.
        // `credentials: 'include'` is required for a cross-origin cookie.
        credentials: 'include',
      });

      // 401 = no/invalid/replayed session. 403 = the CSRF check failed. Both
      // mean this browser cannot hold a session, so local state is dropped in
      // either case rather than retrying.
      if (!response.ok) {
        clearTokens();
        return false;
      }

      const json = (await response.json()) as RefreshResponse;
      if (!json.success || !json.data?.accessToken) {
        clearTokens();
        return false;
      }

      // ONLY the access token is kept, in memory. The rotated refresh token
      // arrived as a Set-Cookie the browser stored HttpOnly; there is nothing
      // for JavaScript to read or persist.
      setAccessToken(json.data.accessToken);
      return true;
    } catch {
      // Network failure: treat as "cannot refresh" and drop local auth state.
      clearTokens();
      return false;
    } finally {
      isRefreshing = false;
    }
  })();

  // Publish the shared promise only after it exists, so concurrent callers can
  // join it. It is cleared once settled, letting a later 401 start a new attempt.
  refreshInFlight = refreshPromise;
  try {
    return await refreshPromise;
  } finally {
    refreshInFlight = null;
  }
}

// ─── Fetch wrapper ────────────────────────────────────────────────────────────

export async function apiFetch(
  url: string,
  options: RequestInit = {},
): Promise<Response> {
  const token = getAccessToken();
  const fullUrl = resolveUrl(url);

  const headers = new Headers(options.headers);
  headers.set('Content-Type', headers.get('Content-Type') ?? 'application/json');
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  // Only the cookie-authenticated endpoints need the double-submit header.
  // Scoped deliberately: attaching it everywhere would teach the codebase that
  // CSRF headers are boilerplate rather than a contract with those two routes.
  if (requiresCsrf(url)) {
    const csrf = getCsrfToken() ? { [CSRF_HEADER_NAME]: getCsrfToken() as string } : await csrfHeaders();
    if (csrf[CSRF_HEADER_NAME]) headers.set(CSRF_HEADER_NAME, csrf[CSRF_HEADER_NAME]);
  }

  // Cookies must ride along on every call: the auth endpoints read the refresh
  // cookie, and SameSite=None requires an explicit credentialed request.
  const response = await fetch(fullUrl, {
    ...options,
    headers,
    credentials: options.credentials ?? 'include',
  });

  if (response.status !== 401) {
    return response;
  }

  // Never attempt to refresh the refresh endpoint itself — that would recurse.
  if (url.includes('/api/v1/auth/refresh')) {
    clearTokens();
    return response;
  }

  const refreshed = await refreshAccessToken();
  if (!refreshed) {
    return response;
  }

  // Retry exactly once with the new token.
  const retryHeaders = new Headers(options.headers);
  retryHeaders.set('Content-Type', retryHeaders.get('Content-Type') ?? 'application/json');
  retryHeaders.set('Authorization', `Bearer ${getAccessToken()}`);
  // The retried request may itself be CSRF-protected, and its token could have
  // been rotated by the refresh that just succeeded, so re-read the cookie.
  if (requiresCsrf(url)) {
    const retryCsrf = getCsrfToken() ? { [CSRF_HEADER_NAME]: getCsrfToken() as string } : await csrfHeaders();
    if (retryCsrf[CSRF_HEADER_NAME]) retryHeaders.set(CSRF_HEADER_NAME, retryCsrf[CSRF_HEADER_NAME]);
  }

  return fetch(fullUrl, {
    ...options,
    headers: retryHeaders,
    credentials: options.credentials ?? 'include',
  });
}

// ─── Convenience helpers ──────────────────────────────────────────────────────

export async function apiGet<T>(url: string, options?: RequestInit): Promise<T> {
  const res = await apiFetch(url, { ...options, method: 'GET' });
  if (!res.ok) throw new Error(`GET ${url} failed with status ${res.status}`);
  return res.json() as Promise<T>;
}

export async function apiPost<T>(url: string, body?: unknown, options?: RequestInit): Promise<T> {
  const res = await apiFetch(url, {
    ...options,
    method: 'POST',
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (!res.ok) throw new Error(`POST ${url} failed with status ${res.status}`);
  return res.json() as Promise<T>;
}

export async function apiPut<T>(url: string, body?: unknown, options?: RequestInit): Promise<T> {
  const res = await apiFetch(url, {
    ...options,
    method: 'PUT',
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (!res.ok) throw new Error(`PUT ${url} failed with status ${res.status}`);
  return res.json() as Promise<T>;
}

export async function apiPatch<T>(url: string, body?: unknown, options?: RequestInit): Promise<T> {
  const res = await apiFetch(url, {
    ...options,
    method: 'PATCH',
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (!res.ok) throw new Error(`PATCH ${url} failed with status ${res.status}`);
  return res.json() as Promise<T>;
}

export async function apiDelete<T = void>(url: string, options?: RequestInit): Promise<T> {
  const res = await apiFetch(url, { ...options, method: 'DELETE' });
  if (!res.ok) throw new Error(`DELETE ${url} failed with status ${res.status}`);
  if (res.status === 204) return undefined as T;
  return res.json() as Promise<T>;
}
