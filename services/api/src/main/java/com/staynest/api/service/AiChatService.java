package com.staynest.api.service;

import com.staynest.api.dto.request.AiChatRequest;
import com.staynest.api.dto.response.AiChatResponse;

import java.util.UUID;

/**
 * AI concierge: answers one conversation turn, grounded in live property
 * search results. Provider selection and fallback live in the impl.
 */
public interface AiChatService {

    AiChatResponse chat(UUID userId, AiChatRequest request);
}
