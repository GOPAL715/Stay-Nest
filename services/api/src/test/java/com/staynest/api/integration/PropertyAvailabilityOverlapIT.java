package com.staynest.api.integration;

import com.staynest.api.entity.Property;
import com.staynest.api.entity.PropertyAvailability;
import com.staynest.api.entity.User;
import com.staynest.api.enums.AvailabilityBlockReason;
import com.staynest.api.enums.BookingMode;
import com.staynest.api.enums.CancellationPolicy;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.repository.PropertyAvailabilityRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
/**
 * Verifies the same half-open overlap guarantee for property_availability.
 *
 * <p>Availability rows are the second representation of reserved inventory in
 * StayNest (host blocks and auto-created BOOKED blocks), so the V014 exclusion
 * constraint must protect this table too. These tests assert behaviour against
 * real PostgreSQL, independently of the booking service.
 */
class PropertyAvailabilityOverlapIT extends AbstractPostgresIntegrationTest {

    private static final LocalDate OCT_10 = LocalDate.of(2030, 10, 10);
    private static final LocalDate OCT_12 = LocalDate.of(2030, 10, 12);
    private static final LocalDate OCT_14 = LocalDate.of(2030, 10, 14);
    private static final LocalDate OCT_15 = LocalDate.of(2030, 10, 15);

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "property_availability");
    }

    @Autowired private PropertyAvailabilityRepository availabilityRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    private UUID propertyId;

    @BeforeEach
    void setUp() {
        transactionTemplate.executeWithoutResult(s -> {
            availabilityRepository.deleteAll();
            propertyRepository.deleteAll();
        });
        this.propertyId = transactionTemplate.execute(s -> propertyRepository.save(
                newProperty(newHost("avail"), "Availability Test Villa", "9 Test Road"))).getId();
    }

    @Test
    @DisplayName("[10,15) and [15,20) availability blocks are both allowed")
    void adjacentBlocks_areAllowed() {
        save(propertyId, OCT_10, OCT_15, AvailabilityBlockReason.BLOCKED);
        save(propertyId, OCT_15, LocalDate.of(2030, 10, 20), AvailabilityBlockReason.BLOCKED);

        assertThat(count(propertyId)).isEqualTo(2);
    }

    @Test
    @DisplayName("Overlapping availability blocks are rejected by the database")
    void overlappingBlocks_areRejected() {
        save(propertyId, OCT_10, OCT_15, AvailabilityBlockReason.BLOCKED);

        assertThatThrownBy(() -> save(propertyId, OCT_14,
                LocalDate.of(2030, 10, 20), AvailabilityBlockReason.BLOCKED))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("A BLOCKED block and a BOOKED block cannot overlap either")
    void blockedAndBookedBlocks_cannotOverlap() {
        save(propertyId, OCT_10, OCT_15, AvailabilityBlockReason.BLOCKED);

        assertThatThrownBy(() -> save(propertyId, OCT_12, OCT_15, AvailabilityBlockReason.BOOKED))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
    @Test
    @DisplayName("The same dates on a different property are allowed")
    void differentProperty_sameDates_isAllowed() {
        save(propertyId, OCT_10, OCT_15, AvailabilityBlockReason.BLOCKED);

        UUID otherPropertyId = transactionTemplate.execute(s -> propertyRepository.save(
                newProperty(newHost("avail2"), "Second Availability Villa", "10 Test Road"))).getId();

        save(otherPropertyId, OCT_10, OCT_15, AvailabilityBlockReason.BLOCKED);

        assertThat(count(propertyId)).isEqualTo(1);
        assertThat(count(otherPropertyId)).isEqualTo(1);
    }

    @Test
    @DisplayName("Two concurrent identical availability inserts: exactly one wins")
    void twoConcurrentOverlappingAvailabilityInserts_onlyOneWins() throws Exception {
        final int attempts = 2;
        CountDownLatch ready = new CountDownLatch(attempts);
        CountDownLatch startGun = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger rejectedCount = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < attempts; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        startGun.await();
                        save(propertyId, OCT_10, OCT_15, AvailabilityBlockReason.BOOKED);
                        successCount.incrementAndGet();
                    } catch (DataIntegrityViolationException e) {
                        rejectedCount.incrementAndGet();
                    } catch (Exception e) {
                        System.out.println("[availability-race] unexpected: " + e);
                    }
                }));
            }
            assertThat(ready.await(30, TimeUnit.SECONDS)).isTrue();
            startGun.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        System.out.println("[availability-race] concurrent attempts: " + attempts
                + " | successful: " + successCount.get()
                + " | rejected: " + rejectedCount.get());

        assertThat(successCount.get()).as("exactly one insert may win").isEqualTo(1);
        assertThat(rejectedCount.get()).as("the other must be rejected").isEqualTo(1);
        assertThat(count(propertyId)).as("only one availability row may exist").isEqualTo(1);
    }
    // -- helpers ---------------------------------------------------------------

    private User newHost(String tag) {
        return transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email(tag + "-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}not-used-here")
                .firstName("Avail").lastName("Host")
                .role(UserRole.HOST).status(UserStatus.ACTIVE)
                .emailVerified(true).build()));
    }

    private Property newProperty(User host, String title, String address) {
        return Property.builder()
                .host(host)
                .title(title)
                .description("Property used to verify availability overlap integrity.")
                .propertyType(PropertyType.VILLA)
                .addressLine1(address)
                .city("Goa").state("Goa").country("India")
                .maxGuests(4).bedrooms(2)
                .bathrooms(new BigDecimal("2.0"))
                .beds(2)
                .basePricePerNight(100000L)
                .cleaningFee(0L)
                .serviceFeePercent(new BigDecimal("10.00"))
                .bookingMode(BookingMode.INSTANT_BOOK)
                .cancellationPolicy(CancellationPolicy.MODERATE)
                .status(PropertyStatus.ACTIVE)
                .build();
    }

    private void save(UUID id, LocalDate start, LocalDate end, AvailabilityBlockReason reason) {
        transactionTemplate.executeWithoutResult(s -> availabilityRepository.saveAndFlush(
                PropertyAvailability.builder()
                        .property(propertyRepository.findById(id).orElseThrow())
                        .startDate(start)
                        .endDate(end)
                        .reason(reason)
                        .build()));
    }

    private long count(UUID id) {
        return availabilityRepository.findByPropertyIdOrderByStartDateAsc(id).size();
    }
}