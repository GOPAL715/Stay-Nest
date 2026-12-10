package com.staynest.api.integration;

import com.staynest.api.entity.Amenity;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.PropertyAvailability;
import com.staynest.api.entity.User;
import com.staynest.api.enums.AvailabilityBlockReason;
import com.staynest.api.enums.BookingMode;
import com.staynest.api.enums.CancellationPolicy;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import com.staynest.api.repository.AmenityRepository;
import com.staynest.api.repository.PropertyAvailabilityRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.repository.PropertySpecification;
import com.staynest.api.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Executes the real JPA predicates of PropertySpecification against
 * PostgreSQL — the branches unit tests cannot reach because they mock
 * the repository (the amenity join, the availability subquery, and the
 * min-only price bound were JaCoCo's remaining spec lines).
 */
class PropertySpecificationIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "property_specification");
    }

    @Autowired private PropertyRepository propertyRepository;
    @Autowired private PropertyAvailabilityRepository availabilityRepository;
    @Autowired private AmenityRepository amenityRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    private Amenity wifi;
    private Amenity pool;
    private Property villaGoa;      // ₹5,000, sleeps 6, blocked 2027-01-10..15
    private Property apartmentGoa;  // ₹2,000, sleeps 2, no blocks
    private Property houseMumbai;   // ₹9,000, sleeps 8, blocked 2027-02-01..05

    @BeforeEach
    void setUp() {
        transactionTemplate.executeWithoutResult(s -> {
            availabilityRepository.deleteAll();
            propertyRepository.deleteAll();
            amenityRepository.deleteAll();
            userRepository.deleteAll();
        });

        User host = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email("spec-host-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("hash").firstName("Spec").lastName("Host")
                .role(com.staynest.api.enums.UserRole.HOST)
                .status(com.staynest.api.enums.UserStatus.ACTIVE)
                .emailVerified(true).failedLoginAttempts(0)
                .build()));

        wifi = transactionTemplate.execute(s -> amenityRepository.save(
                Amenity.builder().name("WiFi").icon("wifi").category("Connectivity").build()));
        pool = transactionTemplate.execute(s -> amenityRepository.save(
                Amenity.builder().name("Pool").icon("pool").category("Luxury").build()));

        villaGoa = saveProperty(host, "Villa Goa", PropertyType.VILLA, "Goa", 500000L, 6,
                Set.of(wifi, pool), PropertyStatus.ACTIVE);
        apartmentGoa = saveProperty(host, "Flat Goa", PropertyType.APARTMENT, "Goa", 200000L, 2,
                Set.of(wifi), PropertyStatus.ACTIVE);
        houseMumbai = saveProperty(host, "House Mumbai", PropertyType.HOUSE, "Mumbai", 900000L, 8,
                Set.of(), PropertyStatus.ACTIVE);
        // A DRAFT villa in Goa must never appear through buildSearchSpec (isActive).
        saveProperty(host, "Draft Villa Goa", PropertyType.VILLA, "Goa", 500000L, 4,
                Set.of(wifi, pool), PropertyStatus.DRAFT);

        saveBlock(villaGoa, LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 15), AvailabilityBlockReason.BOOKED);
        saveBlock(houseMumbai, LocalDate.of(2027, 2, 1), LocalDate.of(2027, 2, 5), AvailabilityBlockReason.BLOCKED);
    }

    private Property saveProperty(User host, String title, PropertyType type, String city,
                                  long price, int guests, Set<Amenity> amenities, PropertyStatus status) {
        return transactionTemplate.execute(s -> propertyRepository.save(Property.builder()
                .host(host).title(title).description("Seeded spec property")
                .propertyType(type)
                .addressLine1("1 Spec Road").city(city).state("ST").country("India")
                .maxGuests(guests).bedrooms(2).bathrooms(new BigDecimal("1.0")).beds(2)
                .basePricePerNight(price).cleaningFee(0L)
                .serviceFeePercent(new BigDecimal("10.00"))
                .bookingMode(BookingMode.INSTANT_BOOK)
                .cancellationPolicy(CancellationPolicy.FLEXIBLE)
                .status(status)
                .amenities(amenities)
                .build()));
    }

    private void saveBlock(Property property, LocalDate start, LocalDate end, AvailabilityBlockReason reason) {
        transactionTemplate.executeWithoutResult(s -> availabilityRepository.save(PropertyAvailability.builder()
                .property(property).startDate(start).endDate(end).reason(reason).build()));
    }

    private List<String> titles(org.springframework.data.jpa.domain.Specification<Property> spec) {
        return propertyRepository.findAll(spec).stream().map(Property::getTitle).sorted().toList();
    }

    @Test
    void priceBetweenWithMinOnlyAppliesLowerBound() {
        var spec = PropertySpecification.buildSearchSpec(null, null, 400000L, null, null, null, null, null);

        assertThat(titles(spec)).containsExactlyInAnyOrder("Villa Goa", "House Mumbai");
    }

    @Test
    void amenitiesJoinMatchesOnlyPropertiesHavingTheAmenity() {
        assertThat(titles(PropertySpecification.hasAmenities(Set.of(pool.getId()))))
                .containsExactly("Draft Villa Goa", "Villa Goa");
        assertThat(titles(PropertySpecification.hasAmenities(Set.of(wifi.getId()))))
                .containsExactlyInAnyOrder("Villa Goa", "Flat Goa", "Draft Villa Goa");
    }

    @Test
    void availabilitySubqueryExcludesOverlappingBlocksOnly() {
        // Inside the villa's booked window: villa excluded, others included.
        var overlapping = PropertySpecification.buildSearchSpec(null, null, null, null, null, null,
                LocalDate.of(2027, 1, 12), LocalDate.of(2027, 1, 20));
        assertThat(titles(overlapping)).containsExactlyInAnyOrder("Flat Goa", "House Mumbai");

        // Starting the day after the villa block ends: villa is available again.
        var afterBlock = PropertySpecification.buildSearchSpec(null, null, null, null, null, null,
                LocalDate.of(2027, 1, 16), LocalDate.of(2027, 1, 20));
        assertThat(titles(afterBlock)).containsExactlyInAnyOrder("Villa Goa", "Flat Goa", "House Mumbai");

        // One-sided dates disable the availability spec entirely.
        var oneSided = PropertySpecification.buildSearchSpec(null, null, null, null, null, null,
                LocalDate.of(2027, 1, 12), null);
        assertThat(titles(oneSided)).containsExactlyInAnyOrder("Villa Goa", "Flat Goa", "House Mumbai");
    }

    @Test
    void combinedCriteriaIntersect() {
        var spec = PropertySpecification.buildSearchSpec("goa", 4, null, null, PropertyType.VILLA,
                null, LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 5));

        assertThat(titles(spec)).containsExactly("Villa Goa");
    }
}
