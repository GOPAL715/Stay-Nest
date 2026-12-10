package com.staynest.api.ai;

import com.staynest.api.enums.PropertyType;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts travel criteria (city, guests, budget, property type) from a
 * free-text chat message such as "villa in Goa under ₹5,000 for 4 guests".
 *
 * <p>This is deliberately a deterministic parser, not another model call:
 * the extracted criteria drive the same {@code PropertyService} search the
 * search page uses, so suggestions are always real, bookable listings —
 * whichever LLM (if any) writes the prose around them. Cities are matched
 * against the cities that actually have active listings, with a built-in
 * dictionary as fallback for a freshly seeded database.
 */
@Component
public class ChatIntentExtractor {

    /** Fallback city dictionary, used when no active listings exist yet. */
    private static final List<String> KNOWN_CITY_FALLBACK = List.of(
            "Goa", "Mumbai", "Delhi", "Bengaluru", "Bangalore", "Chennai", "Hyderabad",
            "Pune", "Jaipur", "Manali", "Rishikesh", "Udaipur", "Kochi", "Kolkata",
            "Ahmedabad", "Lucknow", "Varanasi", "Amritsar", "Shimla", "Darjeeling",
            "Dehradun", "Nainital", "Mysore", "Coimbatore", "Indore", "Nagpur", "Surat");

    private static final Map<String, PropertyType> TYPE_KEYWORDS = Map.ofEntries(
            Map.entry("hotel room", PropertyType.HOTEL_ROOM),
            Map.entry("hotel", PropertyType.HOTEL_ROOM),
            Map.entry("apartment", PropertyType.APARTMENT),
            Map.entry("flat", PropertyType.APARTMENT),
            Map.entry("villa", PropertyType.VILLA),
            Map.entry("studio", PropertyType.STUDIO),
            Map.entry("cabin", PropertyType.CABIN),
            Map.entry("cottage", PropertyType.CABIN),
            Map.entry("house", PropertyType.HOUSE),
            Map.entry("bungalow", PropertyType.HOUSE),
            Map.entry("home", PropertyType.HOUSE));

    private static final Pattern GUESTS_PATTERN = Pattern.compile(
            "(\\d{1,2})\\s*(?:guests?|people|persons?|adults?|travellers?|travelers?)");

    /** Budget with an explicit qualifier: "under ₹5,000", "budget of 8000", "up to Rs. 3,500". */
    private static final Pattern BUDGET_QUALIFIED = Pattern.compile(
            "(?:under|below|within|up to|upto|less than|at most|maximum|max|budget(?: of)?)"
                    + "\\s*(?:\u20B9|rs\\.?|inr|\\$)?\\s*([\\d,]+)");

    /** Budget with an explicit currency symbol but no qualifier: "₹4,999", "Rs 6000". */
    private static final Pattern BUDGET_SYMBOL = Pattern.compile(
            "(?:\u20B9|\\brs\\.?|\\binr\\b)\\s*([\\d,]+)");

    private static final long MAX_REASONABLE_RUPEES = 10_000_000L;

    public ChatIntent extract(String text, Collection<String> knownCities) {
        if (text == null || text.isBlank()) {
            return new ChatIntent(null, null, null, null);
        }
        String normalized = text.toLowerCase();
        return new ChatIntent(
                extractCity(normalized, knownCities),
                extractGuests(normalized),
                extractBudgetPaise(normalized),
                extractType(normalized));
    }

    private String extractCity(String normalized, Collection<String> knownCities) {
        List<String> candidates = (knownCities == null || knownCities.isEmpty())
                ? KNOWN_CITY_FALLBACK
                : knownCities.stream().distinct().toList();
        // Longest first so "New Delhi" wins over "Delhi" when both exist.
        for (String city : candidates.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList()) {
            Pattern pattern = Pattern.compile("\\b" + Pattern.quote(city.toLowerCase()) + "\\b");
            if (pattern.matcher(normalized).find()) {
                return city;
            }
        }
        return null;
    }

    private Integer extractGuests(String normalized) {
        Matcher matcher = GUESTS_PATTERN.matcher(normalized);
        if (!matcher.find()) {
            return null;
        }
        int guests = Integer.parseInt(matcher.group(1));
        return (guests >= 1 && guests <= 50) ? guests : null;
    }

    private Long extractBudgetPaise(String normalized) {
        Matcher matcher = BUDGET_QUALIFIED.matcher(normalized);
        if (!matcher.find()) {
            matcher = BUDGET_SYMBOL.matcher(normalized);
            if (!matcher.find()) {
                return null;
            }
        }
        try {
            long rupees = Long.parseLong(matcher.group(1).replace(",", ""));
            if (rupees <= 0 || rupees > MAX_REASONABLE_RUPEES) {
                return null;
            }
            return rupees * 100;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private PropertyType extractType(String normalized) {
        // Two-word keywords ("hotel room") before their one-word prefixes.
        for (Map.Entry<String, PropertyType> entry : TYPE_KEYWORDS.entrySet().stream()
                .sorted(Comparator.comparingInt((Map.Entry<String, PropertyType> e) -> e.getKey().length()).reversed())
                .toList()) {
            // Optional plural "s" so "hotels"/"villas" match their keywords.
            Pattern pattern = Pattern.compile("\\b" + Pattern.quote(entry.getKey()) + "s?\\b");
            if (pattern.matcher(normalized).find()) {
                return entry.getValue();
            }
        }
        return null;
    }
}
