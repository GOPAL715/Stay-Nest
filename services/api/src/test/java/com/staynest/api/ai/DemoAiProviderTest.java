package com.staynest.api.ai;

import com.staynest.api.dto.response.AiChatResponse;
import com.staynest.api.enums.PropertyType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Direct tests for DemoAiProvider's template branches (JaCoCo: 14 missed
 * lines — cancel/host/message topics and the no-match alternatives path
 * were unreachable through the service tests). Priority order matters:
 * greeting → payments → cancel → hosting → instant-book → messaging →
 * suggestions → criteria-with-alternatives → generic help.
 */
class DemoAiProviderTest {

    private final DemoAiProvider provider = new DemoAiProvider();

    private AiChatContext context(String lastMessage) {
        return new AiChatContext(
                List.of(new AiChatContext.AiConversationMessage("user", lastMessage)),
                new ChatIntent(null, null, null, null),
                List.of(), List.of());
    }

    private AiChatContext context(String lastMessage, ChatIntent intent,
                                  List<AiChatResponse.PropertySuggestion> suggestions,
                                  List<AiChatResponse.PropertySuggestion> alternatives) {
        return new AiChatContext(
                List.of(new AiChatContext.AiConversationMessage("user", lastMessage)),
                intent, suggestions, alternatives);
    }

    private AiChatResponse.PropertySuggestion suggestion(String title, long pricePaise) {
        return AiChatResponse.PropertySuggestion.builder()
                .id(UUID.randomUUID()).title(title).city("Goa").propertyType("VILLA")
                .basePricePerNight(pricePaise).maxGuests(4).build();
    }

    @Test
    void nameIsDemo() {
        assertThat(provider.name()).isEqualTo("demo");
    }

    @Test
    void greetingVariants() {
        for (String greeting : List.of("hi", "Hello there", "hey")) {
            assertThat(provider.complete(context(greeting))).contains("find a stay");
        }
    }

    @Test
    void paymentAndRefundQuestionsGetPaymentAnswer() {
        assertThat(provider.complete(context("how do refunds work?"))).contains("Razorpay");
        assertThat(provider.complete(context("when will I be charged? paid via card?"))).contains("never typed in by the browser");
    }

    @Test
    void cancellationQuestionExplainsPolicies() {
        assertThat(provider.complete(context("how do I cancel my trip?")))
                .contains("My Trips").contains("flexible, moderate or strict");
    }

    @Test
    void hostingQuestionExplainsBecomingHost() {
        assertThat(provider.complete(context("I want to earn by hosting my flat")))
                .contains("Become a Host").contains("Submit it for review");
    }

    @Test
    void instantBookQuestionExplainsConfirmationOrder() {
        assertThat(provider.complete(context("what does instant book mean?")))
                .contains("Instant Book").contains("never pay for a stay that was declined");
    }

    @Test
    void messagingQuestionExplainsContactingHost() {
        // NB: "chat with" avoids the earlier hosting branch (which matches "host").
        assertThat(provider.complete(context("can I chat with the owner?")))
                .contains("message the host");
    }

    @Test
    void suggestionsAreNarratedWithPrices() {
        ChatIntent intent = new ChatIntent("Goa", 4, 500000L, PropertyType.VILLA);

        String reply = provider.complete(context("villa in Goa under ₹5,000 for 4 guests", intent,
                List.of(suggestion("Sea Villa", 450000L)), List.of()));

        assertThat(reply).contains("Here are stays matching")
                .contains("Sea Villa").contains("Goa").contains("₹4,500/night").contains("sleeps 4");
    }

    @Test
    void noMatchWithAlternativesSuggestsWidenedResults() {
        ChatIntent intent = new ChatIntent("Atlantis", null, null, null);

        String reply = provider.complete(context("stays in Atlantis", intent,
                List.of(), List.of(suggestion("Fallback Villa", 300000L))));

        assertThat(reply).contains("couldn't find")
                .contains("Widening the search")
                .contains("Fallback Villa");
    }

    @Test
    void noMatchWithoutAlternativesSuggestsAdjustingCriteria() {
        ChatIntent intent = new ChatIntent("Atlantis", 2, null, null);

        String reply = provider.complete(context("stays in Atlantis for 2", intent, List.of(), List.of()));

        assertThat(reply).contains("couldn't find").contains("Try a different city");
    }

    @Test
    void noCriteriaNoSuggestionsGivesGenericHelp() {
        String reply = provider.complete(context("show me something nice"));

        assertThat(reply).contains("I can search stays by city");
    }
}
