package com.staynest.api.mapper;

import com.staynest.api.dto.response.AmenityResponse;
import com.staynest.api.dto.response.PropertyAvailabilityResponse;
import com.staynest.api.dto.response.PropertyPhotoResponse;
import com.staynest.api.dto.response.PropertyResponse;
import com.staynest.api.entity.Amenity;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.PropertyAvailability;
import com.staynest.api.entity.PropertyPhoto;
import com.staynest.api.entity.User;
import com.staynest.api.enums.AvailabilityBlockReason;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.UserRole;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Direct tests for the MapStruct-generated PropertyMapperImpl. Every
 * service test mocks this mapper, which left 83 of 112 generated lines
 * uncovered — including the cover-photo selection rule, which is real
 * logic (in the interface default method), not generated boilerplate.
 */
class PropertyMapperTest {

    private final PropertyMapper mapper = new PropertyMapperImpl();

    private User host() {
        User u = User.builder()
                .email("host@example.com")
                .firstName("Hari")
                .lastName("Host")
                .profilePictureUrl("https://img.example.com/hari.png")
                .role(UserRole.HOST)
                .createdAt(Instant.parse("2026-01-01T00:00:00Z"))
                .build();
        u.setId(UUID.randomUUID());
        return u;
    }

    private PropertyPhoto photo(String url, boolean cover, int order) {
        PropertyPhoto p = PropertyPhoto.builder().url(url).isCover(cover).displayOrder(order).build();
        p.setId(UUID.randomUUID());
        return p;
    }

    private Property property(List<PropertyPhoto> photos) {
        Instant now = Instant.parse("2026-06-01T10:00:00Z");
        Property property = Property.builder()
                .host(host())
                .title("Sea Villa")
                .description("Beachfront")
                .addressLine1("1 Beach Rd")
                .city("Goa")
                .state("GA")
                .country("India")
                .postalCode("403001")
                .latitude(new BigDecimal("15.4909"))
                .longitude(new BigDecimal("73.8278"))
                .maxGuests(6)
                .bedrooms(3)
                .bathrooms(new BigDecimal("2.5"))
                .beds(4)
                .basePricePerNight(500000L)
                .cleaningFee(100000L)
                .serviceFeePercent(BigDecimal.TEN)
                .status(PropertyStatus.ACTIVE)
                .photos(photos)
                .amenities(Set.of(Amenity.builder().name("Pool").icon("pool").category("Luxury").build()))
                .createdAt(now)
                .updatedAt(now)
                .build();
        property.setId(UUID.randomUUID());
        return property;
    }

    @Test
    void toPropertyResponseMapsFullGraph() {
        Property property = property(List.of(
                photo("https://img.example.com/1.jpg", false, 0),
                photo("https://img.example.com/2.jpg", true, 1)));

        PropertyResponse response = mapper.toPropertyResponse(property);

        assertThat(response.getId()).isEqualTo(property.getId());
        assertThat(response.getTitle()).isEqualTo("Sea Villa");
        assertThat(response.getCity()).isEqualTo("Goa");
        assertThat(response.getStatus()).isEqualTo(PropertyStatus.ACTIVE);
        assertThat(response.getBasePricePerNight()).isEqualTo(500000L);
        assertThat(response.getCreatedAt()).isEqualTo(property.getCreatedAt());
        assertThat(response.getHost().getFirstName()).isEqualTo("Hari");
        assertThat(response.getHost().getLastName()).isEqualTo("Host");
        assertThat(response.getHost().getProfilePictureUrl()).isEqualTo("https://img.example.com/hari.png");
        assertThat(response.getPhotos()).hasSize(2);
        assertThat(response.getPhotos().get(1).isCover()).isTrue();
        assertThat(response.getAmenities()).extracting(AmenityResponse::getName).containsExactly("Pool");
    }

