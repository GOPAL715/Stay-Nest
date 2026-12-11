package com.staynest.api.ai;

import com.staynest.api.enums.PropertyType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChatIntentExtractorTest {

    private final ChatIntentExtractor extractor = new ChatIntentExtractor();

    @Test
    void extractsCityGuestsBudgetAndTypeFromOneMessage() {
        ChatIntent intent = extractor.extract(
                "Find a villa in Goa under \u20B95,000 for 4 guests", List.of("Goa", "Mumbai"));

        assertThat(intent.city()).isEqualTo("Goa");
        assertThat(intent.guests()).isEqualTo(4);
        assertThat(intent.maxPricePaise()).isEqualTo(500_000L);
        assertThat(intent.propertyType()).isEqualTo(PropertyType.VILLA);
        assertThat(intent.hasCriteria()).isTrue();
    }

    @Test
    void parsesBudgetWithRupeesSymbolAndNoQualifier() {
        ChatIntent intent = extractor.extract("stay in Pune within Rs 3000", List.of("Pune"));

        assertThat(intent.maxPricePaise()).isEqualTo(300_000L);
    }

    @Test
    void prefersLongestCityMatch() {
        ChatIntent intent = extractor.extract(
                "hotels in New Delhi", List.of("Delhi", "New Delhi"));

        assertThat(intent.city()).isEqualTo("New Delhi");
        assertThat(intent.propertyType()).isEqualTo(PropertyType.HOTEL_ROOM);
    }

    @Test
    void fallsBackToBuiltInCityDictionaryWhenNoListingsExist() {
        ChatIntent intent = extractor.extract("cabin in Manali for 2 people", List.of());

        assertThat(intent.city()).isEqualTo("Manali");
        assertThat(intent.propertyType()).isEqualTo(PropertyType.CABIN);
        assertThat(intent.guests()).isEqualTo(2);
    }

    @Test
    void greetingHasNoCriteria() {
        ChatIntent intent = extractor.extract("hello there", List.of("Goa"));

        assertThat(intent.hasCriteria()).isFalse();
        assertThat(intent.city()).isNull();
        assertThat(intent.guests()).isNull();
        assertThat(intent.maxPricePaise()).isNull();
        assertThat(intent.propertyType()).isNull();
    }

    @Test
    void ignoresImplausibleGuestCountsAndBudgets() {
        ChatIntent intent = extractor.extract(
                "place for 99 guests under \u20B999999999", List.of());

        assertThat(intent.guests()).isNull();
        assertThat(intent.maxPricePaise()).isNull();
    }

    @Test
    void nullAndBlankTextYieldEmptyIntent() {
        assertThat(extractor.extract(null, List.of("Goa")).hasCriteria()).isFalse();
        assertThat(extractor.extract("   ", List.of("Goa")).hasCriteria()).isFalse();
    }

    @Test
    void commaOnlyBudgetIsIgnoredNotAnError() {
        // "under ₹," matches the budget pattern with a comma-only capture:
        // stripping commas leaves "", which fails to parse — the extractor
        // must swallow that (NumberFormatException branch) and return no
        // budget rather than blowing up the chat request. Guests still parse.
        ChatIntent intent = extractor.extract("villa under \u20B9, for 2 guests", List.of("Goa"));

        assertThat(intent.maxPricePaise()).isNull();
        assertThat(intent.guests()).isEqualTo(2);
    }

    @Test
    void describeSingularGuestAndEmptyIntent() {
        assertThat(new ChatIntent(null, 1, null, null).describe()).isEqualTo("for 1 guest");
        assertThat(new ChatIntent(null, null, null, null).describe()).isEqualTo("stays");
        assertThat(new ChatIntent(null, null, null, null).hasCriteria()).isFalse();
    }
}
