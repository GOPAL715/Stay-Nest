import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { apiFetch } from '../services/apiFetch';
import type { ApiEnvelope, AuthData, UserProfile } from '../types/api';
import {
  clearTokens,
  setTokens,
} from '../utils/tokenStorage';

interface AuthContextValue {
  user: UserProfile | null;
  /** @deprecated use isRestoring */
  loading: boolean;
  isRestoring: boolean;
  isLoggedIn: boolean;
  login: (email: string, password: string) => Promise<UserProfile>;
  register: (data: RegisterInput) => Promise<{ email: string }>;
  verifyOtp: (email: string, otp: string) => Promise<void>;
  logout: () => Promise<void>;
}

interface RegisterInput {
  firstName: string;
  lastName: string;
  email: string;
  password: string;
  phone?: string;
}

const AuthContext = createContext<AuthContextValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [user, setUser] = useState<UserProfile | null>(null);
  const [isRestoring, setIsRestoring] = useState(true);

  useEffect(() => {
    // The access token is memory-only, so a page reload always starts here
    // unauthenticated. We ask the server to mint a new one using the HttpOnly
    // refresh cookie; the browser attaches it automatically. apiFetch adds the
    // CSRF header this endpoint requires and bootstraps the token if needed.
    //
    // A 401/403 here simply means "no active session" — the user is shown the
    // login page. That is the normal cold-start path, not an error state.
    apiFetch('/api/v1/auth/refresh', { method: 'POST' })
      .then(async (res) => {
        if (!res.ok) {
          clearTokens();
          return;
        }
        const json = (await res.json()) as ApiEnvelope<AuthData>;
        if (!json.success || !json.data) {
          clearTokens();
          return;
        }
        // Only the access token is kept. The refresh token was set as an
        // HttpOnly cookie by the response and is invisible to JavaScript.
        setTokens(json.data.accessToken);
        setUser(json.data.user);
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
    setTokens(json.data.accessToken);
    setUser(json.data.user);
    return json.data.user;
  }, []);

  const register = useCallback(async (data: RegisterInput): Promise<{ email: string }> => {
    const res = await apiFetch('/api/v1/auth/register', {
      method: 'POST',
      body: JSON.stringify(data),
    });
    const json = (await res.json()) as ApiEnvelope<AuthData>;
    if (!res.ok || !json.success) {
      throw new Error(json.message || 'Registration failed');
    }
    return { email: data.email };
  }, []);

  const verifyOtp = useCallback(async (email: string, otp: string) => {
    const res = await apiFetch('/api/v1/auth/verify-otp', {
      method: 'POST',
      body: JSON.stringify({ email, otp }),
    });
    const json = (await res.json()) as ApiEnvelope<void>;
    if (!res.ok || !json.success) {
      throw new Error(json.message || 'OTP verification failed');
    }
  }, []);

  const logout = useCallback(async () => {
    // Ask the server to revoke the session and expire the cookie. apiFetch
    // attaches the CSRF header this endpoint requires and includes credentials
    // so the refresh cookie rides along. Failures are ignored: the local token
    // is cleared either way, so the user is logged out on this device even if
    // the network call does not land.
    try {
      await apiFetch('/api/v1/auth/logout', { method: 'POST' });
    } catch {
      // ignore network errors on logout
    }
    clearTokens();
    setUser(null);
  }, []);

  const value = useMemo(
    () => ({
      user,
      loading: isRestoring,
      isRestoring,
      isLoggedIn: !!user,
      login,
      register,
      verifyOtp,
      logout,
    }),
    [user, isRestoring, login, register, verifyOtp, logout],
  );

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthContextValue {
  const ctx = useContext(AuthContext);
  if (!ctx) {
    throw new Error('useAuth must be used within AuthProvider');
  }
  return ctx;
}