    @Test
    void summaryUsesCoverPhotoWhenPresent() {
        var summary = mapper.toPropertySummaryResponse(property(List.of(
                photo("https://img.example.com/first.jpg", false, 0),
                photo("https://img.example.com/cover.jpg", true, 1))));

        assertThat(summary.getCoverPhotoUrl()).isEqualTo("https://img.example.com/cover.jpg");
        assertThat(summary.getHostFirstName()).isEqualTo("Hari");
        assertThat(summary.getHostLastName()).isEqualTo("Host");
        assertThat(summary.getTitle()).isEqualTo("Sea Villa");
    }

    @Test
    void summaryFallsBackToFirstPhotoWhenNoneMarkedCover() {
        var summary = mapper.toPropertySummaryResponse(property(List.of(
                photo("https://img.example.com/first.jpg", false, 0),
                photo("https://img.example.com/second.jpg", false, 1))));

        assertThat(summary.getCoverPhotoUrl()).isEqualTo("https://img.example.com/first.jpg");
    }

    @Test
    void summaryHasNullCoverPhotoWhenNoPhotos() {
        assertThat(mapper.toPropertySummaryResponse(property(List.of())).getCoverPhotoUrl()).isNull();
        assertThat(mapper.extractCoverPhotoUrl(property(null))).isNull();
    }

    @Test
    void amenityAndPhotoAndAvailabilityMappings() {
        AmenityResponse amenity = mapper.toAmenityResponse(
                Amenity.builder().name("WiFi").icon("wifi").category("Connectivity").build());
        assertThat(amenity.getName()).isEqualTo("WiFi");
        assertThat(amenity.getIcon()).isEqualTo("wifi");
        assertThat(amenity.getCategory()).isEqualTo("Connectivity");

        PropertyPhotoResponse photoResponse = mapper.toPropertyPhotoResponse(
                photo("https://img.example.com/a.jpg", true, 3));
        assertThat(photoResponse.getUrl()).isEqualTo("https://img.example.com/a.jpg");
        assertThat(photoResponse.isCover()).isTrue();
        assertThat(photoResponse.getDisplayOrder()).isEqualTo(3);

        PropertyAvailability availability = PropertyAvailability.builder()
                .startDate(LocalDate.of(2026, 8, 1))
                .endDate(LocalDate.of(2026, 8, 5))
                .reason(AvailabilityBlockReason.BLOCKED)
                .build();
        availability.setId(UUID.randomUUID());

        PropertyAvailabilityResponse availabilityResponse = mapper.toPropertyAvailabilityResponse(availability);
        assertThat(availabilityResponse.getId()).isEqualTo(availability.getId());
        assertThat(availabilityResponse.getStartDate()).isEqualTo(LocalDate.of(2026, 8, 1));
        assertThat(availabilityResponse.getEndDate()).isEqualTo(LocalDate.of(2026, 8, 5));
        assertThat(availabilityResponse.getReason()).isEqualTo(AvailabilityBlockReason.BLOCKED);
    }

    @Test
    void nullInputsMapToNull() {
        assertThat(mapper.toPropertyResponse(null)).isNull();
        assertThat(mapper.toPropertySummaryResponse(null)).isNull();
        assertThat(mapper.toAmenityResponse(null)).isNull();
        assertThat(mapper.toPropertyPhotoResponse(null)).isNull();
        assertThat(mapper.toPropertyAvailabilityResponse(null)).isNull();
        assertThat(mapper.toHostSummary(null)).isNull();
    }

    @Test
    void propertyWithoutHostMapsWithNullHostFields() {
        // Builder-created property with no host/photos/amenities assigned:
        // generated null-checks must yield nulls instead of NPEs.
        Property bare = Property.builder().title("Hostless").city("Goa").status(PropertyStatus.ACTIVE).build();
        bare.setId(UUID.randomUUID());

        var summary = mapper.toPropertySummaryResponse(bare);
        assertThat(summary.getHostFirstName()).isNull();
        assertThat(summary.getHostLastName()).isNull();
        assertThat(summary.getCoverPhotoUrl()).isNull();

        var detail = mapper.toPropertyResponse(bare);
        assertThat(detail.getHost()).isNull();
        assertThat(detail.getPhotos()).isNull();
        assertThat(detail.getAmenities()).isNull();
    }
}
