import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { LoginPage } from './LoginPage';
import { useAuth } from '../hooks/useAuth';

const navigateMock = vi.fn();

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children }: { children?: ReactNode }) => <a href="/register">{children}</a>,
  Navigate: () => null,
  useNavigate: () => navigateMock,
}));

// Only the auth contract is stubbed; no network or backend is involved.
vi.mock('../hooks/useAuth', () => ({
  useAuth: vi.fn(),
}));

const login = vi.fn();
const useAuthMock = vi.mocked(useAuth);

function authState(overrides: Partial<ReturnType<typeof useAuth>> = {}) {
  return {
    login,
    isLoggedIn: false,
    isRestoring: false,
    user: null,
    ...overrides,
  } as unknown as ReturnType<typeof useAuth>;
}

describe('LoginPage', () => {
  beforeEach(() => {
    navigateMock.mockClear();
    login.mockReset();
    useAuthMock.mockReturnValue(authState());
  });

  it('renders the sign-in heading and fields', () => {
    render(<LoginPage />);
    expect(screen.getByRole('heading', { name: /welcome back/i })).toBeInTheDocument();
    expect(screen.getByLabelText('Email')).toBeInTheDocument();
    expect(screen.getByLabelText('Password')).toBeInTheDocument();
  });

  it('does not submit an invalid email', async () => {
    const user = userEvent.setup();
    render(<LoginPage />);

    await user.type(screen.getByLabelText('Email'), 'not-an-email');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.click(screen.getByRole('button', { name: /sign in/i }));

    // The browser blocks submission for a malformed email, so no request is made.
    expect(login).not.toHaveBeenCalled();
  });

  it('rejects a password shorter than 8 characters', async () => {
    const user = userEvent.setup();
    render(<LoginPage />);

    await user.type(screen.getByLabelText('Email'), 'guest@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'short');
    await user.click(screen.getByRole('button', { name: /sign in/i }));

    expect(
      await screen.findByText('Password must be at least 8 characters'),
    ).toBeInTheDocument();
    expect(login).not.toHaveBeenCalled();
  });

  it('signs in and sends a guest to search', async () => {
    const user = userEvent.setup();
    login.mockResolvedValue({ role: 'GUEST' } as never);
    render(<LoginPage />);

    await user.type(screen.getByLabelText('Email'), 'guest@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.click(screen.getByRole('button', { name: /sign in/i }));

    await waitFor(() => expect(login).toHaveBeenCalledWith('guest@staynest.dev', 'password123'));
    expect(navigateMock).toHaveBeenCalledWith({ to: '/search' });
  });

  it('sends staff to the staff portal after login', async () => {
    const user = userEvent.setup();
    login.mockResolvedValue({ role: 'SUPER_ADMIN' } as never);
    render(<LoginPage />);

    await user.type(screen.getByLabelText('Email'), 'admin@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.click(screen.getByRole('button', { name: /sign in/i }));

    await waitFor(() =>
      expect(navigateMock).toHaveBeenCalledWith({ to: '/staff-portal' }),
    );
  });

  it('surfaces the error message returned by a failed login', async () => {
    const user = userEvent.setup();
    login.mockRejectedValue(new Error('Invalid email or password'));
    render(<LoginPage />);

    await user.type(screen.getByLabelText('Email'), 'guest@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.click(screen.getByRole('button', { name: /sign in/i }));

    expect(await screen.findByText('Invalid email or password')).toBeInTheDocument();
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('shows a loading state while the session is being restored', () => {
    useAuthMock.mockReturnValue(authState({ isRestoring: true }));
    render(<LoginPage />);
    expect(screen.getByText('Loading…')).toBeInTheDocument();
  });
});
