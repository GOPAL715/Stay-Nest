import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { RegisterPage } from './RegisterPage';
import { useAuth } from '../hooks/useAuth';

const navigateMock = vi.fn();

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children }: { children?: ReactNode }) => <a href="/login">{children}</a>,
  useNavigate: () => navigateMock,
}));

vi.mock('../hooks/useAuth', () => ({
  useAuth: vi.fn(),
}));

const registerUser = vi.fn();

describe('RegisterPage', () => {
  beforeEach(() => {
    navigateMock.mockClear();
    registerUser.mockReset();
    registerUser.mockResolvedValue({ email: 'new@staynest.dev' });
    vi.mocked(useAuth).mockReturnValue({
      register: registerUser,
    } as unknown as ReturnType<typeof useAuth>);
  });

  async function fillValidForm(user: ReturnType<typeof userEvent.setup>, password = 'password123') {
    await user.type(screen.getByLabelText('First name'), 'Ada');
    await user.type(screen.getByLabelText('Last name'), 'Lovelace');
    await user.type(screen.getByLabelText('Email'), 'new@staynest.dev');
    await user.type(screen.getByLabelText('Password'), password);
    await user.type(screen.getByLabelText('Confirm password'), password);
  }

  it('renders the registration form', () => {
    render(<RegisterPage />);
    expect(screen.getByRole('heading', { name: /create account/i })).toBeInTheDocument();
    expect(screen.getByLabelText('First name')).toBeInTheDocument();
    expect(screen.getByLabelText('Confirm password')).toBeInTheDocument();
  });

  it('requires a first name', async () => {
    const user = userEvent.setup();
    render(<RegisterPage />);

    await user.type(screen.getByLabelText('Email'), 'new@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.type(screen.getByLabelText('Confirm password'), 'password123');
    await user.click(screen.getByRole('button', { name: /sign up/i }));

    expect(await screen.findByText('First name is required')).toBeInTheDocument();
    expect(registerUser).not.toHaveBeenCalled();
  });

  it('rejects mismatched passwords', async () => {
    const user = userEvent.setup();
    render(<RegisterPage />);

    await user.type(screen.getByLabelText('First name'), 'Ada');
    await user.type(screen.getByLabelText('Last name'), 'Lovelace');
    await user.type(screen.getByLabelText('Email'), 'new@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'password123');
    await user.type(screen.getByLabelText('Confirm password'), 'different123');
    await user.click(screen.getByRole('button', { name: /sign up/i }));

    expect(await screen.findByText('Passwords do not match')).toBeInTheDocument();
    expect(registerUser).not.toHaveBeenCalled();
  });

  it('rejects a password shorter than 8 characters', async () => {
    const user = userEvent.setup();
    render(<RegisterPage />);

    await user.type(screen.getByLabelText('First name'), 'Ada');
    await user.type(screen.getByLabelText('Last name'), 'Lovelace');
    await user.type(screen.getByLabelText('Email'), 'new@staynest.dev');
    await user.type(screen.getByLabelText('Password'), 'short');
    await user.type(screen.getByLabelText('Confirm password'), 'short');
    await user.click(screen.getByRole('button', { name: /sign up/i }));

    expect(
      await screen.findByText('Password must be at least 8 characters'),
    ).toBeInTheDocument();
    expect(registerUser).not.toHaveBeenCalled();
  });

  it('registers without sending the confirmation password', async () => {
    const user = userEvent.setup();
    render(<RegisterPage />);

    await fillValidForm(user);
    await user.click(screen.getByRole('button', { name: /sign up/i }));

    await waitFor(() => expect(registerUser).toHaveBeenCalled());
    const payload = registerUser.mock.calls[0][0];
    expect(payload).not.toHaveProperty('confirmPassword');
    expect(payload).toMatchObject({
      firstName: 'Ada',
      lastName: 'Lovelace',
      email: 'new@staynest.dev',
    });
  });

  it('navigates to OTP verification after a successful registration', async () => {
    const user = userEvent.setup();
    render(<RegisterPage />);

    await fillValidForm(user);
    await user.click(screen.getByRole('button', { name: /sign up/i }));

    await waitFor(() =>
      expect(navigateMock).toHaveBeenCalledWith({
        to: '/verify-otp',
        search: { email: 'new@staynest.dev' },
      }),
    );
  });

  it('surfaces a registration failure from the API', async () => {
    const user = userEvent.setup();
    registerUser.mockRejectedValue(new Error('Email is already registered'));
    render(<RegisterPage />);

    await fillValidForm(user);
    await user.click(screen.getByRole('button', { name: /sign up/i }));

    expect(await screen.findByText('Email is already registered')).toBeInTheDocument();
    expect(navigateMock).not.toHaveBeenCalled();
  });
});
