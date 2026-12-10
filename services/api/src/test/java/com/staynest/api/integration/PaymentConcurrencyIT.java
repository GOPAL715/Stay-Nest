package com.staynest.api.integration;

import com.staynest.api.dto.request.CreatePaymentOrderRequest;
import com.staynest.api.dto.request.VerifyPaymentRequest;
import com.staynest.api.dto.response.PaymentResponse;
import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Payment;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingMode;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.CancellationPolicy;
import com.staynest.api.enums.PaymentStatus;
import com.staynest.api.enums.PropertyStatus;
import com.staynest.api.enums.PropertyType;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.payment.DemoPaymentGateway;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PaymentIdempotencyKeyRepository;
import com.staynest.api.repository.PaymentProviderEventRepository;
import com.staynest.api.repository.PaymentRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.repository.RefundRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.PaymentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Phase 4 ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â payment CONCURRENCY guarantees, against real PostgreSQL.
 *
 * <h2>Coordination, not sleeping</h2>
 * Threads are released together from a {@link CountDownLatch} and joined
 * through a second one, so the collision is genuinely simultaneous and
 * reproducible. {@code Thread.sleep} is deliberately NOT used: it proves
 * nothing about interleaving, and a test that depends on it passes or fails
 * according to machine load.
 *
 * <h2>What is actually guaranteed</h2>
 * The invariant that matters: <b>one booking yields exactly one payment row,
 * and at most one of them can be PAID.</b> Two simultaneous first-time order
 * requests may each cause a provider order to be created ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â an unused provider
 * order is inert and auto-expires ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â but they can never produce two chargeable
 * local records. With an {@code Idempotency-Key} only ONE provider order is
 * created at all, because the ledger's unique constraint admits one claimant.
 */
class PaymentConcurrencyIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "payment_concurrency");
    }

    @Autowired private PaymentService paymentService;
    @Autowired private DemoPaymentGateway gateway;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private RefundRepository refundRepository;
    @Autowired private PaymentProviderEventRepository providerEventRepository;
    @Autowired private PaymentIdempotencyKeyRepository idempotencyKeyRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TransactionTemplate transactionTemplate;

    private UUID guestId;
    private UUID hostId;
    private UUID propertyId;
    private static final long TOTAL_AMOUNT = 300_000L;
    private static final int THREADS = 8;

    @BeforeEach
    void setUp() {
        transactionTemplate.executeWithoutResult(s -> {
            refundRepository.deleteAll();
            paymentRepository.deleteAll();
            providerEventRepository.deleteAll();
            idempotencyKeyRepository.deleteAll();
            bookingRepository.deleteAll();
            propertyRepository.deleteAll();
        });

        guestId = saveUser("guest", UserRole.GUEST);
        hostId = saveUser("host", UserRole.HOST);
        this.propertyId = transactionTemplate.execute(s -> propertyRepository.save(
                Property.builder()
                        .host(userRepository.findById(hostId).orElseThrow())
                        .title("Concurrency Villa")
                        .description("Used to verify payment concurrency guarantees.")
                        .propertyType(PropertyType.VILLA)
                        .addressLine1("2 Test Road").city("Goa").state("Goa").country("India")
                        .maxGuests(4).bedrooms(2)
                        .bathrooms(new BigDecimal("2.0")).beds(2)
                        .basePricePerNight(300_000L).cleaningFee(0L)
                        .serviceFeePercent(new BigDecimal("10.00"))
                        .bookingMode(BookingMode.INSTANT_BOOK)
                        .cancellationPolicy(CancellationPolicy.FLEXIBLE)
                        .status(PropertyStatus.ACTIVE)
                        .build()).getId());
    }

    private UUID saveUser(String label, UserRole role) {
        return transactionTemplate.execute(s -> userRepository.save(User.builder()
                .email(label + "-" + UUID.randomUUID() + "@staynest.test")
                .passwordHash("{noop}irrelevant")
                .firstName("Test").lastName("User")
                .role(role).status(UserStatus.ACTIVE)
                .emailVerified(true).failedLoginAttempts(0).build()).getId());
    }

    private UUID confirmedBooking() {
        return transactionTemplate.execute(s -> bookingRepository.save(Booking.builder()
                .property(propertyRepository.findById(propertyId).orElseThrow())
                .host(userRepository.findById(hostId).orElseThrow())
                .guest(userRepository.findById(guestId).orElseThrow())
                .checkInDate(LocalDate.of(2032, 5, 1))
                .checkOutDate(LocalDate.of(2032, 5, 4))
                .numGuests(2).numNights(3)
                .status(BookingStatus.CONFIRMED)
                .totalAmount(TOTAL_AMOUNT)
                .cancellationPolicy(CancellationPolicy.FLEXIBLE)
                .build()).getId());
    }

    /**
     * Runs {@code task} on {@code n} threads that all start at the same instant
     * and are all joined before returning.
     */
    private <T> List<T> runConcurrently(int n, Callable<T> task) throws Exception {
        CountDownLatch startLine = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(n);
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    try {
                        // Block on the same gate so every thread contends at once.
                        startLine.await();
                        return task.call();
                    } finally {
                        finished.countDown();
                    }
                }));
            }
            startLine.countDown();               // release all threads together
            assertThat(finished.await(30, TimeUnit.SECONDS))
                    .as("all threads must finish").isTrue();

            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                // Unwrap so a genuine failure surfaces instead of being hidden.
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("concurrent order requests without a key still produce exactly ONE payment row")
    void concurrentOrderRequestsProduceOneRow() throws Exception {
        UUID bookingId = confirmedBooking();
        AtomicInteger keyCounter = new AtomicInteger();

        List<PaymentResponse> results = runConcurrently(THREADS, () ->
                // Distinct keys: this is the raw double-click case, not a replay.
                paymentService.createOrder(
                        CreatePaymentOrderRequest.builder().bookingId(bookingId).build(),
                        guestId, "concurrent-" + keyCounter.incrementAndGet()));

        // The invariant that matters, asserted against the DATABASE.
        assertThat(paymentRepository.findByBookingId(bookingId))
                .as("one booking can never hold two payment rows")
                .isPresent();

        // Every caller that succeeded converged on the same payment record.
        List<UUID> ids = results.stream().map(PaymentResponse::getId).distinct().toList();
        assertThat(ids).as("all successful callers share one payment").hasSize(1);
    }

    @Test
    @DisplayName("concurrent requests with the SAME idempotency key create exactly one ledger row")
    void concurrentSameKeyCreatesOneLedgerRow() throws Exception {
        UUID bookingId = confirmedBooking();

        // Some racers lose the key race before the winner has committed its
        // payment row. That is a legitimate outcome: what this test proves is
        // that losing the race NEVER creates a second order or payment row.
        List<Object> results = runConcurrently(THREADS, () -> {
            try {
                return paymentService.createOrder(
                        CreatePaymentOrderRequest.builder().bookingId(bookingId).build(),
                        guestId, "shared-concurrent-key");
            } catch (RuntimeException e) {
                return e.getClass().getSimpleName();
            }
        });

        // The unique constraint is the concurrency guarantee, proven by the
        // database rather than by an in-process lock.
        assertThat(idempotencyKeyRepository.countByUserId(guestId))
                .as("one key, one claim")
                .isEqualTo(1);
        // findByBookingId returns an Optional; assert the row exists and that
        // the count query agrees, so the assertion is not merely non-empty.
        assertThat(paymentRepository.findByBookingId(bookingId)).isPresent();
        assertThat(paymentRepository.count())
                .as("never more than one payment row, however many racers")
                .isEqualTo(1);

        // At least one caller genuinely succeeded: the guarantee is
        // de-duplication, not blanket rejection.
        assertThat(results).anyMatch(PaymentResponse.class::isInstance);
    }

    @Test
    @DisplayName("concurrent identical webhook deliveries are applied at most once")
    void concurrentDuplicateWebhooksApplyOnce() throws Exception {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = paymentService.createOrder(
                CreatePaymentOrderRequest.builder().bookingId(bookingId).build(),
                guestId, "wh-concurrent-1");

        String body = ("{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"pay_race\",\"order_id\":\"%s\",\"amount\":%d}}}}")
                .formatted(order.getRazorpayOrderId(), TOTAL_AMOUNT);
        String signature = gateway.hmac(body);

        runConcurrently(THREADS, () -> paymentService.handleWebhook(body, signature));

        // One logical event, one ledger row ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â the unique constraint settled the
        // race ÃƒÂ¢Ã¢â€šÂ¬Ã¢â‚¬Â and the payment transitioned at most once.
        assertThat(providerEventRepository.count()).isEqualTo(1);
        Payment stored = paymentRepository.findByBookingId(bookingId).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(stored.getRazorpayPaymentId()).isEqualTo("pay_race");
    }

    @Test
    @DisplayName("concurrent verifications settle on exactly one PAID payment")
    void concurrentVerificationsSettleOnOnePaidPayment() throws Exception {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = paymentService.createOrder(
                CreatePaymentOrderRequest.builder().bookingId(bookingId).build(),
                guestId, "verify-race-1");

        // Every thread submits the SAME genuine checkout. The optimistic lock
        // plus markPaid's own guard must collapse them into one transition.
        runConcurrently(THREADS, () -> {
            try {
                return paymentService.verifyPayment(
                        VerifyPaymentRequest.builder()
                                .razorpayOrderId(order.getRazorpayOrderId())
                                .razorpayPaymentId(order.getDemoCheckout().getPaymentId())
                                .razorpaySignature(order.getDemoCheckout().getSignature())
                                .build(), guestId, "verify-race-" + UUID.randomUUID());
            } catch (RuntimeException e) {
                // A concurrent writer may win the optimistic lock; that is a
                // legitimate outcome as long as the end state is correct.
                return null;
            }
        });

        assertThat(paymentRepository.findByBookingId(bookingId))
                .as("verification must never create a second payment row").isPresent();
        assertThat(paymentRepository.findByBookingId(bookingId).orElseThrow().getStatus())
                .isEqualTo(PaymentStatus.PAID);
    }
}
