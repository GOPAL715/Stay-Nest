import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { AdminLoginPage } from './AdminLoginPage';
import { useAuth } from '../hooks/useAuth';

const navigateMock = vi.fn();

vi.mock('@tanstack/react-router', () => ({
  Navigate: () => null,
  useNavigate: () => navigateMock,
}));

vi.mock('../hooks/useAuth', () => ({
  useAuth: vi.fn(),
}));

const login = vi.fn();

function authState(overrides: Partial<ReturnType<typeof useAuth>> = {}) {
  return { login, isLoggedIn: false, isRestoring: false, user: null, ...overrides } as unknown as
    ReturnType<typeof useAuth>;
}

describe('AdminLoginPage', () => {
  beforeEach(() => {
    navigateMock.mockClear();
    login.mockReset();
    vi.mocked(useAuth).mockReturnValue(authState());
  });

  it('renders the admin login heading', () => {
    render(<AdminLoginPage />);
    expect(screen.getByRole('heading', { name: /admin login/i })).toBeInTheDocument();
  });

  it('rejects a password shorter than 8 characters', async () => {
    const user = userEvent.setup();
    render(<AdminLoginPage />);

    await user.type(screen.getByLabelText('Email'), 'admin@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'short');
    await user.click(screen.getByRole('button', { name: /sign in/i }));

    expect(await screen.findByText('String must contain at least 8 character(s)')).toBeInTheDocument();
    expect(login).not.toHaveBeenCalled();
  });

  it('signs in and navigates to the dashboard', async () => {
    const user = userEvent.setup();
    login.mockResolvedValue(undefined);
    render(<AdminLoginPage />);

    await user.type(screen.getByLabelText('Email'), 'admin@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.click(screen.getByRole('button', { name: /sign in/i }));

    await waitFor(() =>
      expect(login).toHaveBeenCalledWith('admin@staynest.dev', 'password123'),
    );
    expect(navigateMock).toHaveBeenCalledWith({ to: '/dashboard' });
  });

  it('surfaces the access-denied message for a non-staff account', async () => {
    const user = userEvent.setup();
    login.mockRejectedValue(
      new Error('Access denied. Admin portal is restricted to authorized staff only.'),
    );
    render(<AdminLoginPage />);

    await user.type(screen.getByLabelText('Email'), 'guest@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.click(screen.getByRole('button', { name: /sign in/i }));

    expect(await screen.findByText(/Access denied/)).toBeInTheDocument();
    expect(navigateMock).not.toHaveBeenCalled();
  });

  it('shows a full-screen loader while restoring the session', () => {
    vi.mocked(useAuth).mockReturnValue(authState({ isRestoring: true }));
    render(<AdminLoginPage />);
    expect(screen.getByText('Loading…')).toBeInTheDocument();
  });
});
