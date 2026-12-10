package com.staynest.api.ai;

import com.staynest.api.dto.response.AiChatResponse;

import java.util.List;

/**
 * Everything a provider needs to answer one turn: the conversation so far,
 * the criteria extracted from the latest user message, and the real
 * properties the search layer found for those criteria.
 *
 * <p>Suggestions travel alongside the reply (never only inside the prose),
 * so the frontend renders them as cards with working links regardless of
 * which provider wrote the text — and a provider can never hallucinate a
 * listing the UI then links to.
 */
public record AiChatContext(
        List<AiConversationMessage> messages,
        ChatIntent intent,
        List<AiChatResponse.PropertySuggestion> suggestions,
        List<AiChatResponse.PropertySuggestion> alternatives) {

    /** The user's latest message text (the conversation always ends with one). */
    public String lastUserMessage() {
        return messages.get(messages.size() - 1).content();
    }

    public record AiConversationMessage(String role, String content) {}
}
