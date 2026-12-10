import { apiFetch } from './apiFetch';
import type { AiChatMessage, AiChatResponse, ApiEnvelope } from '../types/api';
import { formatApiErrorMessage } from '../utils/apiError';

/**
 * AI concierge client.
 *
 * Sends the whole (bounded) conversation to POST /api/v1/ai/chat; the
 * server extracts travel criteria from the last user message, searches
 * real listings, and returns prose plus structured suggestions the widget
 * renders as cards. Authenticated via the normal in-memory access token —
 * the endpoint is not CSRF-protected because it is not cookie-authenticated.
 */
export async function sendAiChat(messages: AiChatMessage[]): Promise<AiChatResponse> {
  const res = await apiFetch('/api/v1/ai/chat', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ messages }),
  });
  const json = (await res.json()) as ApiEnvelope<AiChatResponse>;
  if (!res.ok || !json.success) {
    throw new Error(formatApiErrorMessage(json));
  }
  return json.data;
}
