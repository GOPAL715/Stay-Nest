package com.staynest.api.integration;

import com.staynest.api.dto.request.CreatePaymentOrderRequest;
import com.staynest.api.dto.request.VerifyPaymentRequest;
import com.staynest.api.dto.response.PaymentResponse;
import com.staynest.api.dto.response.RefundResponse;
import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Payment;
import com.staynest.api.entity.PaymentProviderEvent;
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
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.payment.DemoPaymentGateway;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PaymentIdempotencyKeyRepository;
import com.staynest.api.repository.PaymentProviderEventRepository;
import com.staynest.api.repository.PaymentRepository;
import com.staynest.api.repository.PropertyRepository;
import com.staynest.api.repository.RefundRepository;
import com.staynest.api.repository.UserRepository;
import com.staynest.api.service.PaymentService;
import com.staynest.api.webhook.WebhookProcessingResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Phase 4 — payment lifecycle against a REAL PostgreSQL database with the real
 * Liquibase schema (V001–V016).
 *
 * <p>The provider is a deterministic {@link DemoPaymentGateway}: no network and
 * no credentials, but a REAL HMAC signature check. That matters — the lifecycle
 * around the provider (idempotency, ordering, transaction boundaries,
 * ownership) is identical in demo mode and production, and mocking the
 * signature verifier would test nothing.
 *
 * <p>Assertions read actual database state, not only HTTP status codes.
 */
@AutoConfigureMockMvc
class PaymentLifecycleIT extends AbstractPostgresIntegrationTest {

    @DynamicPropertySource
    static void postgresProperties(DynamicPropertyRegistry registry) {
        registerPostgres(registry, "payment_lifecycle");
    }

    @Autowired private PaymentService paymentService;
    @Autowired private DemoPaymentGateway gateway;
    @Autowired private PaymentRepository paymentRepository;
    @Autowired private RefundRepository refundRepository;
    @Autowired private PaymentProviderEventRepository providerEventRepository;
    @Autowired private PaymentIdempotencyKeyRepository paymentIdempotencyKeyRepository;
    @Autowired private BookingRepository bookingRepository;
    @Autowired private PropertyRepository propertyRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private TransactionTemplate transactionTemplate;
    @Autowired private MockMvc mockMvc;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    private UUID guestId;
    private UUID hostId;
    private UUID adminId;
    private UUID otherGuestId;
    private UUID propertyId;
    private static final long TOTAL_AMOUNT = 500_000L; // ₹5,000 in paise

