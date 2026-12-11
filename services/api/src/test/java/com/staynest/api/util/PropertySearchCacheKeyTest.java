package com.staynest.api.util;

import com.staynest.api.dto.request.PropertySearchRequest;
import com.staynest.api.dto.response.AmenityResponse;
import com.staynest.api.dto.response.PropertyResponse;
import com.staynest.api.dto.response.PropertySummaryResponse;
import com.staynest.api.enums.PropertyType;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.redis.serializer.GenericJacksonJsonRedisSerializer;
import org.springframework.data.redis.serializer.RedisSerializer;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class PropertySearchCacheKeyTest {

    private static final UUID AMENITY_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final UUID AMENITY_B = UUID.fromString("22222222-2222-2222-2222-222222222222");

    @Test
    void sameFiltersProduceSameKeyRegardlessOfAmenityOrderAndCityCase() {
        PropertySearchRequest first = PropertySearchRequest.builder()
                .city("  Mumbai ")
                .amenityIds(Set.of(AMENITY_B, AMENITY_A))
                .sortBy("price_asc")
                .build();
        PropertySearchRequest second = PropertySearchRequest.builder()
                .city("mumbai")
                .amenityIds(Set.of(AMENITY_A, AMENITY_B))
                .sortBy(" price_asc ")
                .build();

        assertThat(PropertySearchCacheKey.search(first, PageRequest.of(0, 20)))
                .isEqualTo(PropertySearchCacheKey.search(second, PageRequest.of(0, 20)));
    }

    @Test
    void differentPageOrFilterProducesDifferentKey() {
        PropertySearchRequest request = PropertySearchRequest.builder().city("Goa").build();

        assertThat(PropertySearchCacheKey.search(request, PageRequest.of(0, 20)))
                .isNotEqualTo(PropertySearchCacheKey.search(request, PageRequest.of(1, 20)));
        assertThat(PropertySearchCacheKey.search(request, PageRequest.of(0, 20)))
                .isNotEqualTo(PropertySearchCacheKey.search(
                        PropertySearchRequest.builder().city("Pune").build(), PageRequest.of(0, 20)));
    }

    @Test
    void blankSortByAlsoUsesServiceDefaultNewest() {
        String withBlankSort = PropertySearchCacheKey.search(
                PropertySearchRequest.builder().sortBy("   ").build(), PageRequest.of(0, 10));
        String withNewestSort = PropertySearchCacheKey.search(
                PropertySearchRequest.builder().sortBy("newest").build(), PageRequest.of(0, 10));

        assertThat(withBlankSort).isEqualTo(withNewestSort);
    }

    @Test
    void missingSortByUsesServiceDefaultNewest() {
        String withNullSort = PropertySearchCacheKey.search(
                PropertySearchRequest.builder().build(), PageRequest.of(0, 10));
        String withNewestSort = PropertySearchCacheKey.search(
                PropertySearchRequest.builder().sortBy("newest").build(), PageRequest.of(0, 10));

        assertThat(withNullSort).isEqualTo(withNewestSort);
    }

    // Mirrors the serializer built in RedisConfig.redisCacheManager.
    private static RedisSerializer<Object> redisSerializer() {
        return GenericJacksonJsonRedisSerializer.builder()
                .enableUnsafeDefaultTyping()
                .customize(builder -> builder.findAndAddModules())
                .build();
    }

    /**
     * A {@code PageImpl} itself cannot be the cached value — it has no
     * Jackson creator, so the Redis serializer writes it but cannot read it
     * back. The cache therefore stores {@link CachedPropertySearchPage};
     * this proves that wrapper (content, totals, paging and sort) survives
     * the real serializer, or the first cache hit in production would fail
     * instead of answering.
     */
    @Test
    void cachedSearchPageRoundTripsThroughTheRedisSerializer() {
        RedisSerializer<Object> serializer = redisSerializer();

        PropertySummaryResponse summary = PropertySummaryResponse.builder()
                .id(UUID.fromString("33333333-3333-3333-3333-333333333333"))
                .title("Sea-facing villa")
                .propertyType(PropertyType.VILLA)
                .city("Goa")
                .basePricePerNight(250000L)
                .latitude(new BigDecimal("15.4909"))
                .longitude(new BigDecimal("73.8278"))
                .build();
        Page<PropertySummaryResponse> page = new PageImpl<>(
                List.of(summary),
                PageRequest.of(1, 20, Sort.by("basePricePerNight").ascending()), 21);

        byte[] serialized = serializer.serialize(CachedPropertySearchPage.from(page));
        assertThat(serialized).isNotNull();

        Object restored = serializer.deserialize(serialized);
        assertThat(restored).isInstanceOf(CachedPropertySearchPage.class);
        Page<PropertySummaryResponse> restoredPage =
                ((CachedPropertySearchPage) restored).toPage();
        assertThat(restoredPage.getTotalElements()).isEqualTo(21);
        assertThat(restoredPage.getNumber()).isEqualTo(1);
        assertThat(restoredPage.getSize()).isEqualTo(20);
        assertThat(restoredPage.getContent()).hasSize(1);
        assertThat(restoredPage.getContent().get(0).getTitle()).isEqualTo("Sea-facing villa");
        assertThat(restoredPage.getContent().get(0).getCity()).isEqualTo("Goa");
        assertThat(restoredPage.getSort().getOrderFor("basePricePerNight").getDirection())
                .isEqualTo(Sort.Direction.ASC);
        // Also prove the payload is real JSON text, not an opaque Java blob.
        assertThat(new String(serialized, StandardCharsets.UTF_8)).contains("Sea-facing villa");
    }

    /** The {@code property-detail} cache stores this DTO directly. */
    @Test
    void propertyDetailRoundTripsThroughTheRedisSerializer() {
        RedisSerializer<Object> serializer = redisSerializer();

        PropertyResponse detail = PropertyResponse.builder()
                .id(UUID.fromString("44444444-4444-4444-4444-444444444444"))
                .title("Hill-view cabin")
                .city("Manali")
                .amenities(Set.of(AmenityResponse.builder().name("WiFi").build()))
                .build();

        Object restored = serializer.deserialize(serializer.serialize(detail));

        assertThat(restored).isInstanceOf(PropertyResponse.class);
        PropertyResponse restoredDetail = (PropertyResponse) restored;
        assertThat(restoredDetail.getTitle()).isEqualTo("Hill-view cabin");
        assertThat(restoredDetail.getAmenities()).extracting(AmenityResponse::getName)
                .containsExactly("WiFi");
    }

    /** The {@code amenities} cache stores this list directly. */
    @Test
    void amenityListRoundTripsThroughTheRedisSerializer() {
        RedisSerializer<Object> serializer = redisSerializer();
        List<AmenityResponse> amenities = new ArrayList<>(List.of(
                AmenityResponse.builder().name("WiFi").icon("wifi").category("Connectivity").build(),
                AmenityResponse.builder().name("Pool").build()));

        Object restored = serializer.deserialize(serializer.serialize(amenities));

        assertThat(restored).isInstanceOf(List.class);
        @SuppressWarnings("unchecked")
        List<AmenityResponse> restoredList = (List<AmenityResponse>) restored;
        assertThat(restoredList).extracting(AmenityResponse::getName)
                .containsExactly("WiFi", "Pool");
    }
}
