package com.staynest.api.mapper;

import com.staynest.api.dto.response.BookingResponse;
import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.PropertyPhoto;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.CancellationPolicy;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Direct tests for the MapStruct-generated BookingMapperImpl plus the
 * interface default methods it delegates to (cover-photo selection and
 * the price-breakdown builder). Service tests mock this mapper and the
 * ITs exercise it only through happy paths, leaving its null branches
 * uncovered (JaCoCo: 10 lines).
 */
class BookingMapperTest {

    private final BookingMapper mapper = new BookingMapperImpl();

    private User user(String first, String last) {
        User u = User.builder().firstName(first).lastName(last).build();
        u.setId(UUID.randomUUID());
        return u;
    }

    private PropertyPhoto photo(String url, boolean cover) {
        return PropertyPhoto.builder().url(url).isCover(cover).build();
    }

    private Booking booking(Property property) {
        Booking booking = Booking.builder()
                .property(property)
                .host(user("Hari", "Host"))
                .guest(user("Gita", "Guest"))
                .checkInDate(LocalDate.of(2026, 8, 1))
                .checkOutDate(LocalDate.of(2026, 8, 5))
                .numGuests(2)
                .numNights(4)
                .nightlyRate(333333L)
                .cleaningFee(100000L)
                .platformFee(133333L)
                .taxes(240000L)
                .totalAmount(1806665L)
                .status(BookingStatus.CONFIRMED)
                .cancellationPolicy(CancellationPolicy.MODERATE)
                .build();
        booking.setId(UUID.randomUUID());
        return booking;
    }

    private Property propertyWithPhotos(List<PropertyPhoto> photos) {
        Property property = Property.builder()
                .title("Sea Villa").city("Goa").photos(photos).build();
        property.setId(UUID.randomUUID());
        return property;
    }

    @Test
    void mapsFullBookingIncludingPriceBreakdown() {
        Booking booking = booking(propertyWithPhotos(List.of(
                photo("https://img/first.jpg", false),
                photo("https://img/cover.jpg", true))));

        BookingResponse response = mapper.toBookingResponse(booking);

        assertThat(response.getId()).isEqualTo(booking.getId());
        assertThat(response.getPropertyId()).isEqualTo(booking.getProperty().getId());
        assertThat(response.getPropertyTitle()).isEqualTo("Sea Villa");
        assertThat(response.getPropertyCity()).isEqualTo("Goa");
        assertThat(response.getCoverPhotoUrl()).isEqualTo("https://img/cover.jpg");
        assertThat(response.getHostId()).isEqualTo(booking.getHost().getId());
        assertThat(response.getHostFirstName()).isEqualTo("Hari");
        assertThat(response.getGuestFirstName()).isEqualTo("Gita");
        assertThat(response.getStatus()).isEqualTo(BookingStatus.CONFIRMED);
        assertThat(response.getCheckInDate()).isEqualTo(LocalDate.of(2026, 8, 1));

        var breakdown = response.getPriceBreakdown();
        assertThat(breakdown.getNightlyRate()).isEqualTo(333333L);
        assertThat(breakdown.getNumNights()).isEqualTo(4);
        assertThat(breakdown.getSubtotal()).isEqualTo(1333332L);
        assertThat(breakdown.getCleaningFee()).isEqualTo(100000L);
        assertThat(breakdown.getTotalAmount()).isEqualTo(1806665L);
        // Paise -> rupees with HALF_UP at 2dp.
        assertThat(breakdown.getNightlyRateInr()).isEqualTo("3333.33");
        assertThat(breakdown.getTotalAmountInr()).isEqualTo("18066.65");
    }

    @Test
    void coverPhotoFallsBackToFirstWhenNoneMarkedCover() {
        Booking booking = booking(propertyWithPhotos(List.of(
                photo("https://img/first.jpg", false),
                photo("https://img/second.jpg", false))));

        assertThat(mapper.toBookingResponse(booking).getCoverPhotoUrl())
                .isEqualTo("https://img/first.jpg");
    }

    @Test
    void coverPhotoIsNullWhenPropertyHasNoPhotos() {
        Booking emptyPhotos = booking(propertyWithPhotos(List.of()));
        assertThat(mapper.toBookingResponse(emptyPhotos).getCoverPhotoUrl()).isNull();

        // Builder-created property without photos: collection is null.
        Property noPhotosField = Property.builder().title("Bare").city("Pune").build();
        noPhotosField.setId(UUID.randomUUID());
        assertThat(mapper.toBookingResponse(booking(noPhotosField)).getCoverPhotoUrl()).isNull();
    }

    @Test
    void sparseBookingMapsNullNestedFields() {
        Booking bare = Booking.builder().status(BookingStatus.PENDING)
                .nightlyRate(100L).numNights(1).totalAmount(100L).build();
        bare.setId(UUID.randomUUID());

        BookingResponse response = mapper.toBookingResponse(bare);

        assertThat(response.getId()).isEqualTo(bare.getId());
        assertThat(response.getPropertyId()).isNull();
        assertThat(response.getPropertyTitle()).isNull();
        assertThat(response.getHostId()).isNull();
        assertThat(response.getGuestId()).isNull();
        assertThat(response.getPriceBreakdown().getSubtotal()).isEqualTo(100L);
    }

    @Test
    void nullBookingMapsToNull() {
        assertThat(mapper.toBookingResponse(null)).isNull();
    }
}
