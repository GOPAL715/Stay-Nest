import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import { apiFetch, apiGet, apiPost } from './apiFetch';
import { clearTokens, setAccessToken, getAccessToken } from '../utils/tokenStorage';
import { CSRF_COOKIE_NAME, CSRF_HEADER_NAME, __resetCsrfBootstrap } from '../utils/csrf';

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

/** Simulate the browser holding the server-issued CSRF cookie. */
function setCsrfCookie(value: string) {
  document.cookie = `${CSRF_COOKIE_NAME}=${value}`;
}

function clearCookies() {
  for (const part of document.cookie.split(';')) {
    const name = part.split('=')[0]?.trim();
    if (name) document.cookie = `${name}=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/`;
  }
}

/**
 * The admin client hard-redirects to /login when a session cannot be
 * refreshed. jsdom does not implement navigation, so the real
 * `window.location` is swapped for a stub. Only the tests that hit the dead
 * session path need it, but stubbing for all of them keeps it simple.
 */
function stubLocationRedirect() {
  const original = window.location;
  Object.defineProperty(window, 'location', {
    configurable: true,
    writable: true,
    value: { ...original, href: '', assign: vi.fn(), replace: vi.fn() },
  });
  return () => Object.defineProperty(window, 'location', {
    configurable: true,
    writable: true,
    value: original,
  });
}

