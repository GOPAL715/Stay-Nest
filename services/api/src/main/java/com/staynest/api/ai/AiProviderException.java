package com.staynest.api.ai;

/**
 * A chat provider failed (not configured, timeout, upstream error).
 * The concierge service catches this and falls back to the demo provider,
 * so a provider outage degrades the chatbot instead of breaking it.
 */
public class AiProviderException extends RuntimeException {

    public AiProviderException(String message) {
        super(message);
    }

    public AiProviderException(String message, Throwable cause) {
        super(message, cause);
    }
}
