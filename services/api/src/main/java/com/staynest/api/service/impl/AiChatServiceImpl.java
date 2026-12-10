package com.staynest.api.service.impl;

import com.staynest.api.ai.AiChatContext;
import com.staynest.api.ai.AiChatProvider;
import com.staynest.api.ai.AiProviderException;
import com.staynest.api.ai.ChatIntent;
import com.staynest.api.ai.ChatIntentExtractor;
import com.staynest.api.ai.DemoAiProvider;
import com.staynest.api.dto.request.AiChatRequest;
import com.staynest.api.dto.request.AiChatMessageRequest;
import com.staynest.api.dto.request.PropertySearchRequest;
import com.staynest.api.dto.response.AiChatResponse;
import com.staynest.api.dto.response.PropertySummaryResponse;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.exception.RateLimitExceededException;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.service.AiChatService;
import com.staynest.api.service.PropertyService;
import com.staynest.api.service.RateLimitService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Concierge orchestration:
 *
 * <ol>
 *   <li>rate-limit per user (the same fixed-window counters as auth);</li>
 *   <li>extract travel criteria from the latest message and run the real
 *       property search — suggestions are DB facts, not model output;</li>
 *   <li>ask the configured provider for prose. The demo provider is the
 *       default and the universal fallback: a remote LLM outage or a
 *       missing API key degrades to template answers, never to a 500.</li>
 * </ol>
 */
@Service
@Slf4j
public class AiChatServiceImpl implements AiChatService {

    private static final int MAX_SUGGESTIONS = 3;
    private static final int SEARCH_PAGE_SIZE = 12;

    private final PropertyService propertyService;
    private final PropertyRepository propertyRepository;
    private final ChatIntentExtractor intentExtractor;
    private final List<AiChatProvider> providers;
    private final DemoAiProvider demoProvider;
    private final RateLimitService rateLimitService;

    @Value("${app.ai.provider:demo}")
    private String configuredProvider;

    @Value("${app.ai.rate-limit.max-requests:20}")
    private int maxRequests;

    @Value("${app.ai.rate-limit.window-seconds:60}")
    private long windowSeconds;

    public AiChatServiceImpl(PropertyService propertyService,
                             PropertyRepository propertyRepository,
                             ChatIntentExtractor intentExtractor,
                             List<AiChatProvider> providers,
                             DemoAiProvider demoProvider,
                             RateLimitService rateLimitService) {
        this.propertyService = propertyService;
        this.propertyRepository = propertyRepository;
        this.intentExtractor = intentExtractor;
        this.providers = providers;
        this.demoProvider = demoProvider;
        this.rateLimitService = rateLimitService;
    }

    @Override
    public AiChatResponse chat(UUID userId, AiChatRequest request) {
        List<AiChatMessageRequest> messages = request.getMessages();
        if (messages == null || messages.isEmpty()) {
            throw new BusinessRuleException("At least one message is required");
        }
        AiChatMessageRequest last = messages.get(messages.size() - 1);
        if (!"user".equals(last.getRole())) {
            throw new BusinessRuleException("The last message must be from the user");
        }

        String rateLimitKey = rateLimitService.chatKey(userId.toString());
        if (!rateLimitService.tryAcquire(rateLimitKey, maxRequests, windowSeconds)) {
            throw new RateLimitExceededException(
                    "You're sending messages too quickly. Please wait a moment and try again.",
                    rateLimitService.retryAfterSeconds(rateLimitKey));
        }

        ChatIntent intent = intentExtractor.extract(
                last.getContent(), propertyRepository.findDistinctCitiesByStatus(PropertyStatus.ACTIVE));

        List<AiChatResponse.PropertySuggestion> suggestions = List.of();
        List<AiChatResponse.PropertySuggestion> alternatives = List.of();
        if (intent.hasCriteria()) {
            suggestions = toSuggestions(search(intent));
            if (suggestions.isEmpty()) {
                alternatives = toSuggestions(search(new ChatIntent(null, null, null, null)));
            }
        }

        AiChatContext context = new AiChatContext(
                messages.stream()
                        .map(m -> new AiChatContext.AiConversationMessage(m.getRole(), m.getContent()))
                        .toList(),
                intent, suggestions, alternatives);

        AiChatProvider provider = resolveProvider();
        String reply;
        String providerName = provider.name();
        try {
            reply = provider.complete(context);
        } catch (AiProviderException e) {
            log.warn("AI provider [{}] unavailable, falling back to demo provider: {}",
                    providerName, e.getMessage());
            reply = demoProvider.complete(context);
            providerName = demoProvider.name();
        }

        return AiChatResponse.builder()
                .reply(reply)
                .suggestions(suggestions)
                .demoMode(demoProvider.name().equals(providerName))
                .provider(providerName)
                .build();
    }

    private AiChatProvider resolveProvider() {
        for (AiChatProvider provider : providers) {
            if (provider.name().equalsIgnoreCase(configuredProvider)) {
                return provider;
            }
        }
        // "ollama" is the common local case of the openai-compatible API:
        // Ollama serves the same chat-completions shape on :11434/v1.
        if ("ollama".equalsIgnoreCase(configuredProvider)) {
            for (AiChatProvider provider : providers) {
                if ("openai-compatible".equalsIgnoreCase(provider.name())) {
                    return provider;
                }
            }
        }
        return demoProvider;
    }

    private List<PropertySummaryResponse> search(ChatIntent intent) {
        PropertySearchRequest searchRequest = PropertySearchRequest.builder()
                .city(intent.city())
                .numGuests(intent.guests())
                .maxPrice(intent.maxPricePaise())
                .propertyType(intent.propertyType())
                .sortBy(intent.maxPricePaise() != null ? "price_asc" : "newest")
                .build();
        return propertyService.searchProperties(searchRequest, PageRequest.of(0, SEARCH_PAGE_SIZE))
                .getContent();
    }

    private List<AiChatResponse.PropertySuggestion> toSuggestions(
            List<PropertySummaryResponse> summaries) {
        return summaries.stream()
                .limit(MAX_SUGGESTIONS)
                .map(s -> AiChatResponse.PropertySuggestion.builder()
                        .id(s.getId())
                        .title(s.getTitle())
                        .city(s.getCity())
                        .propertyType(s.getPropertyType() == null ? null : s.getPropertyType().name())
                        .basePricePerNight(s.getBasePricePerNight())
                        .maxGuests(s.getMaxGuests())
                        .coverPhotoUrl(s.getCoverPhotoUrl())
                        .build())
                .toList();
    }
}