describe('apiFetch', () => {
  let restoreLocation: () => void;

  beforeEach(() => {
    clearTokens();
    localStorage.clear();
    clearCookies();
    __resetCsrfBootstrap();
    restoreLocation = stubLocationRedirect();
  });

  afterEach(() => {
    restoreLocation();
    vi.unstubAllGlobals();
  });

  it('sends the stored access token as a Bearer header', async () => {
    setAccessToken('access-1');
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true }));
    vi.stubGlobal('fetch', fetchMock);

    await apiFetch('/api/v1/me');

    const [, options] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(options.headers).get('Authorization')).toBe('Bearer access-1');
  });

  it('omits the Authorization header when not signed in', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true }));
    vi.stubGlobal('fetch', fetchMock);

    await apiFetch('/api/v1/properties');

    const [, options] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(new Headers(options.headers).get('Authorization')).toBeNull();
  });

  it('refreshes an expired token after a 401 and retries the request', async () => {
    setAccessToken('stale');
    setCsrfCookie('csrf-1');

    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(new Response('{}', { status: 401 }))
      .mockResolvedValueOnce(
        // The response carries ONLY the access token — the refresh token went
        // out as an HttpOnly cookie the browser stores, not in this body.
        jsonResponse({ success: true, data: { accessToken: 'fresh' } }),
      )
      .mockResolvedValueOnce(jsonResponse({ success: true, data: { ok: true } }));
    vi.stubGlobal('fetch', fetchMock);

    const res = await apiFetch('/api/v1/me');

    expect(res.status).toBe(200);
    expect(fetchMock).toHaveBeenCalledTimes(3);

    const retryOptions = fetchMock.mock.calls[2][1] as RequestInit;
    expect(new Headers(retryOptions.headers).get('Authorization')).toBe('Bearer fresh');
    expect(getAccessToken()).toBe('fresh');
  });

  it('sends the X-XSRF-TOKEN header on the refresh request', async () => {
    setAccessToken('stale');
    setCsrfCookie('csrf-token-value');

    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(new Response('{}', { status: 401 }))
      .mockResolvedValueOnce(jsonResponse({ success: true, data: { accessToken: 'fresh' } }))
      .mockResolvedValueOnce(jsonResponse({ success: true, data: { ok: true } }));
    vi.stubGlobal('fetch', fetchMock);

    await apiFetch('/api/v1/me');

    const refreshCall = fetchMock.mock.calls[1];
    expect(String(refreshCall[0])).toContain('/api/v1/auth/refresh');
    // The header must carry the cookie value verbatim — the server compares
    // header against cookie.
    expect(new Headers((refreshCall[1] as RequestInit).headers).get(CSRF_HEADER_NAME)).toBe(
      'csrf-token-value',
    );
  });

  it('bootstraps the CSRF cookie when the browser does not have one yet', async () => {
    setAccessToken('stale');
    // No cookie yet: the cold-start path a fresh tab actually takes.
    expect(document.cookie).not.toContain(CSRF_COOKIE_NAME);

    // Keyed on the URL rather than call order, because the bootstrap inserts an
    // extra request ahead of the refresh.
    const fetchMock = vi.fn().mockImplementation(
      async (url: string, options?: RequestInit): Promise<Response> => {
        if (String(url).includes('/api/v1/auth/csrf')) {
          // The server sets the cookie as a side effect of this call.
          setCsrfCookie('bootstrapped-csrf');
          return jsonResponse({ success: true, data: { token: 'bootstrapped-csrf' } });
        }
        if (String(url).includes('/api/v1/auth/refresh')) {
          // The header must be present, or the server would reject this.
          expect(new Headers(options?.headers).get(CSRF_HEADER_NAME)).toBe('bootstrapped-csrf');
          expect(options?.credentials).toBe('include');
          return jsonResponse({ success: true, data: { accessToken: 'fresh' } });
        }
        const auth = new Headers(options?.headers).get('Authorization');
        return auth === 'Bearer fresh'
          ? jsonResponse({ success: true, data: { ok: true } })
          : new Response('{}', { status: 401 });
      },
    );
    vi.stubGlobal('fetch', fetchMock);

    const res = await apiFetch('/api/v1/me');

    expect(res.status).toBe(200);
    expect(fetchMock.mock.calls.some((c) => String(c[0]).includes('/api/v1/auth/csrf'))).toBe(true);
    expect(getAccessToken()).toBe('fresh');
  });

  it('does not send the CSRF header to endpoints that do not require it', async () => {
    setAccessToken('access-1');
    setCsrfCookie('csrf-1');
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true }));
    vi.stubGlobal('fetch', fetchMock);

    await apiFetch('/api/v1/properties');

    const headers = new Headers((fetchMock.mock.calls[0][1] as RequestInit).headers);
    // Scoped deliberately: the CSRF contract applies only to the two
    // cookie-authenticated endpoints.
    expect(headers.get(CSRF_HEADER_NAME)).toBeNull();
  });

  it('keeps only the access token in memory after a refresh', async () => {
    setAccessToken('stale');
    setCsrfCookie('csrf-1');

    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(new Response('{}', { status: 401 }))
      // A hostile/legacy server echoing a token in the body must not change
      // where we keep state.
      .mockResolvedValueOnce(
        jsonResponse({ success: true, data: { accessToken: 'fresh', refreshToken: 'leaked' } }),
      )
      .mockResolvedValueOnce(jsonResponse({ success: true, data: { ok: true } }));
    vi.stubGlobal('fetch', fetchMock);

    await apiFetch('/api/v1/me');

    expect(getAccessToken()).toBe('fresh');
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
    expect(JSON.stringify(localStorage)).not.toContain('leaked');
  });

  it('attempts exactly one cookie refresh and returns 401 when it fails', async () => {
    // Phase 3: the refresh token is an HttpOnly cookie, so a refresh is always
    // attempted — there is no "no token in JS" fast path any more. It simply
    // fails when the server has no valid session.
    setCsrfCookie('csrf-1');
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(new Response('{}', { status: 401 }))
      .mockResolvedValueOnce(new Response('{}', { status: 401 }));
    vi.stubGlobal('fetch', fetchMock);

    const res = await apiFetch('/api/v1/me');

    expect(res.status).toBe(401);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(fetchMock.mock.calls[1][0]).toContain('/api/v1/auth/refresh');
  });

  it('treats a 403 from refresh (failed CSRF check) as a dead session', async () => {
    setAccessToken('stale');
    setCsrfCookie('csrf-1');

    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(new Response('{}', { status: 401 }))
      .mockResolvedValueOnce(new Response('{}', { status: 403 }));
    vi.stubGlobal('fetch', fetchMock);

    const res = await apiFetch('/api/v1/me');

    // A rejected CSRF token must not trigger a retry loop.
    expect(res.status).toBe(401);
    expect(fetchMock).toHaveBeenCalledTimes(2);
    expect(getAccessToken()).toBeNull();
  });

  it('sends credentials so the HttpOnly cookie is attached', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true }));
    vi.stubGlobal('fetch', fetchMock);

    await apiFetch('/api/v1/me');

    const options = fetchMock.mock.calls[0][1] as RequestInit;
    expect(options.credentials).toBe('include');
  });

  it('never refreshes the refresh endpoint itself (no infinite loop)', async () => {
    setCsrfCookie('csrf-1');
    const fetchMock = vi
      .fn()
      .mockResolvedValue(new Response('{}', { status: 401 }));
    vi.stubGlobal('fetch', fetchMock);

    const res = await apiFetch('/api/v1/auth/refresh', { method: 'POST' });

    // One call only — a 401 here must not trigger another refresh attempt.
    expect(res.status).toBe(401);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('sends the CSRF header on logout and includes credentials', async () => {
    setCsrfCookie('logout-csrf');
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true }));
    vi.stubGlobal('fetch', fetchMock);

    await apiFetch('/api/v1/auth/logout', { method: 'POST' });

    const options = fetchMock.mock.calls[0][1] as RequestInit;
    expect(new Headers(options.headers).get(CSRF_HEADER_NAME)).toBe('logout-csrf');
    // The refresh cookie must ride along so the server can revoke the session.
    expect(options.credentials).toBe('include');
  });

  it('coalesces concurrent 401s into a single refresh request', async () => {
    setAccessToken('stale');
    setCsrfCookie('csrf-1');

    // Each resource 401s while the access token is stale and succeeds once a
    // fresh token is in play. Keyed on the Authorization header rather than
    // call order, so the test stays deterministic under parallel execution.
    const fetchMock = vi.fn().mockImplementation(
      async (url: string, options?: RequestInit): Promise<Response> => {
        if (url.includes('/api/v1/auth/csrf')) {
          setCsrfCookie('csrf-1');
          return jsonResponse({ success: true, data: { token: 'csrf-1' } });
        }
        if (url.includes('/api/v1/auth/refresh')) {
          return jsonResponse({ success: true, data: { accessToken: 'fresh' } });
        }
        const auth = new Headers(options?.headers).get('Authorization');
        if (auth === 'Bearer fresh') {
          return jsonResponse({ success: true, data: { ok: true } });
        }
        return new Response('{}', { status: 401 });
      },
    );
    vi.stubGlobal('fetch', fetchMock);

    // Three parallel requests all receive a 401 at the same time.
    const results = await Promise.all([
      apiFetch('/api/v1/a'),
      apiFetch('/api/v1/b'),
      apiFetch('/api/v1/c'),
    ]);

    expect(results.every((r) => r.status === 200)).toBe(true);

    // The critical assertion: exactly ONE refresh call, not three. Parallel
    // refreshes would be treated server-side as refresh-token REUSE and would
    // revoke the whole session family.
    const refreshCalls = fetchMock.mock.calls.filter((c) =>
      String(c[0]).includes('/api/v1/auth/refresh'),
    );
    expect(refreshCalls).toHaveLength(1);
    expect(getAccessToken()).toBe('fresh');
  });

  it('clears tokens when the refresh attempt fails', async () => {
    setAccessToken('stale');
    setCsrfCookie('csrf-1');

    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(new Response('{}', { status: 401 }))
      .mockResolvedValueOnce(new Response('{}', { status: 401 }));
    vi.stubGlobal('fetch', fetchMock);

    const res = await apiFetch('/api/v1/me');

    expect(res.status).toBe(401);
    expect(getAccessToken()).toBeNull();
  });
});

describe('apiGet / apiPost', () => {
  beforeEach(() => {
    clearTokens();
  });

  it('returns the parsed body on success', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(jsonResponse({ success: true, data: { id: 1 } })),
    );

    await expect(apiGet<{ id: number }>('/api/v1/x')).resolves.toEqual({
      success: true,
      data: { id: 1 },
    });
  });

  it('throws when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('{}', { status: 500 })));

    await expect(apiGet('/api/v1/x')).rejects.toThrow(/failed with status 500/);
  });

  it('serialises the body as JSON on POST', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true }));
    vi.stubGlobal('fetch', fetchMock);

    await apiPost('/api/v1/y', { name: 'test' });

    const [url, options] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toBe('/api/v1/y');
    expect(options.method).toBe('POST');
    expect(options.body).toBe(JSON.stringify({ name: 'test' }));
  });
});
