package com.staynest.api.ai;

import com.staynest.api.dto.response.AiChatResponse;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;

/**
 * Deterministic, dependency-free concierge: template answers for common
 * questions plus a narration of the real search results the service
 * grounded the turn with.
 *
 * <p>This is the default provider (no API key, no cost, works in every
 * deployment including the free tier) and the fallback when a remote
 * provider is unreachable — the same role {@code DemoPaymentGateway}
 * plays for payments. Its answers are limited by design: it never
 * invents properties, prices, or policies.
 */
@Component
public class DemoAiProvider implements AiChatProvider {

    @Override
    public String name() {
        return "demo";
    }

    @Override
    public String complete(AiChatContext context) {
        String text = context.lastUserMessage().toLowerCase(Locale.ROOT);

        if (isGreeting(text)) {
            return "Hi! I can help you find a stay. Tell me a city, how many guests, "
                    + "and a budget — for example: \"villa in Goa under \u20B95,000 for 4 guests\".";
        }
        if (containsAny(text, "payment", "pay(", "razorpay", "paid", "refund")) {
            return "Payments are handled securely by Razorpay. After a host confirms your booking "
                    + "(instant-book listings confirm immediately), you pay from your trip page; "
                    + "the amount is calculated by StayNest, never typed in by the browser. "
                    + "Refunds are issued back to the original payment method and cannot exceed "
                    + "what you actually paid.";
        }
        if (containsAny(text, "cancel")) {
            return "You can cancel a booking from My Trips. Whether a refund applies depends on the "
                    + "property's cancellation policy (flexible, moderate or strict), which is shown "
                    + "on the property page before you book.";
        }
        if (containsAny(text, "host", "list my", "become a host", "earn")) {
            return "To host, open Become a Host in the customer app (or the staff portal) and create "
                    + "a listing with photos, amenities and pricing. Submit it for review and a "
                    + "property manager will approve it before it becomes searchable.";
        }
        if (containsAny(text, "instant book", "instant-book", "confirm")) {
            return "Listings marked Instant Book are confirmed the moment you book. For Request-to-Book "
                    + "listings the host accepts first — and payment is only taken after confirmation, "
                    + "so you never pay for a stay that was declined.";
        }
        if (containsAny(text, "message", "contact the host", "chat with")) {
            return "You can message the host from a property page or from your trip details. "
                    + "Hosts typically reply within a day.";
        }

        if (!context.suggestions().isEmpty()) {
            return "Here are stays matching " + context.intent().describe() + ":\n"
                    + formatSuggestions(context.suggestions());
        }
        if (context.intent().hasCriteria()) {
            StringBuilder reply = new StringBuilder()
                    .append("I couldn't find stays matching ").append(context.intent().describe())
                    .append(" right now. ");
            if (!context.alternatives().isEmpty()) {
                reply.append("Widening the search, these popular stays might work:\n")
                        .append(formatSuggestions(context.alternatives()));
            } else {
                reply.append("Try a different city, or raise the budget a little.");
            }
            return reply.toString();
        }

        return "I can search stays by city, guests, property type and budget — try "
                + "\"apartment in Mumbai for 2 guests\" or \"cabin in Manali under \u20B93,000\". "
                + "I can also explain payments, refunds, cancellation, and hosting.";
    }

    private String formatSuggestions(List<AiChatResponse.PropertySuggestion> suggestions) {
        StringBuilder builder = new StringBuilder();
        for (AiChatResponse.PropertySuggestion s : suggestions) {
            builder.append("\n\u2022 ").append(s.getTitle())
                    .append(" (").append(s.getCity()).append(") \u2014 \u20B9")
                    .append(String.format("%,d", s.getBasePricePerNight() / 100))
                    .append("/night, sleeps ").append(s.getMaxGuests());
        }
        return builder.toString();
    }

    private boolean isGreeting(String text) {
        String trimmed = text.trim();
        return trimmed.equals("hi") || trimmed.equals("hello") || trimmed.equals("hey")
                || trimmed.startsWith("hi ") || trimmed.startsWith("hello ")
                || trimmed.startsWith("hey ");
    }

    private boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}
