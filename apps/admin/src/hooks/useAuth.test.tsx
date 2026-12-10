import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { renderHook, waitFor, act } from '@testing-library/react';
import type { ReactNode } from 'react';
import { AuthProvider, useAuth } from './useAuth';
import { getAccessToken, clearTokens } from '../utils/tokenStorage';
import { CSRF_COOKIE_NAME, CSRF_HEADER_NAME, __resetCsrfBootstrap } from '../utils/csrf';

function wrapper({ children }: { children: ReactNode }) {
  return <AuthProvider>{children}</AuthProvider>;
}

const staffUser = {
  id: 'u1',
  email: 'admin@staynest.dev',
  firstName: 'Ada',
  lastName: 'Lovelace',
  role: 'SUPER_ADMIN',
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
 * The server response shape. There is deliberately no `refreshToken` field —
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

/** A stub that answers the mount-time refresh with `user` and everything else via `rest`. */
function stubFetch(user: unknown | null, rest: (url: string) => Response) {
  return vi.fn().mockImplementation(async (url: string) =>
    String(url).includes('/api/v1/auth/refresh') ? authResponse(user) : rest(String(url)),
  );
}

describe('admin AuthProvider', () => {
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

  it('is not logged in when there is no active session', async () => {
    setCsrfCookie('csrf-1');
    vi.stubGlobal('fetch', stubFetch(null, () => authResponse(null, false)));

    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => expect(result.current.isRestoring).toBe(false));
    expect(result.current.isLoggedIn).toBe(false);
  });

  it('restores a staff session from the HttpOnly refresh cookie', async () => {
    setCsrfCookie('csrf-1');
    const fetchMock = stubFetch(staffUser, () => authResponse(null, false));
    vi.stubGlobal('fetch', fetchMock);

    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => expect(result.current.isLoggedIn).toBe(true));
    expect(result.current.user?.email).toBe('admin@staynest.dev');
    expect(getAccessToken()).toBe('access-1');

    // The restore call is CSRF-protected and credentialed, because the server
    // authenticates it purely from the ambient refresh cookie.
    const [url, options] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toContain('/api/v1/auth/refresh');
    expect(new Headers(options.headers).get(CSRF_HEADER_NAME)).toBe('csrf-1');
    expect(options.credentials).toBe('include');
  });

  it('bootstraps the CSRF cookie before the first restore when none exists', async () => {
    // Cold start: no CSRF cookie yet.
    expect(document.cookie).not.toContain(CSRF_COOKIE_NAME);

    const fetchMock = vi.fn().mockImplementation(async (url: string) => {
      if (String(url).includes('/api/v1/auth/csrf')) {
        setCsrfCookie('bootstrapped');
        return jsonResponse({ success: true, data: { token: 'bootstrapped' } });
      }
      return authResponse(staffUser);
    });
    vi.stubGlobal('fetch', fetchMock);

    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => expect(result.current.isLoggedIn).toBe(true));
    expect(fetchMock.mock.calls.some((c) => String(c[0]).includes('/api/v1/auth/csrf'))).toBe(true);
  });

  it('refuses to restore a non-staff session', async () => {
    setCsrfCookie('csrf-1');
    vi.stubGlobal('fetch', stubFetch({ ...staffUser, role: 'GUEST' }, () => authResponse(null, false)));

    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => expect(result.current.isRestoring).toBe(false));
    expect(result.current.isLoggedIn).toBe(false);
    expect(getAccessToken()).toBeNull();
  });

  it('clears the session when refresh fails', async () => {
    setCsrfCookie('csrf-1');
    vi.stubGlobal('fetch', stubFetch(null, () => authResponse(null, false)));

    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => expect(result.current.isRestoring).toBe(false));
    expect(result.current.isLoggedIn).toBe(false);
    expect(getAccessToken()).toBeNull();
    // Nothing about the session survives a failed restore.
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
  });

  it('clears the session when refresh is rejected by the CSRF check (403)', async () => {
    setCsrfCookie('csrf-1');
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{}', { status: 403 })));

    const { result } = renderHook(() => useAuth(), { wrapper });

    await waitFor(() => expect(result.current.isRestoring).toBe(false));
    expect(result.current.isLoggedIn).toBe(false);
    expect(getAccessToken()).toBeNull();
  });

  it('logs a staff user in', async () => {
    setCsrfCookie('csrf-1');
    vi.stubGlobal('fetch', stubFetch(null, () => loginResponse(staffUser)));

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.isRestoring).toBe(false));

    await act(async () => {
      await result.current.login('admin@staynest.dev', 'password123');
    });

    expect(result.current.isLoggedIn).toBe(true);
    expect(getAccessToken()).toBe('access-1');
    // Login is not CSRF-protected (it has no ambient cookie to abuse), so no
    // CSRF header is expected — the scoping is deliberate.
    expect(localStorage.length).toBe(0);
  });

  it('rejects login for a non-staff role', async () => {
    setCsrfCookie('csrf-1');
    vi.stubGlobal(
      'fetch',
      stubFetch(null, () => loginResponse({ ...staffUser, role: 'HOST' })),
    );

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.isRestoring).toBe(false));

    await act(async () => {
      await expect(result.current.login('host@staynest.dev', 'password123')).rejects.toThrow(
        /Access denied/,
      );
    });

    expect(result.current.isLoggedIn).toBe(false);
  });

  it('surfaces invalid credentials from the API', async () => {
    setCsrfCookie('csrf-1');
    vi.stubGlobal('fetch', stubFetch(null, () => loginResponse(null, false)));

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.isRestoring).toBe(false));

    await act(async () => {
      await expect(result.current.login('a@b.dev', 'password123')).rejects.toThrow(
        'Invalid credentials',
      );
    });
  });

  it('revokes the session server-side on logout and clears local state', async () => {
    setCsrfCookie('logout-csrf');
    const fetchMock = vi.fn().mockImplementation(async (url: string) => {
      if (String(url).includes('/api/v1/auth/refresh')) return authResponse(staffUser);
      if (String(url).includes('/api/v1/auth/logout')) return jsonResponse({ success: true });
      return loginResponse(staffUser);
    });
    vi.stubGlobal('fetch', fetchMock);

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.isLoggedIn).toBe(true));

    await act(async () => {
      await result.current.logout();
    });

    // The server is actually told, not just the local state cleared.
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
        if (String(url).includes('/api/v1/auth/refresh')) return authResponse(staffUser);
        throw new Error('offline');
      }),
    );

    const { result } = renderHook(() => useAuth(), { wrapper });
    await waitFor(() => expect(result.current.isLoggedIn).toBe(true));

    await act(async () => {
      await result.current.logout();
    });

    // The operator is logged out on this device even without a server round trip.
    expect(result.current.isLoggedIn).toBe(false);
    expect(getAccessToken()).toBeNull();
  });
});
