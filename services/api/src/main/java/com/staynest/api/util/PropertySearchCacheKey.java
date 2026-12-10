package com.staynest.api.util;

import com.staynest.api.dto.request.PropertySearchRequest;
import org.springframework.data.domain.Pageable;

import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Builds a stable cache key for {@code property-search} entries from every
 * input that changes the search result: all filter fields, the effective
 * sort ({@code sortBy} on the request — {@code PropertyServiceImpl} derives
 * the pageable sort from it), and the page number/size.
 *
 * <p>Normalisation mirrors {@code PropertySpecification} semantics: city is
 * matched case-insensitively with surrounding whitespace ignored, and a
 * missing {@code sortBy} means the service default ("newest"). Amenity IDs
 * are sorted so the same set always produces the same key regardless of the
 * order the client sent them in. Referenced from the {@code @Cacheable} key
 * SpEL on {@code PropertyServiceImpl.searchProperties}.
 */
public final class PropertySearchCacheKey {

    private PropertySearchCacheKey() {
    }

    public static String search(PropertySearchRequest request, Pageable pageable) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(pageable, "pageable");

        String city = request.getCity() == null
                ? ""
                : request.getCity().trim().toLowerCase();
        String amenityIds = request.getAmenityIds() == null
                ? ""
                : request.getAmenityIds().stream()
                        .filter(Objects::nonNull)
                        .map(Object::toString)
                        .sorted()
                        .collect(Collectors.joining(","));
        String sortBy = request.getSortBy() == null || request.getSortBy().isBlank()
                ? "newest"
                : request.getSortBy().trim();

        return "city=" + city
                + "|checkIn=" + request.getCheckIn()
                + "|checkOut=" + request.getCheckOut()
                + "|guests=" + request.getNumGuests()
                + "|minPrice=" + request.getMinPrice()
                + "|maxPrice=" + request.getMaxPrice()
                + "|type=" + request.getPropertyType()
                + "|amenities=" + amenityIds
                + "|sort=" + sortBy
                + "|page=" + pageable.getPageNumber()
                + "|size=" + pageable.getPageSize();
    }
}
