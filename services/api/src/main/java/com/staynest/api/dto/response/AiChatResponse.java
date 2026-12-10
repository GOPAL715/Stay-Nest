package com.staynest.api.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.util.List;
import java.util.UUID;

@Getter
@Builder
@AllArgsConstructor
@Schema(description = "AI concierge reply, with property suggestions grounded in live search results")
public class AiChatResponse {

    @Schema(description = "Assistant reply text (plain text, may contain line breaks)")
    private String reply;

    @Schema(description = "Properties matching the user's criteria, cheapest/best first (max 3)")
    private List<PropertySuggestion> suggestions;

    @Schema(description = "True when answered by the built-in demo provider rather than a live LLM")
    private boolean demoMode;

    @Schema(description = "Provider that produced the reply: demo or openai-compatible")
    private String provider;

    /** A single property the concierge is recommending. */
    @Getter
    @Builder
    @AllArgsConstructor
    public static class PropertySuggestion {
        private UUID id;
        private String title;
        private String city;
        private String propertyType;
        private long basePricePerNight;
        private int maxGuests;
        private String coverPhotoUrl;
    }
}
