package com.staynest.api.integration;

import com.staynest.api.dto.request.CreateBookingRequest;
import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingMode;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.CancellationPolicy;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.exception.BookingDateConflictException;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.BookingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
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
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * THE critical test of Phase 2.
 *
 * <p>Runs against a real PostgreSQL 16 server using the real Liquibase schema
 * (V001-V014) and the real {@link BookingService}. The guarantee under test is
 * database-level: the V014 exclusion constraint — not Java synchronisation, not
 * application-level locking, and not Mockito.
 *
 * <p>Two threads submit identical booking requests simultaneously. Exactly one
 * must win and exactly one must be rejected. The test FAILS if two succeed.
 */
class BookingConcurrencyIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "booking_concurrency");
    }

    /** Far enough ahead to satisfy the @Future validation on check-in. */
    private static final LocalDate CHECK_IN = LocalDate.of(2030, 10, 10);
    private static final LocalDate CHECK_OUT = LocalDate.of(2030, 10, 15);

    @Autowired private BookingService bookingService;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    private UUID propertyId;
    private UUID guestId;

    @BeforeEach
    void setUp() {
        transactionTemplate.executeWithoutResult(s -> bookingRepository.deleteAll());

        User host = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email("host-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}not-used-here")
                .firstName("Host").lastName("Person")
                .role(UserRole.HOST).status(UserStatus.ACTIVE)
                .emailVerified(true).build()));

        User guest = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email("guest-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}not-used-here")
                .firstName("Guest").lastName("Person")
                .role(UserRole.GUEST).status(UserStatus.ACTIVE)
                .emailVerified(true).build()));

        Property property = transactionTemplate.execute(s -> propertyRepository.save(Property.builder()
                .host(host)
                .title("Concurrency Test Villa")
                .description("Property used to verify overlap integrity.")
                .propertyType(PropertyType.VILLA)
                .addressLine1("1 Test Road")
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
                .build()));

        this.propertyId = property.getId();
        this.guestId = guest.getId();
    }

    @Test
    @DisplayName("Two concurrent identical bookings: exactly 1 success and 1 conflict")
    void twoConcurrentIdenticalBookings_exactlyOneSucceeds() throws Exception {
        final int attempts = 2;

        // Both threads wait here until released together, so they genuinely
        // enter the critical section concurrently. No Thread.sleep anywhere.
        CountDownLatch ready = new CountDownLatch(attempts);
        CountDownLatch startGun = new CountDownLatch(1);

        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger conflictCount = new AtomicInteger();
        AtomicInteger unexpectedCount = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < attempts; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        startGun.await();
                        bookingService.createBooking(request(), guestId);
                        successCount.incrementAndGet();
                    } catch (BookingDateConflictException e) {
                        conflictCount.incrementAndGet();
                    } catch (Exception e) {
                        unexpectedCount.incrementAndGet();
                        System.out.println("[concurrency] unexpected failure: " + e);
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

        System.out.println("[concurrency] concurrent attempts: " + attempts
                + " | successful: " + successCount.get()
                + " | conflicts: " + conflictCount.get());

        // The guarantee Phase 2 exists to provide.
        assertThat(unexpectedCount.get()).as("no unexpected failures").isZero();
        assertThat(successCount.get())
                .as("exactly one concurrent booking may succeed").isEqualTo(1);
        assertThat(conflictCount.get())
                .as("the loser must receive a booking date conflict").isEqualTo(1);

        // The database must physically contain only one reservation.
        assertThat(bookingCount()).as("only one booking row may exist").isEqualTo(1);
    }

    @Test
    @DisplayName("Two concurrent overlapping BOOKED availability blocks: only one wins")
    void twoConcurrentOverlappingAvailabilityBlocks_onlyOneWins() throws Exception {
        final int attempts = 2;
        CountDownLatch ready = new CountDownLatch(attempts);
        CountDownLatch startGun = new CountDownLatch(1);
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger conflictCount = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < attempts; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    try {
                        startGun.await();
                        // INSTANT_BOOK: each attempt also inserts a BOOKED block.
                        bookingService.createBooking(request(), guestId);
                        successCount.incrementAndGet();
                    } catch (BookingDateConflictException e) {
                        conflictCount.incrementAndGet();
                    } catch (Exception e) {
                        System.out.println("[concurrency] availability race unexpected: " + e);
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

        System.out.println("[concurrency] availability race | successful: " + successCount.get()
                + " | conflicts: " + conflictCount.get());
        assertThat(successCount.get()).isEqualTo(1);
        assertThat(conflictCount.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("A second overlapping booking is rejected with BOOKING_DATE_CONFLICT")
    void overlappingBooking_isRejected() {
        bookingService.createBooking(request(), guestId);

        assertThatThrownBy(() -> bookingService.createBooking(request(), guestId))
                .isInstanceOf(BookingDateConflictException.class)
                .hasMessage(BookingDateConflictException.DEFAULT_MESSAGE);
    }

    @Test
    @DisplayName("Half-open interval: [10,15) and [15,20) are both allowed")
    void adjacentIntervals_areAllowed() {
        bookingService.createBooking(request(CHECK_IN, CHECK_OUT), guestId);
        bookingService.createBooking(
                request(CHECK_OUT, LocalDate.of(2030, 10, 20)), guestId);

        assertThat(bookingCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("Partial overlap at the end is rejected")
    void partialOverlapAtEnd_isRejected() {
        bookingService.createBooking(request(), guestId);

        assertThatThrownBy(() -> bookingService.createBooking(
                request(LocalDate.of(2030, 10, 14), LocalDate.of(2030, 10, 20)), guestId))
                .isInstanceOf(BookingDateConflictException.class);
    }

    @Test
    @DisplayName("Partial overlap at the beginning is rejected")
    void partialOverlapAtStart_isRejected() {
        bookingService.createBooking(request(), guestId);

        assertThatThrownBy(() -> bookingService.createBooking(
                request(LocalDate.of(2030, 10, 9), LocalDate.of(2030, 10, 12)), guestId))
                .isInstanceOf(BookingDateConflictException.class);
    }

    @Test
    @DisplayName("A booking fully contained in another is rejected")
    void containedInterval_isRejected() {
        bookingService.createBooking(
                request(CHECK_IN, LocalDate.of(2030, 10, 20)), guestId);

        assertThatThrownBy(() -> bookingService.createBooking(
                request(LocalDate.of(2030, 10, 12), LocalDate.of(2030, 10, 15)), guestId))
                .isInstanceOf(BookingDateConflictException.class);
    }

    @Test
    @DisplayName("A booking containing another is rejected")
    void containingInterval_isRejected() {
        bookingService.createBooking(
                request(LocalDate.of(2030, 10, 12), LocalDate.of(2030, 10, 15)), guestId);

        assertThatThrownBy(() -> bookingService.createBooking(
                request(CHECK_IN, LocalDate.of(2030, 10, 20)), guestId))
                .isInstanceOf(BookingDateConflictException.class);
    }

    @Test
    @DisplayName("A different property can be booked for the same dates")
    void differentProperty_sameDates_isAllowed() {
        bookingService.createBooking(request(), guestId);

        User host2 = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email("host2-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}not-used-here")
                .firstName("Other").lastName("Host")
                .role(UserRole.HOST).status(UserStatus.ACTIVE)
                .emailVerified(true).build()));

        Property property2 = transactionTemplate.execute(s -> propertyRepository.save(Property.builder()
                .host(host2)
                .title("Second Villa")
                .description("Independent property for overlap testing.")
                .propertyType(PropertyType.VILLA)
                .addressLine1("2 Test Road")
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
                .build()));

        bookingService.createBooking(CreateBookingRequest.builder()
                .propertyId(property2.getId())
                .checkInDate(CHECK_IN)
                .checkOutDate(CHECK_OUT)
                .numGuests(2)
                .build(), guestId);

        // Two properties each hold their own reservation for the same dates.
        assertThat(bookingCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("CANCELLED and COMPLETED bookings do not block dates (existing semantics)")
    void cancelledAndCompletedBookings_doNotBlock() {
        // REQUEST_TO_BOOK so the booking status is the only thing that can
        // block these dates — INSTANT_BOOK would also leave a BOOKED
        // availability block, which is a separate (and correct) reservation.
        UUID rtbPropertyId = createRequestToBookProperty("Status Semantics Cottage");

        CreateBookingRequest rtbRequest = CreateBookingRequest.builder()
                .propertyId(rtbPropertyId)
                .checkInDate(CHECK_IN)
                .checkOutDate(CHECK_OUT)
                .numGuests(2)
                .build();

        UUID cancelled = bookingService.createBooking(rtbRequest, guestId).getId();
        setStatus(cancelled, b -> b.cancel(null, "released by test"));

        UUID completed = bookingService.createBooking(rtbRequest, guestId).getId();
        setStatus(completed, Booking::complete);

        // Both historical rows are outside the blocking set, so the same dates
        // can be reserved again.
        bookingService.createBooking(rtbRequest, guestId);

        List<BookingStatus> statuses = bookingRepository
                .findByPropertyIdOrderByCreatedAtDesc(rtbPropertyId, PageRequest.of(0, 20))
                .stream().map(Booking::getStatus).toList();

        assertThat(statuses).contains(BookingStatus.CANCELLED, BookingStatus.COMPLETED,
                BookingStatus.PENDING);
    }

    @Test
    @DisplayName("A PENDING request-to-book booking blocks the dates")
    void pendingBooking_blocksDates() {
        UUID rtbPropertyId = createRequestToBookProperty("Request To Book Cottage");

        CreateBookingRequest rtbRequest = CreateBookingRequest.builder()
                .propertyId(rtbPropertyId)
                .checkInDate(CHECK_IN)
                .checkOutDate(CHECK_OUT)
                .numGuests(2)
                .build();

        bookingService.createBooking(rtbRequest, guestId);

        // The PENDING booking alone must already block these dates.
        assertThatThrownBy(() -> bookingService.createBooking(rtbRequest, guestId))
                .isInstanceOf(BookingDateConflictException.class);
    }

    @Test
    @DisplayName("checkIn >= checkOut is rejected by the existing validation")
    void invalidDateRange_isRejected() {
        assertThatThrownBy(() -> bookingService.createBooking(request(CHECK_IN, CHECK_IN), guestId))
                .isInstanceOf(BusinessRuleException.class)
                .hasMessageContaining("Check-out date must be after check-in date");
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    /** Creates an ACTIVE REQUEST_TO_BOOK property owned by a fresh host. */
    private UUID createRequestToBookProperty(String title) {
        User host = transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email("rtb-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}not-used-here")
                .firstName("Request").lastName("ToBook")
                .role(UserRole.HOST).status(UserStatus.ACTIVE)
                .emailVerified(true).build()));

        return transactionTemplate.execute(s -> propertyRepository.save(Property.builder()
                .host(host)
                .title(title)
                .description("Stays PENDING until the host accepts.")
                .propertyType(PropertyType.CABIN)
                .addressLine1("3 Test Road")
                .city("Goa").state("Goa").country("India")
                .maxGuests(2).bedrooms(1)
                .bathrooms(new BigDecimal("1.0"))
                .beds(1)
                .basePricePerNight(90000L)
                .cleaningFee(0L)
                .serviceFeePercent(new BigDecimal("10.00"))
                .bookingMode(BookingMode.REQUEST_TO_BOOK)
                .cancellationPolicy(CancellationPolicy.MODERATE)
                .status(PropertyStatus.ACTIVE)
                .build())).getId();
    }

    private long bookingCount() {
        return bookingRepository
                .findByPropertyIdOrderByCreatedAtDesc(propertyId, PageRequest.of(0, 50))
                .getTotalElements();
    }

    private void setStatus(UUID bookingId, Consumer<Booking> mutator) {
        transactionTemplate.executeWithoutResult(status -> {
            Booking booking = bookingRepository.findById(bookingId).orElseThrow();
            mutator.accept(booking);
            bookingRepository.saveAndFlush(booking);
        });
    }

    private CreateBookingRequest request() {
        return request(CHECK_IN, CHECK_OUT);
    }

    private CreateBookingRequest request(LocalDate checkIn, LocalDate checkOut) {
        return CreateBookingRequest.builder()
                .propertyId(propertyId)
                .checkInDate(checkIn)
                .checkOutDate(checkOut)
                .numGuests(2)
                .build();
    }
}
