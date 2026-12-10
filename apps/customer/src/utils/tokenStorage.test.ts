import { describe, it, expect, beforeEach } from 'vitest';
import * as tokenStorage from './tokenStorage';
import {
  getAccessToken,
  setAccessToken,
  clearAccessToken,
  setTokens,
  clearTokens,
  isAuthenticated,
} from './tokenStorage';

describe('tokenStorage', () => {
  beforeEach(() => {
    localStorage.clear();
    sessionStorage.clear();
    clearAccessToken();
  });

  it('starts unauthenticated', () => {
    expect(isAuthenticated()).toBe(false);
    expect(getAccessToken()).toBeNull();
  });

  it('keeps the access token in memory only', () => {
    setAccessToken('access-123');
    expect(getAccessToken()).toBe('access-123');
    expect(isAuthenticated()).toBe(true);
    // The access token must not be written to localStorage.
    expect(localStorage.getItem('access-123')).toBeNull();
  });

  it('exposes no refresh-token accessor at all', () => {
    // The refresh token is an HttpOnly cookie. There is no function here that
    // can read, write or clear it, so no future call site can be written that
    // believes JavaScript holds the credential.
    expect(Object.keys(tokenStorage).sort()).toEqual([
      'clearAccessToken',
      'clearTokens',
      'getAccessToken',
      'isAuthenticated',
      'setAccessToken',
      'setTokens',
    ]);
    expect('getRefreshToken' in tokenStorage).toBe(false);
    expect('setRefreshToken' in tokenStorage).toBe(false);
    expect('clearRefreshToken' in tokenStorage).toBe(false);
  });

  it('never writes anything to persistent storage', () => {
    setTokens('access-1');

    expect(getAccessToken()).toBe('access-1');
    // An XSS payload must find nothing useful in localStorage/sessionStorage.
    expect(localStorage.length).toBe(0);
    expect(sessionStorage.length).toBe(0);
    expect(localStorage.getItem('access-1')).toBeNull();
    expect(sessionStorage.getItem('access-1')).toBeNull();
  });

  it('clears the in-memory access token on logout', () => {
    setTokens('access-1');
    clearTokens();
    expect(getAccessToken()).toBeNull();
    expect(isAuthenticated()).toBe(false);
  });

  it('clears the in-memory access token on its own', () => {
    setAccessToken('access-1');
    clearAccessToken();
    expect(getAccessToken()).toBeNull();
  });
});
