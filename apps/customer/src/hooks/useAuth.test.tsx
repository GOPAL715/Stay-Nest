import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import type { ReactNode } from 'react';
import { AuthProvider, useAuth } from './useAuth';
import { getAccessToken, clearTokens } from '../utils/tokenStorage';
import { CSRF_COOKIE_NAME, CSRF_HEADER_NAME, __resetCsrfBootstrap } from '../utils/csrf';

function wrapper({ children }: { children: ReactNode }) {
  return <AuthProvider>{children}</AuthProvider>;
}

const guestUser = {
  id: 'u1',
  email: 'guest@staynest.dev',
  firstName: 'Grace',
  lastName: 'Hopper',
  role: 'GUEST',
  status: 'ACTIVE',
  emailVerified: true,
};

function setCsrfCookie(value: string) {
  document.cookie = `${CSRF_COOKIE_NAME}=${value}`;
}

function clearCookies() {
  for (const part of document.cookie.split(';')) {
    const name = part.split('=')[0]?.trim();
    if (name) document.cookie = `${name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/`;
  }
}

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

/**
 * The server response shape. There is deliberately no `refreshToken` field â€”
 * it is delivered as an HttpOnly cookie, which this test cannot and must not
 * simulate reading.
 */
function authResponse(user: unknown, ok = true) {
  return jsonResponse({ success: ok, data: { accessToken: 'access-1', user } }, ok ? 200 : 401);
}

function loginResponse(user: unknown, ok = true) {
  return jsonResponse(
    { success: ok, message: ok ? 'ok' : 'Invalid credentials', data: { accessToken: 'access-1', user } },
    ok ? 200 : 401,
  );
}

describe('customer AuthProvider', () => {
  beforeEach(() => {
    clearTokens();
    localStorage.clear();
    sessionStorage.clear();
    clearCookies();
    __resetCsrfBootstrap();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('restores a session from the HttpOnly refresh cookie on load', async () => {
    setCsrfCookie('csrf-1');
    const fetchMock = vi.fn().mockResolvedValue(authResponse(guestUser));
    vi.stubGlobal('fetch', fetchMock);

    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => expect(result.current.isLoggedIn).toBe(true));
    expect(getAccessToken()).toBe('access-1');

    // The server authenticates this purely from the ambient refresh cookie, so
    // the request must carry the CSRF header and include credentials.
    const [url, options] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toContain('/api/v1/auth/refresh');
    expect(new Headers(options.headers).get(CSRF_HEADER_NAME)).toBe('csrf-1');
    expect(options.credentials).toBe('include');
  });

  it('bootstraps the CSRF cookie before the first restore when none exists', async () => {
    // Cold start in a fresh tab: no CSRF cookie yet.
    expect(document.cookie).not.toContain(CSRF_COOKIE_NAME);

    const fetchMock = vi.fn().mockImplementation(async (url: string) => {
      if (String(url).includes('/api/v1/auth/csrf')) {
        setCsrfCookie('bootstrapped');
        return jsonResponse({ success: true, data: { token: 'bootstrapped' } });
      }
      return authResponse(guestUser);
    });
    vi.stubGlobal('fetch', fetchMock);

    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => expect(result.current.isLoggedIn).toBe(true));
    expect(fetchMock.mock.calls.some((c) => String(c[0]).includes('/api/v1/auth/csrf'))).toBe(true);
  });

  it('logs in and keeps only the access token in memory', async () => {
    setCsrfCookie('csrf-1');
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation(async (url: string) =>
        String(url).includes('/api/v1/auth/refresh')
          ? authResponse(null, false)
          : loginResponse(guestUser),
      ),
    );

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.isRestoring).toBe(false));

    await act(async () => {
      await result.current.login('guest@staynest.dev', 'password123');
    });

    expect(result.current.isLoggedIn).toBe(true);
    expect(getAccessToken()).toBe('access-1');
    // Nothing sensitive is written to persistent storage.
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it('sends the CSRF header on logout and revokes server-side', async () => {
    setCsrfCookie('logout-csrf');
    const fetchMock = vi.fn().mockImplementation(async (url: string) => {
      if (String(url).includes('/api/v1/auth/refresh')) return authResponse(guestUser);
      if (String(url).includes('/api/v1/auth/logout')) return jsonResponse({ success: true });
      return loginResponse(guestUser);
    });
    vi.stubGlobal('fetch', fetchMock);

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.isLoggedIn).toBe(true));

    await act(async () => {
      await result.current.logout();
    });

    const logoutCall = fetchMock.mock.calls.find((c) => String(c[0]).includes('/api/v1/auth/logout'));
    expect(logoutCall).toBeDefined();
    const options = logoutCall![1] as RequestInit;
    expect(new Headers(options.headers).get(CSRF_HEADER_NAME)).toBe('logout-csrf');
    expect(options.credentials).toBe('include');

    expect(result.current.isLoggedIn).toBe(false);
    expect(getAccessToken()).toBeNull();
  });

  it('still logs out locally when the logout request fails', async () => {
    setCsrfCookie('logout-csrf');
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation(async (url: string) => {
        if (String(url).includes('/api/v1/auth/refresh')) return authResponse(guestUser);
        throw new Error('offline');
      }),
    );

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.isLoggedIn).toBe(true));

    await act(async () => {
      await result.current.logout();
    });

    // The user is logged out on this device even without a server round trip.
    expect(result.current.isLoggedIn).toBe(false);
    expect(getAccessToken()).toBeNull();
  });
});