    @BeforeEach
    void setUp() {
        transactionTemplate.executeWithoutResult(s -> {
            refundRepository.deleteAll();
            paymentRepository.deleteAll();
            providerEventRepository.deleteAll();
            bookingRepository.deleteAll();
            propertyRepository.deleteAll();
        });

        guestId = saveUser("guest", UserRole.GUEST);
        otherGuestId = saveUser("other", UserRole.GUEST);
        hostId = saveUser("host", UserRole.HOST);
        adminId = saveUser("admin", UserRole.SUPER_ADMIN);

        this.propertyId = transactionTemplate.execute(s -> propertyRepository.save(
                Property.builder()
                        .host(userRepository.findById(hostId).orElseThrow())
                        .title("Payment Lifecycle Villa")
                        .description("Used to verify the payment lifecycle contract.")
                        .propertyType(PropertyType.VILLA)
                        .addressLine1("1 Test Road").city("Goa").state("Goa").country("India")
                        .maxGuests(4).bedrooms(2)
                        .bathrooms(new BigDecimal("2.0")).beds(2)
                        .basePricePerNight(500_000L).cleaningFee(0L)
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

    // ── Fixtures ──────────────────────────────────────────────────────────────

    private UUID confirmedBooking() {
        return confirmedBookingFor(guestId);
    }

    /**
     * A CONFIRMED booking owned by {@code ownerId}.
     *
     * <p>Each call uses a distinct date window, because the Phase 2 overlap
     * exclusion constraint (V014) correctly refuses two bookings for the same
     * property on the same dates. Tests that need two bookings must not
     * collide on dates.
     */
    private UUID confirmedBookingFor(UUID ownerId) {
        return confirmedBookingFor(ownerId, bookingSequence.incrementAndGet());
    }

    private UUID confirmedBookingFor(UUID ownerId, int window) {
        LocalDate checkIn = LocalDate.of(2031, 1, 1).plusDays((long) window * 30);
        return transactionTemplate.execute(s -> bookingRepository.save(Booking.builder()
                .property(propertyRepository.findById(propertyId).orElseThrow())
                .host(userRepository.findById(hostId).orElseThrow())
                .guest(userRepository.findById(ownerId).orElseThrow())
                .checkInDate(checkIn)
                .checkOutDate(checkIn.plusDays(4))
                .numGuests(2).numNights(4)
                .status(BookingStatus.CONFIRMED)
                .totalAmount(TOTAL_AMOUNT)
                .cancellationPolicy(CancellationPolicy.FLEXIBLE)
                .build()).getId());
    }

    /** Hands out a fresh, non-overlapping date window per booking created. */
    private final AtomicInteger bookingSequence = new AtomicInteger();

    private PaymentResponse createOrder(UUID bookingId, UUID actorId, String key) {
        return paymentService.createOrder(
                CreatePaymentOrderRequest.builder().bookingId(bookingId).build(), actorId, key);
    }

    /** Verifies using the identifiers the server issued (a genuine signature). */
    private PaymentResponse verifyIssuedOrder(PaymentResponse order, UUID actorId, String key) {
        return paymentService.verifyPayment(VerifyPaymentRequest.builder()
                .razorpayOrderId(order.getRazorpayOrderId())
                .razorpayPaymentId(order.getDemoCheckout().getPaymentId())
                .razorpaySignature(order.getDemoCheckout().getSignature())
                .build(), actorId, key);
    }

    private String capturedWebhook(String orderId, String paymentId) {
        return ("{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"%s\",\"order_id\":\"%s\",\"amount\":%d,\"currency\":\"INR\"}}}}")
                .formatted(paymentId, orderId, TOTAL_AMOUNT);
    }

    private String failedWebhook(String orderId) {
        return ("{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"pay_fail_x\",\"order_id\":\"%s\","
                + "\"error_description\":\"card declined\"}}}}").formatted(orderId);
    }

    private WebhookProcessingResult deliver(String body) {
        return paymentService.handleWebhook(body, gateway.hmac(body));
    }

    private Payment reloadPayment(UUID bookingId) {
        return paymentRepository.findByBookingId(bookingId).orElseThrow();
    }

    // ===================================================================
    // 1–3, 22: order creation, trusted amount, ownership
    // ===================================================================

    @Test
    @DisplayName("the order amount comes from the booking, never from the client")
    void orderAmountIsServerCalculated() {
        UUID bookingId = confirmedBooking();

        PaymentResponse order = createOrder(bookingId, guestId, "amt-1");

        assertThat(order.getAmount()).as("amount must equal the booking total").isEqualTo(TOTAL_AMOUNT);
        assertThat(order.getCurrency()).isEqualTo("INR");
        assertThat(reloadPayment(bookingId).getAmount()).isEqualTo(TOTAL_AMOUNT);
    }

    @Test
    @DisplayName("a guest cannot create an order for someone else's booking (IDOR)")
    void cannotCreateOrderForAnotherUsersBooking() {
        UUID bookingId = confirmedBookingFor(otherGuestId);

        assertThatThrownBy(() -> createOrder(bookingId, guestId, "idor-1"))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(paymentRepository.findByBookingId(bookingId)).isEmpty();
    }

    @Test
    @DisplayName("an unconfirmed booking cannot be paid")
    void cannotPayUnconfirmedBooking() {
        UUID bookingId = transactionTemplate.execute(s -> bookingRepository.save(Booking.builder()
                .property(propertyRepository.findById(propertyId).orElseThrow())
                .host(userRepository.findById(hostId).orElseThrow())
                .guest(userRepository.findById(guestId).orElseThrow())
                .checkInDate(LocalDate.of(2031, 4, 1))
                .checkOutDate(LocalDate.of(2031, 4, 3))
                .numGuests(1).numNights(2)
                .status(BookingStatus.PENDING)
                .totalAmount(TOTAL_AMOUNT)
                .cancellationPolicy(CancellationPolicy.FLEXIBLE)
                .build()).getId());

        // Payment follows confirmation, not the other way round. This is the
        // application's existing booking semantics and is preserved.
        assertThatThrownBy(() -> createOrder(bookingId, guestId, "unconfirmed-1"))
                .hasMessageContaining("confirmed bookings");
    }

    @Test
    @DisplayName("a user cannot read another user's payment (IDOR on read)")
    void cannotReadAnotherUsersPayment() {
        UUID bookingId = confirmedBooking();
        createOrder(bookingId, guestId, "read-1");

        assertThatThrownBy(() -> paymentService.getPaymentByBooking(bookingId, otherGuestId))
                .isInstanceOf(AccessDeniedException.class);
        // The host of the booking may see it; a stranger may not.
        assertThat(paymentService.getPaymentByBooking(bookingId, hostId)).isPresent();
    }

    // ===================================================================
    // 5–6, 19–21: idempotency
    // ===================================================================

    @Test
    @DisplayName("a repeated order request with the same key returns the original order")
    void duplicateOrderRequestIsIdempotent() {
        UUID bookingId = confirmedBooking();

        PaymentResponse first = createOrder(bookingId, guestId, "dup-key");
        PaymentResponse second = createOrder(bookingId, guestId, "dup-key");

        assertThat(second.getId()).as("the same payment must be returned").isEqualTo(first.getId());
        assertThat(second.getRazorpayOrderId()).isEqualTo(first.getRazorpayOrderId());
        assertThat(paymentRepository.findByBookingId(bookingId)).as("exactly one payment row")
                .hasValueSatisfying(p -> assertThat(p.getId()).isEqualTo(first.getId()));
    }

    @Test
    @DisplayName("reusing a key for a DIFFERENT booking is rejected")
    void idempotencyKeyConflictIsRejected() {
        UUID first = confirmedBooking();
        UUID second = confirmedBookingFor(otherGuestId);

        createOrder(first, guestId, "shared-key");

        // Same key, different request. Answering with the first result would
        // return an order for a booking the caller never asked about.
        assertThatThrownBy(() -> createOrder(second, guestId, "shared-key"))
                .hasMessageContaining("Idempotency-Key");
    }

    @Test
    @DisplayName("the same key is scoped per user, so two guests never collide")
    void idempotencyKeyIsScopedPerUser() {
        UUID mine = confirmedBooking();
        UUID theirs = confirmedBookingFor(otherGuestId);

        // Two different users may independently use the same key string.
        PaymentResponse a = createOrder(mine, guestId, "shared-string");
        PaymentResponse b = createOrder(theirs, otherGuestId, "shared-string");

        assertThat(a.getId()).isNotEqualTo(b.getId());
    }

    // ===================================================================
    // 7–9, 15–16, 18: verification
    // ===================================================================

    @Test
    @DisplayName("a valid signature marks the payment PAID and records paid_at")
    void validSignatureMarksPaid() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "verify-ok");

        PaymentResponse paid = verifyIssuedOrder(order, guestId, "verify-ok-2");

        assertThat(paid.getStatus()).isEqualTo(PaymentStatus.PAID);
        Payment stored = reloadPayment(bookingId);
        assertThat(stored.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(stored.getPaidAt()).as("paid_at is needed for reconciliation").isNotNull();
        assertThat(stored.getRazorpayPaymentId()).isNotBlank();
    }

    @Test
    @DisplayName("an invalid signature is rejected and does NOT mark the payment paid")
    void invalidSignatureIsRejected() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "verify-bad");

        assertThatThrownBy(() -> paymentService.verifyPayment(VerifyPaymentRequest.builder()
                        .razorpayOrderId(order.getRazorpayOrderId())
                        .razorpayPaymentId(order.getDemoCheckout().getPaymentId())
                        .razorpaySignature("forged-signature")
                        .build(), guestId, "verify-bad-2"))
                .hasMessageContaining("could not be verified");

        // Critically the payment is NOT poisoned. The old code marked it FAILED,
        // which combined with the duplicate-insert bug to make the booking
        // permanently unpayable.
        assertThat(reloadPayment(bookingId).getStatus())
                .as("a rejected signature must leave the payment retryable")
                .isEqualTo(PaymentStatus.CREATED);
    }

