import { describe, it, expect, vi, beforeEach } from 'vitest';
import type { ReactNode } from 'react';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { AiChatWidget } from './AiChatWidget';
import { sendAiChat } from '../services/aiChatService';

// Only `Link` is needed for suggestion cards; the real router is irrelevant here.
vi.mock('@tanstack/react-router', () => ({
  Link: ({
    to,
    params,
    children,
  }: {
    to: string;
    params?: Record<string, string>;
    children?: ReactNode;
  }) => (
    <a href={to.replace(/\$(\w+)/g, (_m, k: string) => params?.[k] ?? '')}>{children}</a>
  ),
}));

vi.mock('../services/aiChatService', () => ({
  sendAiChat: vi.fn(),
}));

const mockSendAiChat = vi.mocked(sendAiChat);

const villaReply = {
  reply: 'Here are stays matching villa in Goa:\n\u2022 Sunny Beach Villa (Goa)',
  suggestions: [
    {
      id: 'prop-1',
      title: 'Sunny Beach Villa',
      city: 'Goa',
      propertyType: 'VILLA',
      basePricePerNight: 250000,
      maxGuests: 6,
      coverPhotoUrl: null,
    },
  ],
  demoMode: true,
  provider: 'demo',
};

describe('AiChatWidget', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockSendAiChat.mockResolvedValue(villaReply);
  });

  it('opens the panel with a greeting and quick prompts', async () => {
    const user = userEvent.setup();
    render(<AiChatWidget />);

    await user.click(screen.getByRole('button', { name: /open ai assistant/i }));

    expect(screen.getByText(/i can find stays by city/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /villa in goa/i })).toBeInTheDocument();
  });

  it('sends a quick prompt and renders the reply with a property suggestion link', async () => {
    const user = userEvent.setup();
    render(<AiChatWidget />);

    await user.click(screen.getByRole('button', { name: /open ai assistant/i }));
    await user.click(screen.getByRole('button', { name: /villa in goa/i }));

    expect(await screen.findByText(/here are stays matching villa in goa/i)).toBeInTheDocument();
    const suggestion = screen.getByRole('link', { name: /sunny beach villa/i });
    expect(suggestion).toHaveAttribute('href', '/properties/prop-1');
    expect(screen.getByText('Demo mode')).toBeInTheDocument();

    const history = mockSendAiChat.mock.calls[0][0];
    expect(history[history.length - 1]).toEqual({
      role: 'user',
      content: 'Villa in Goa under \u20B95,000 for 4 guests',
    });
  });

  it('sends a typed message', async () => {
    const user = userEvent.setup();
    render(<AiChatWidget />);

    await user.click(screen.getByRole('button', { name: /open ai assistant/i }));
    await user.type(
      screen.getByLabelText(/message the ai assistant/i),
      'apartment in Mumbai for 2 guests',
    );
    await user.click(screen.getByRole('button', { name: /^send$/i }));

    expect(await screen.findByText(/here are stays matching/i)).toBeInTheDocument();
    const history = mockSendAiChat.mock.calls[0][0];
    expect(history[history.length - 1].content).toBe('apartment in Mumbai for 2 guests');
  });

  it('shows an error when the assistant call fails', async () => {
    mockSendAiChat.mockRejectedValue(new Error('boom'));
    const user = userEvent.setup();
    render(<AiChatWidget />);

    await user.click(screen.getByRole('button', { name: /open ai assistant/i }));
    await user.click(screen.getByRole('button', { name: /how do payments/i }));

    expect(await screen.findByRole('alert')).toHaveTextContent(/assistant is unavailable/i);
  });
});
