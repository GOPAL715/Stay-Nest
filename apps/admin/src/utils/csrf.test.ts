import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import {
  CSRF_COOKIE_NAME,
  CSRF_HEADER_NAME,
  getCsrfToken,
  ensureCsrfToken,
  csrfHeaders,
  __resetCsrfBootstrap,
} from './csrf';

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function setCookie(name: string, value: string) {
  document.cookie = `${name}=${value}`;
}

function clearCookies() {
  for (const part of document.cookie.split(';')) {
    const name = part.split('=')[0]?.trim();
    if (name) document.cookie = `${name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/`;
  }
}

describe('csrf', () => {
  beforeEach(() => {
    clearCookies();
    __resetCsrfBootstrap();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('reads the CSRF token from its cookie', () => {
    setCookie(CSRF_COOKIE_NAME, 'token-abc');
    expect(getCsrfToken()).toBe('token-abc');
  });

  it('returns null when no CSRF cookie exists', () => {
    expect(getCsrfToken()).toBeNull();
  });

  it('ignores unrelated cookies', () => {
    setCookie('other', 'value');
    setCookie(CSRF_COOKIE_NAME, 'token-abc');
    expect(getCsrfToken()).toBe('token-abc');
  });

  it('does not fetch when the cookie is already present', async () => {
    setCookie(CSRF_COOKIE_NAME, 'existing');
    const fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);

    await expect(ensureCsrfToken()).resolves.toBe('existing');
    // No round trip on the common path.
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('bootstraps the token and reads it back from the cookie', async () => {
    const fetchMock = vi.fn().mockImplementation(async () => {
      setCookie(CSRF_COOKIE_NAME, 'from-server');
      return jsonResponse({ success: true, data: { token: 'from-server' } });
    });
    vi.stubGlobal('fetch', fetchMock);

    await expect(ensureCsrfToken()).resolves.toBe('from-server');

    const [url, options] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toContain('/api/v1/auth/csrf');
    // The cookie is set via Set-Cookie, so the request must be credentialed.
    expect(options.credentials).toBe('include');
  });

  it('coalesces concurrent bootstrap calls into one request', async () => {
    const fetchMock = vi.fn().mockImplementation(async () => {
      setCookie(CSRF_COOKIE_NAME, 'shared');
      return jsonResponse({ success: true, data: { token: 'shared' } });
    });
    vi.stubGlobal('fetch', fetchMock);

    const results = await Promise.all([
      ensureCsrfToken(),
      ensureCsrfToken(),
      ensureCsrfToken(),
    ]);

    expect(results).toEqual(['shared', 'shared', 'shared']);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('uses the response-body token when the cookie is not readable cross-origin', async () => {
    // Cross-site deployment (Vercel frontend -> Render API): the XSRF cookie
    // belongs to the API origin, so document.cookie on the frontend origin
    // never contains it. The bootstrap response body is the only readable
    // copy — this is the path real cloud deployments take.
    const fetchMock = vi.fn().mockImplementation(async () =>
      jsonResponse({ success: true, data: { token: 'body-token' } }),
    );
    vi.stubGlobal('fetch', fetchMock);

    await expect(ensureCsrfToken()).resolves.toBe('body-token');
    // Cached in memory: subsequent reads need no cookie and no new request.
    expect(getCsrfToken()).toBe('body-token');
    await expect(ensureCsrfToken()).resolves.toBe('body-token');
    expect(fetchMock).toHaveBeenCalledTimes(1);
    expect(document.cookie).not.toContain('body-token');
  });

  it('falls back to the cookie when the bootstrap body carries no token', async () => {
    const fetchMock = vi.fn().mockImplementation(async () => {
      setCookie(CSRF_COOKIE_NAME, 'cookie-token');
      return jsonResponse({ success: true, data: {} });
    });
    vi.stubGlobal('fetch', fetchMock);

    await expect(ensureCsrfToken()).resolves.toBe('cookie-token');
  });

  it('resolves to null when the bootstrap request fails', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{}', { status: 500 })));
    await expect(ensureCsrfToken()).resolves.toBeNull();
  });

  it('resolves to null when the bootstrap request throws', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new Error('offline')));
    // A network failure must not crash an unrelated page render.
    await expect(ensureCsrfToken()).resolves.toBeNull();
  });

  it('builds the X-XSRF-TOKEN header from the cookie value', async () => {
    setCookie(CSRF_COOKIE_NAME, 'header-value');
    await expect(csrfHeaders()).resolves.toEqual({ [CSRF_HEADER_NAME]: 'header-value' });
  });

  it('builds no header when no token can be obtained', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{}', { status: 500 })));
    // An empty object means the request goes out unprotected and the server
    // rejects it — loud and correct, rather than a silently weakened request.
    await expect(csrfHeaders()).resolves.toEqual({});
  });

  it('never reads a refresh-token cookie', () => {
    // The refresh cookie is HttpOnly, so a real browser would not expose it.
    // Assert the reader is scoped to the CSRF name only.
    setCookie('staynest_refresh', 'super-secret');
    setCookie(CSRF_COOKIE_NAME, 'csrf-value');
    expect(getCsrfToken()).toBe('csrf-value');
  });
});