    @Test
    @DisplayName("a guest can still pay after a rejected signature")
    void paymentCanBeRetriedAfterARejectedSignature() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "retry-1");

        assertThatThrownBy(() -> paymentService.verifyPayment(VerifyPaymentRequest.builder()
                        .razorpayOrderId(order.getRazorpayOrderId())
                        .razorpayPaymentId(order.getDemoCheckout().getPaymentId())
                        .razorpaySignature("forged")
                        .build(), guestId, "retry-1-bad"))
                .isInstanceOf(BusinessRuleException.class);

        // The legitimate checkout still works afterwards.
        assertThat(verifyIssuedOrder(order, guestId, "retry-1-good").getStatus())
                .isEqualTo(PaymentStatus.PAID);
        assertThat(paymentRepository.findByBookingId(bookingId))
                .as("retry must not create a second payment row").isPresent();
    }

    @Test
    @DisplayName("verification is idempotent — calling it twice changes nothing")
    void verificationIsIdempotent() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "idem-1");

        PaymentResponse first = verifyIssuedOrder(order, guestId, "idem-1-a");
        PaymentResponse second = verifyIssuedOrder(order, guestId, "idem-1-b");

        assertThat(second.getStatus()).isEqualTo(first.getStatus());
        assertThat(reloadPayment(bookingId).getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(paymentRepository.findByBookingId(bookingId)).isPresent();
    }

    @Test
    @DisplayName("a guest cannot verify another guest's payment")
    void cannotVerifyAnotherUsersPayment() {
        UUID bookingId = confirmedBookingFor(otherGuestId);
        PaymentResponse order = createOrder(bookingId, otherGuestId, "verify-idor");

        assertThatThrownBy(() -> verifyIssuedOrder(order, guestId, "verify-idor-2"))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("a failed payment can be retried on the SAME row, not a new one")
    void retryAfterFailureReusesTheSameRow() {
        UUID bookingId = confirmedBooking();
        PaymentResponse first = createOrder(bookingId, guestId, "fail-1");

        deliver(failedWebhook(first.getRazorpayOrderId()));
        assertThat(reloadPayment(bookingId).getStatus()).isEqualTo(PaymentStatus.FAILED);

        // Previously this built a SECOND Payment row, which the booking_id
        // unique constraint rejected with an opaque 500 — so a failed payment
        // could never be retried at all.
        PaymentResponse retried = createOrder(bookingId, guestId, "fail-2");

        assertThat(retried.getStatus()).isEqualTo(PaymentStatus.CREATED);
        assertThat(retried.getRazorpayOrderId()).isNotEqualTo(first.getRazorpayOrderId());
        assertThat(paymentRepository.findByBookingId(bookingId))
                .as("still exactly one payment row").isPresent();
    }

    // ===================================================================
    // 10–14, 17: webhook
    // ===================================================================

    @Test
    @DisplayName("a webhook with an invalid signature is rejected and changes nothing")
    void webhookWithBadSignatureIsRejected() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "wh-bad");
        String body = capturedWebhook(order.getRazorpayOrderId(), "pay_evil");

        WebhookProcessingResult result = paymentService.handleWebhook(body, "not-the-signature");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.REJECTED);
        assertThat(reloadPayment(bookingId).getStatus())
                .as("an unauthenticated event must not mark anything paid")
                .isEqualTo(PaymentStatus.CREATED);
        assertThat(providerEventRepository.count())
                .as("an unauthenticated event is not recorded").isZero();
    }

    @Test
    @DisplayName("a valid captured webhook marks the payment paid")
    void validWebhookMarksPaid() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "wh-ok");

        WebhookProcessingResult result =
                deliver(capturedWebhook(order.getRazorpayOrderId(), "pay_wh_1"));

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.PROCESSED);
        assertThat(reloadPayment(bookingId).getStatus()).isEqualTo(PaymentStatus.PAID);
    }

    @Test
    @DisplayName("a duplicate webhook delivery is applied at most once")
    void duplicateWebhookIsIgnored() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "wh-dup");
        String body = capturedWebhook(order.getRazorpayOrderId(), "pay_dup");

        assertThat(deliver(body).outcome()).isEqualTo(WebhookProcessingResult.Outcome.PROCESSED);
        // Razorpay retries the identical body when it sees no 2xx.
        assertThat(deliver(body).outcome()).isEqualTo(WebhookProcessingResult.Outcome.DUPLICATE);

        assertThat(providerEventRepository.count())
                .as("one logical event, one ledger row").isEqualTo(1);
        assertThat(paymentRepository.findByBookingId(bookingId)).isPresent();
    }

    @Test
    @DisplayName("a late payment.failed cannot downgrade a captured payment")
    void lateFailureEventCannotDowngradeAPaidPayment() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "wh-order");
        String orderId = order.getRazorpayOrderId();

        deliver(capturedWebhook(orderId, "pay_ok"));
        assertThat(reloadPayment(bookingId).getStatus()).isEqualTo(PaymentStatus.PAID);

        deliver(failedWebhook(orderId)); // out-of-order delivery

        Payment stored = reloadPayment(bookingId);
        assertThat(stored.getStatus())
                .as("a captured payment must not be downgraded by a late failure")
                .isEqualTo(PaymentStatus.PAID);
        assertThat(stored.getPaidAt()).isNotNull();
    }

    @Test
    @DisplayName("a replayed capture cannot un-refund a payment")
    void replayedCaptureCannotResurrectARefundedPayment() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "wh-refund");
        String orderId = order.getRazorpayOrderId();

        deliver(capturedWebhook(orderId, "pay_ref"));
        paymentService.initiateRefund(bookingId, null, "guest cancelled", adminId, "ref-1");
        assertThat(reloadPayment(bookingId).getStatus()).isEqualTo(PaymentStatus.REFUNDED);

        // A DIFFERENT captured event for the same order (distinct body, so
        // de-duplication does not catch it) must still not undo the refund.
        // This is exactly what the old `if (status != PAID)` guard allowed.
        deliver(capturedWebhook(orderId, "pay_ref_late"));

        assertThat(reloadPayment(bookingId).getStatus())
                .as("money was returned; a late capture must not erase that")
                .isEqualTo(PaymentStatus.REFUNDED);
    }

    @Test
    @DisplayName("a webhook arriving before the browser callback still marks the payment paid")
    void webhookCanArriveBeforeTheCallback() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "wh-first");

        // The provider webhook wins the race...
        deliver(capturedWebhook(order.getRazorpayOrderId(), "pay_first"));
        assertThat(reloadPayment(bookingId).getStatus()).isEqualTo(PaymentStatus.PAID);

        // ...and the browser callback that lands afterwards is a no-op rather
        // than a second transition or an error.
        assertThat(verifyIssuedOrder(order, guestId, "wh-first-cb").getStatus())
                .isEqualTo(PaymentStatus.PAID);
        assertThat(paymentRepository.findByBookingId(bookingId)).isPresent();
    }

    @Test
    @DisplayName("an unsupported but valid event is acknowledged, not retried forever")
    void unsupportedEventIsIgnored() {
        WebhookProcessingResult result = deliver("{\"event\":\"subscription.charged\",\"payload\":{}}");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.IGNORED);
        assertThat(providerEventRepository.findByProviderAndEventId(
                PaymentProviderEvent.PROVIDER_RAZORPAY, result.eventId())).isPresent();
    }

    @Test
    @DisplayName("a webhook for an unknown order is recorded, not applied")
    void webhookForUnknownOrderIsIgnored() {
        WebhookProcessingResult result = deliver(capturedWebhook("order_does_not_exist", "pay_x"));

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.IGNORED);
        assertThat(result.detail()).contains("unknown order");
    }

    @Test
    @DisplayName("the webhook ledger stores a digest, never the raw payload")
    void webhookLedgerStoresNoRawPayload() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "wh-privacy");
        WebhookProcessingResult result =
                deliver(capturedWebhook(order.getRazorpayOrderId(), "pay_privacy"));
        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.PROCESSED);

        // Look the row up by the event id the service reported, rather than by
        // position, so the assertion is not at the mercy of insertion order.
        PaymentProviderEvent record = providerEventRepository.findByProviderAndEventId(
                PaymentProviderEvent.PROVIDER_RAZORPAY, result.eventId()).orElseThrow();
        assertThat(record.getPayloadHash()).hasSize(64).isNotBlank();
        // The body can carry customer identifiers; only the digest is kept.
        assertThat(record.getPayloadHash()).doesNotContain(order.getRazorpayOrderId());
        assertThat(record.getStatus())
                .isEqualTo(PaymentProviderEvent.ProviderEventStatus.PROCESSED);
        assertThat(record.getProcessedAt()).isNotNull();
    }

    // ===================================================================
    // 24: refunds
    // ===================================================================

    @Test
    @DisplayName("a refund cannot exceed what was actually paid")
    void refundCannotExceedThePaidAmount() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "ref-over-1");
        verifyIssuedOrder(order, guestId, "ref-over-2");

        // The old endpoint accepted `amount` verbatim with no upper bound.
        assertThatThrownBy(() -> paymentService.initiateRefund(
                        bookingId, 9_999_999L, "greedy", adminId, "ref-over-3"))
                .hasMessageContaining("exceeds the remaining refundable balance");

        assertThat(refundRepository.findByBookingId(bookingId)).isEmpty();
        assertThat(reloadPayment(bookingId).getStatus())
                .as("a rejected refund must leave the payment intact")
                .isEqualTo(PaymentStatus.PAID);
    }

    @Test
    @DisplayName("a partial refund keeps the payment PAID; a full one flips it to REFUNDED")
    void partialThenFullRefund() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "ref-part-1");
        verifyIssuedOrder(order, guestId, "ref-part-2");

        paymentService.initiateRefund(bookingId, 200_000L, "partial", adminId, "ref-part-3");
        assertThat(reloadPayment(bookingId).getStatus())
                .as("a partial refund leaves the payment paid").isEqualTo(PaymentStatus.PAID);

        // The remaining balance is what a full refund now means.
        paymentService.initiateRefund(bookingId, null, "rest", adminId, "ref-part-4");
        assertThat(reloadPayment(bookingId).getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(refundRepository.findByBookingId(bookingId)).hasSize(2);
    }

    @Test
    @DisplayName("a repeated refund request with the same key issues one refund")
    void refundIsIdempotent() {
        UUID bookingId = confirmedBooking();
        PaymentResponse order = createOrder(bookingId, guestId, "ref-idem-1");
        verifyIssuedOrder(order, guestId, "ref-idem-2");

        RefundResponse first =
                paymentService.initiateRefund(bookingId, null, "once", adminId, "ref-idem-3");
        RefundResponse second =
                paymentService.initiateRefund(bookingId, null, "once", adminId, "ref-idem-3");

        assertThat(second.getId()).isEqualTo(first.getId());
        assertThat(refundRepository.findByBookingId(bookingId))
                .as("a double-clicked refund must create one row").hasSize(1);
    }

    @Test
    @DisplayName("an unpaid booking cannot be refunded")
    void cannotRefundAnUnpaidBooking() {
        UUID bookingId = confirmedBooking();
        createOrder(bookingId, guestId, "ref-unpaid-1");

        assertThatThrownBy(() -> paymentService.initiateRefund(
                        bookingId, null, "nope", adminId, "ref-unpaid-2"))
                .hasMessageContaining("Only a paid booking");
    }

    // ===================================================================
    // 25: durable schema guarantees
    // ===================================================================

    @Test
    @DisplayName("PostgreSQL itself refuses a second payment row for one booking")
    void databaseRefusesDuplicatePaymentRows() {
        UUID bookingId = confirmedBooking();
        createOrder(bookingId, guestId, "db-unique-1");

        // Proves the constraint exists rather than trusting the application
        // check: a raw second INSERT must be rejected by the database.
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(s -> jdbcTemplate.update(
                        "INSERT INTO payments (id, booking_id, amount, currency, status, provider, version) "
                                + "VALUES (?, ?, 1, 'INR', 'CREATED', 'RAZORPAY', 0)",
                        UUID.randomUUID(), bookingId)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(paymentRepository.findByBookingId(bookingId)).isPresent();
    }

    @Test
    @DisplayName("the idempotency ledger is durable and scoped per user")
    void idempotencyLedgerIsDurable() {
        UUID bookingId = confirmedBooking();
        createOrder(bookingId, guestId, "ledger-1");

        // Persisted, not held in memory: a fresh repository read finds it, so
        // the guarantee survives a restart and works across instances.
        assertThat(paymentIdempotencyKeyRepository.countByUserId(guestId)).isEqualTo(1);
        assertThat(paymentIdempotencyKeyRepository.countByUserId(otherGuestId)).isZero();
        assertThat(paymentIdempotencyKeyRepository.findByUserIdAndOperationAndIdempotencyKey(
                guestId, "CREATE_ORDER", "ledger-1")).isPresent();
    }
}
