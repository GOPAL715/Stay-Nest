import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { apiFetch } from '../services/apiFetch';
import type { ApiEnvelope, AuthData, UserProfile } from '../types/api';
import { clearTokens, setTokens } from '../utils/tokenStorage';

interface AuthContextValue {
  user: UserProfile | null;
  isLoggedIn: boolean;
  isRestoring: boolean;
  login: (email: string, password: string) => Promise<void>;
  logout: () => Promise<void>;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<UserProfile | null>(null);
  const [isRestoring, setIsRestoring] = useState(true);

  // On mount: silently restore the session.
  //
  // The access token is memory-only, so a page reload always starts
  // unauthenticated. The server mints a new one from the HttpOnly refresh
  // cookie, which the browser attaches automatically. apiFetch adds the CSRF
  // header this endpoint requires. This fixes the 401 that used to occur on
  // reload without ever exposing the refresh token to JS.
  useEffect(() => {
    const allowedRoles = ['SUPER_ADMIN', 'PROPERTY_MANAGER', 'SUPPORT_AGENT'];

    apiFetch('/api/v1/auth/refresh', { method: 'POST' })
      .then(async (res) => {
        if (!res.ok) {
          clearTokens();
          return;
        }
        const json = (await res.json()) as ApiEnvelope<AuthData>;
        if (json.success && json.data?.accessToken && json.data.user && allowedRoles.includes(json.data.user.role)) {
          // Only the access token is kept. The refresh token was set as an
          // HttpOnly cookie by the response and is invisible to JavaScript.
          setTokens(json.data.accessToken);
          setUser(json.data.user);
        } else {
          clearTokens();
        }
      })
      .catch(() => clearTokens())
      .finally(() => setIsRestoring(false));
  }, []);

  const login = useCallback(async (email: string, password: string) => {
    const res = await apiFetch('/api/v1/auth/login', {
      method: 'POST',
      body: JSON.stringify({ email, password }),
    });
    const json = (await res.json()) as ApiEnvelope<AuthData>;
    if (!res.ok || !json.success) {
      throw new Error(json.message || 'Login failed');
    }
    const allowedRoles = ['SUPER_ADMIN', 'PROPERTY_MANAGER', 'SUPPORT_AGENT'];
    if (!json.data.user || !allowedRoles.includes(json.data.user.role)) {
      throw new Error('Access denied. Admin portal is restricted to authorized staff only.');
    }
    setTokens(json.data.accessToken);
    setUser(json.data.user);
  }, []);

  const logout = useCallback(async () => {
    // Revoke the session server-side, not just locally. apiFetch attaches the
    // CSRF header this endpoint requires and includes credentials so the
    // refresh cookie rides along; the server then revokes the session and
    // expires the cookie. A failure is ignored because local state is cleared
    // either way, so the operator is logged out on this device regardless.
    try {
      await apiFetch('/api/v1/auth/logout', { method: 'POST' });
    } catch {
      // ignore network errors on logout
    }
    clearTokens();
    setUser(null);
  }, []);

  const value = useMemo(
    () => ({ user, isLoggedIn: !!user, isRestoring, login, logout }),
    [user, isRestoring, login, logout],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used within AuthProvider');
  return ctx;
}
