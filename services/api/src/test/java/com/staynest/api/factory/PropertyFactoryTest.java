package com.staynest.api.factory;

import com.staynest.api.dto.request.CreatePropertyRequest;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingMode;
import com.staynest.api.enums.CancellationPolicy;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PropertyFactory had no tests (JaCoCo: 24/25 lines missed) — it owns the
 * draft defaults every new listing starts from: trimmed strings, DRAFT
 * status, cleaning fee defaulting to 0, and the 10% platform fee default.
 */
class PropertyFactoryTest {

    private final PropertyFactory factory = new PropertyFactory();

    private CreatePropertyRequest request(Long cleaningFee) {
        return CreatePropertyRequest.builder()
                .title("  Hill Cabin  ")
                .description("  Cozy cabin  ")
                .propertyType(PropertyType.CABIN)
                .addressLine1("  1 Pine Lane  ")
                .addressLine2("Near the lake")
                .city("  Manali  ")
                .state("  HP  ")
                .country("  India  ")
                .postalCode("175131")
                .latitude(new BigDecimal("32.2396"))
                .longitude(new BigDecimal("77.1887"))
                .maxGuests(4)
                .bedrooms(2)
                .bathrooms(new BigDecimal("1.5"))
                .beds(3)
                .basePricePerNight(300000L)
                .cleaningFee(cleaningFee)
                .bookingMode(BookingMode.REQUEST_TO_BOOK)
                .cancellationPolicy(CancellationPolicy.MODERATE)
                .build();
    }

    private User host() {
        return User.builder().email("host@example.com").firstName("Hari").build();
    }

    @Test
    void createsDraftWithTrimmedFieldsAndDefaults() {
        User host = host();

        Property draft = factory.createDraft(request(null), host);

        assertThat(draft.getHost()).isEqualTo(host);
        assertThat(draft.getTitle()).isEqualTo("Hill Cabin");
        assertThat(draft.getDescription()).isEqualTo("Cozy cabin");
        assertThat(draft.getAddressLine1()).isEqualTo("1 Pine Lane");
        assertThat(draft.getAddressLine2()).isEqualTo("Near the lake");
        assertThat(draft.getCity()).isEqualTo("Manali");
        assertThat(draft.getState()).isEqualTo("HP");
        assertThat(draft.getCountry()).isEqualTo("India");
        assertThat(draft.getPostalCode()).isEqualTo("175131");
        assertThat(draft.getStatus()).isEqualTo(PropertyStatus.DRAFT);
        assertThat(draft.getPropertyType()).isEqualTo(PropertyType.CABIN);
        assertThat(draft.getBookingMode()).isEqualTo(BookingMode.REQUEST_TO_BOOK);
        assertThat(draft.getCancellationPolicy()).isEqualTo(CancellationPolicy.MODERATE);
        assertThat(draft.getMaxGuests()).isEqualTo(4);
        assertThat(draft.getBedrooms()).isEqualTo(2);
        assertThat(draft.getBeds()).isEqualTo(3);
        assertThat(draft.getBasePricePerNight()).isEqualTo(300000L);
    }

    @Test
    void missingCleaningFeeDefaultsToZero() {
        assertThat(factory.createDraft(request(null), host()).getCleaningFee()).isZero();
    }

    @Test
    void explicitCleaningFeeIsKept() {
        assertThat(factory.createDraft(request(75000L), host()).getCleaningFee()).isEqualTo(75000L);
    }

    @Test
    void serviceFeeDefaultsToPlatformTenPercent() {
        assertThat(factory.createDraft(request(null), host()).getServiceFeePercent())
                .isEqualByComparingTo(BigDecimal.TEN);
    }

    @Test
    void coordinatesPassThroughUnchanged() {
        Property draft = factory.createDraft(request(null), host());

        assertThat(draft.getLatitude()).isEqualByComparingTo("32.2396");
        assertThat(draft.getLongitude()).isEqualByComparingTo("77.1887");
    }
}
