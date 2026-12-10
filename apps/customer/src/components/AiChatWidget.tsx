import { useState } from 'react';
import type { FormEvent } from 'react';
import { Link } from '@tanstack/react-router';
import { sendAiChat } from '../services/aiChatService';
import type { AiChatMessage, AiPropertySuggestion } from '../types/api';
import { formatPaise } from '../utils/format';

interface ChatBubble {
  role: 'user' | 'assistant';
  content: string;
  suggestions?: AiPropertySuggestion[];
}

const QUICK_PROMPTS = [
  'Villa in Goa under \u20B95,000 for 4 guests',
  'Apartment in Mumbai for 2 guests',
  'How do payments and refunds work?',
];

const GREETING: ChatBubble = {
  role: 'assistant',
  content:
    'Hi! I can find stays by city, guests, type and budget — or explain payments, refunds and hosting. What are you looking for?',
};

/**
 * Floating AI concierge, mounted in the authenticated app shell so it is
 * available on every page. Suggestions returned by the server render as
 * cards linking to the real property pages; the reply text itself never
 * has to carry (or invent) a link.
 */
export function AiChatWidget() {
  const [open, setOpen] = useState(false);
  const [messages, setMessages] = useState<ChatBubble[]>([GREETING]);
  const [input, setInput] = useState('');
  const [sending, setSending] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [demoMode, setDemoMode] = useState(false);

  async function send(text: string) {
    const trimmed = text.trim();
    if (!trimmed || sending) return;

    const userBubble: ChatBubble = { role: 'user', content: trimmed };
    const history: AiChatMessage[] = [...messages, userBubble].map((m) => ({
      role: m.role,
      content: m.content,
    }));
    setMessages((prev) => [...prev, userBubble]);
    setInput('');
    setError(null);
    setSending(true);
    try {
      const reply = await sendAiChat(history);
      setDemoMode(reply.demoMode);
      setMessages((prev) => [
        ...prev,
        { role: 'assistant', content: reply.reply, suggestions: reply.suggestions },
      ]);
    } catch {
      setError('The AI assistant is unavailable right now. Please try again in a moment.');
    } finally {
      setSending(false);
    }
  }

  function handleSubmit(event: FormEvent) {
    event.preventDefault();
    void send(input);
  }

  return (
    <div className="fixed bottom-4 right-4 z-50 flex flex-col items-end gap-2">
      {open && (
        <section
          aria-label="StayNest AI assistant"
          className="flex h-[28rem] w-80 max-w-[calc(100vw-2rem)] flex-col overflow-hidden rounded-xl border border-gray-200 bg-white shadow-xl"
        >
          <header className="flex items-center justify-between border-b border-gray-200 px-4 py-3">
            <h2 className="text-sm font-semibold text-gray-900">StayNest AI Assistant</h2>
            {demoMode && (
              <span className="rounded-full bg-gray-100 px-2 py-0.5 text-xs text-gray-600">
                Demo mode
              </span>
            )}
          </header>

          <div className="flex-1 space-y-3 overflow-y-auto px-3 py-3" role="log" aria-live="polite">
            {messages.map((message, index) => (
              <div key={index}>
                <div
                  className={
                    message.role === 'user'
                      ? 'ml-auto w-fit max-w-[85%] whitespace-pre-line rounded-lg bg-primary-600 px-3 py-2 text-sm text-white'
                      : 'w-fit max-w-[85%] whitespace-pre-line rounded-lg bg-gray-100 px-3 py-2 text-sm text-gray-900'
                  }
                >
                  {message.content}
                </div>
                {message.suggestions && message.suggestions.length > 0 && (
                  <div className="mt-2 space-y-2">
                    {message.suggestions.map((suggestion) => (
                      <Link
                        key={suggestion.id}
                        to="/properties/$propertyId"
                        params={{ propertyId: suggestion.id }}
                        className="block rounded-lg border border-gray-200 p-2 text-xs text-gray-800 hover:border-primary-400"
                      >
                        <span className="block text-sm font-semibold">{suggestion.title}</span>
                        <span className="block text-gray-600">
                          {suggestion.city} \u00B7 {formatPaise(suggestion.basePricePerNight)}/night
                          \u00B7 sleeps {suggestion.maxGuests}
                        </span>
                      </Link>
                    ))}
                  </div>
                )}
              </div>
            ))}
            {sending && <p className="text-xs text-gray-500">Assistant is typing\u2026</p>}
          </div>

          {messages.length <= 1 && (
            <div className="flex flex-wrap gap-1 px-3 pb-2">
              {QUICK_PROMPTS.map((prompt) => (
                <button
                  key={prompt}
                  type="button"
                  onClick={() => void send(prompt)}
                  disabled={sending}
                  className="rounded-full border border-primary-200 bg-primary-50 px-2 py-1 text-xs text-primary-700 hover:bg-primary-100 disabled:opacity-50"
                >
                  {prompt}
                </button>
              ))}
            </div>
          )}

          {error && (
            <p role="alert" className="px-3 pb-1 text-xs text-red-600">
              {error}
            </p>
          )}

          <form onSubmit={handleSubmit} className="flex gap-2 border-t border-gray-200 p-3">
            <label htmlFor="ai-chat-input" className="sr-only">
              Message the AI assistant
            </label>
            <input
              id="ai-chat-input"
              type="text"
              value={input}
              onChange={(event) => setInput(event.target.value)}
              placeholder="Ask about stays, payments\u2026"
              maxLength={1000}
              className="min-w-0 flex-1 rounded-lg border border-gray-300 px-3 py-2 text-sm focus:border-primary-500 focus:outline-none"
            />
            <button type="submit" disabled={sending || !input.trim()} className="btn-primary px-3 py-2 text-sm">
              {sending ? 'Sending\u2026' : 'Send'}
            </button>
          </form>
        </section>
      )}

      <button
        type="button"
        aria-label={open ? 'Close AI assistant' : 'Open AI assistant'}
        aria-expanded={open}
        onClick={() => setOpen((value) => !value)}
        className="btn-primary rounded-full px-4 py-2 text-sm shadow-lg"
      >
        {open ? 'Close' : 'AI Assistant'}
      </button>
    </div>
  );
}
