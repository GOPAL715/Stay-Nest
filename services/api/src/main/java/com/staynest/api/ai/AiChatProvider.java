package com.staynest.api.ai;

/**
 * A source of concierge replies. Two implementations exist, mirroring the
 * payment gateway split: {@link DemoAiProvider} (deterministic, no network,
 * no credentials — always available) and
 * {@link OpenAiCompatibleAiProvider} (a real LLM behind any
 * OpenAI-compatible chat-completions endpoint, enabled by configuration).
 *
 * <p>Implementations receive already-grounded context (real search
 * results) and return prose only; the service attaches the suggestions.
 */
public interface AiChatProvider {

    /** Stable identifier echoed in the API response: "demo" or "openai-compatible". */
    String name();

    /** Produce the assistant's reply text for this conversation context. */
    String complete(AiChatContext context);
}
