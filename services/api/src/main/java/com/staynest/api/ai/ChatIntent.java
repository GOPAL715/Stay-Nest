package com.staynest.api.ai;

import com.staynest.api.enums.PropertyType;

import java.util.StringJoiner;

/**
 * Travel criteria extracted from one user message.
 *
 * <p>Every field is nullable: absence means "the user did not say", which
 * the search layer treats as unconstrained — exactly like the optional
 * filters on {@code GET /api/v1/properties}. Money is carried in paise to
 * match {@code PropertySearchRequest}, the one monetary representation the
 * rest of the API uses.
 */
public record ChatIntent(
        String city,
        Integer guests,
        Long maxPricePaise,
        PropertyType propertyType) {

    /** True when the user expressed at least one searchable criterion. */
    public boolean hasCriteria() {
        return city != null || guests != null || maxPricePaise != null || propertyType != null;
    }

    /** Human-readable restatement for demo replies and the LLM system prompt. */
    public String describe() {
        StringJoiner joiner = new StringJoiner(", ", "", "");
        if (propertyType != null) {
            joiner.add(propertyType.name().toLowerCase().replace('_', ' '));
        }
        if (city != null) {
            joiner.add("in " + city);
        }
        if (guests != null) {
            joiner.add("for " + guests + (guests == 1 ? " guest" : " guests"));
        }
        if (maxPricePaise != null) {
            joiner.add("under \u20B9" + String.format("%,d", maxPricePaise / 100) + " per night");
        }
        String description = joiner.toString();
        return description.isEmpty() ? "stays" : description;
    }
}
