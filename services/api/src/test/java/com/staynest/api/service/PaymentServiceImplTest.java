package com.staynest.api.service;

import com.staynest.api.dto.request.CreatePaymentOrderRequest;
import com.staynest.api.dto.request.VerifyPaymentRequest;
import com.staynest.api.dto.response.PaymentResponse;
import com.staynest.api.dto.response.RefundResponse;
import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Payment;
import com.staynest.api.entity.PaymentProviderEvent;
import com.staynest.api.entity.Property;
import com.staynest.api.entity.Refund;
import com.staynest.api.entity.User;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.PaymentStatus;
import com.staynest.api.enums.RefundStatus;
import com.staynest.api.enums.UserRole;
import com.staynest.api.enums.UserStatus;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.exception.ResourceNotFoundException;
import com.staynest.api.payment.DemoPaymentGateway;
import com.staynest.api.payment.PaymentGateway;
import com.staynest.api.payment.PaymentProviderException;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PaymentProviderEventRepository;
import com.staynest.api.repository.PaymentRepository;
import com.staynest.api.repository.RefundRepository;
import com.staynest.api.service.impl.PaymentServiceImpl;
import com.staynest.api.webhook.WebhookProcessingResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Unit tests for PaymentServiceImpl branches the HTTP-level ITs do not
 * reach: the concurrent-insert adoption paths in persistOrder, the
 * verifyPayment replay/claim/refunded/mismatch exits, webhook
 * malformed/failure/refund-event handling, refund planning guards, and
 * demoCheckoutFor's branches. The happy lifecycle itself is covered by
 * PaymentLifecycleIT / PaymentConcurrencyIT against real PostgreSQL.
 *
 * The TransactionTemplate mock invokes callbacks inline (with a null
 * status), which is exactly how the production code uses it — each
 * callback is a self-contained unit of work.
 */
class PaymentServiceImplTest {

    private final PaymentRepository paymentRepository = Mockito.mock(PaymentRepository.class);
    private final RefundRepository refundRepository = Mockito.mock(RefundRepository.class);
    private final BookingRepository bookingRepository = Mockito.mock(BookingRepository.class);
    private final PaymentProviderEventRepository providerEventRepository = Mockito.mock(PaymentProviderEventRepository.class);
    private final PaymentIdempotencyService idempotency = Mockito.mock(PaymentIdempotencyService.class);
    private final PaymentGateway gateway = Mockito.mock(PaymentGateway.class);
    private final TransactionTemplate tx = Mockito.mock(TransactionTemplate.class);
    private final JdbcTemplate jdbcTemplate = Mockito.mock(JdbcTemplate.class);
    private final tools.jackson.databind.ObjectMapper objectMapper = new tools.jackson.databind.ObjectMapper();

    private PaymentServiceImpl service;
    private final UUID guestId = UUID.randomUUID();
    private final UUID bookingId = UUID.randomUUID();

    @BeforeEach
    void setUp() throws Exception {
        Mockito.clearInvocations(paymentRepository, refundRepository, bookingRepository,
                providerEventRepository, idempotency, gateway, jdbcTemplate);
        service = new PaymentServiceImpl(paymentRepository, refundRepository, bookingRepository,
                providerEventRepository, idempotency, gateway, tx, objectMapper, jdbcTemplate);
        ReflectionTestUtils.setField(service, "currency", "INR");
        ReflectionTestUtils.setField(service, "demoMode", false);

        lenient().when(tx.execute(any(TransactionCallback.class))).thenAnswer(inv -> {
            TransactionCallback<?> callback = inv.getArgument(0);
            return callback.doInTransaction(null);
        });
        Mockito.doAnswer(inv -> {
            Consumer<?> consumer = inv.getArgument(0);
            consumer.accept(null);
            return null;
        }).when(tx).executeWithoutResult(any(Consumer.class));

        lenient().when(idempotency.hashRequest(anyString())).thenReturn("req-hash");
        lenient().when(idempotency.findCompleted(any(), anyString(), any())).thenReturn(Optional.empty());
        lenient().when(idempotency.claim(any(), anyString(), any(), anyString())).thenReturn(true);
        lenient().when(idempotency.serialise(any())).thenReturn("{}");
        lenient().when(gateway.provider()).thenReturn("RAZORPAY");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private User user(UUID id, String email) {
        User u = User.builder().email(email).passwordHash("hash").firstName("Test")
                .lastName("User").role(UserRole.GUEST).status(UserStatus.ACTIVE).build();
        u.setId(id);
        return u;
    }

    private Booking booking(BookingStatus status, long totalAmount) {
        User guest = user(guestId, "guest@example.com");
        User host = user(UUID.randomUUID(), "host@example.com");
        Property property = Property.builder().title("Villa").host(host).build();
        property.setId(UUID.randomUUID());
        Booking booking = Booking.builder()
                .guest(guest).host(host).property(property)
                .status(status).totalAmount(totalAmount).build();
        booking.setId(bookingId);
        return booking;
    }

    private Payment payment(Booking booking, PaymentStatus status, String orderId) {
        Payment payment = Payment.builder()
                .booking(booking)
                .razorpayOrderId(orderId)
                .amount(booking.getTotalAmount())
                .currency("INR")
                .status(status)
                .provider("RAZORPAY")
                .build();
        payment.setId(UUID.randomUUID());
        return payment;
    }

    private CreatePaymentOrderRequest orderRequest() {
        return CreatePaymentOrderRequest.builder().bookingId(bookingId).build();
    }

    private VerifyPaymentRequest verifyRequest(String orderId) {
        return VerifyPaymentRequest.builder()
                .razorpayOrderId(orderId)
                .razorpayPaymentId("pay_1")
                .razorpaySignature("sig_1")
                .build();
    }

    // ── createOrder ──────────────────────────────────────────────────────────

    @Test
    void createOrder_freshInsertUsesServerSideAmount() {
        Booking booking = booking(BookingStatus.CONFIRMED, 2714000L);
        Payment saved = payment(booking, PaymentStatus.CREATED, "order_new_1");
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId))
                .thenReturn(Optional.empty(), Optional.of(saved));
        when(gateway.createOrder(2714000L, "INR", bookingId.toString())).thenReturn("order_new_1");
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any())).thenReturn(1);

        PaymentResponse response = service.createOrder(orderRequest(), guestId, "key-1");

        assertThat(response.getRazorpayOrderId()).isEqualTo("order_new_1");
        assertThat(response.getAmount()).isEqualTo(2714000L);
        assertThat(response.getBookingId()).isEqualTo(bookingId);
        assertThat(response.getDemoCheckout()).isNull(); // demoMode=false
        verify(idempotency).complete(guestId, PaymentIdempotencyService.OP_CREATE_ORDER, "key-1", "{}");
    }

    @Test
    void createOrder_bookingNotFound() {
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.createOrder(orderRequest(), guestId, "k"));
        verify(gateway, never()).createOrder(any(Long.class), any(), any());
    }

    @Test
    void createOrder_zeroAmountRejectedBeforeProvider() {
        when(bookingRepository.findById(bookingId))
                .thenReturn(Optional.of(booking(BookingStatus.CONFIRMED, 0L)));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.createOrder(orderRequest(), guestId, "k"));
        assertThat(ex.getMessage()).contains("no payable amount");
        verify(gateway, never()).createOrder(any(Long.class), any(), any());
    }

    @Test
    void createOrder_terminalPaymentRejectedWithStatusSpecificMessage() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));

        when(paymentRepository.findByBookingId(bookingId))
                .thenReturn(Optional.of(payment(booking, PaymentStatus.PAID, "order_x")));
        BusinessRuleException paid = assertThrows(BusinessRuleException.class,
                () -> service.createOrder(orderRequest(), guestId, "k"));
        assertThat(paid.getMessage()).contains("already been paid");

        when(paymentRepository.findByBookingId(bookingId))
                .thenReturn(Optional.of(payment(booking, PaymentStatus.REFUNDED, "order_x")));
        BusinessRuleException refunded = assertThrows(BusinessRuleException.class,
                () -> service.createOrder(orderRequest(), guestId, "k"));
        assertThat(refunded.getMessage()).contains("already been refunded");
    }

    @Test
    void createOrder_reusableLiveOrderSkipsProvider() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment existing = payment(booking, PaymentStatus.CREATED, "order_existing");
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(existing));

        PaymentResponse response = service.createOrder(orderRequest(), guestId, "k");

        assertThat(response.getRazorpayOrderId()).isEqualTo("order_existing");
        verify(gateway, never()).createOrder(any(Long.class), any(), any());
    }

    @Test
    void createOrder_providerFailureReleasesKeyAndThrowsBusinessRule() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.empty());
        when(gateway.createOrder(any(Long.class), any(), any()))
                .thenThrow(new PaymentProviderException("provider down", new RuntimeException("x")));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.createOrder(orderRequest(), guestId, "key-9"));
        assertThat(ex.getMessage()).contains("payment provider could not start");
        verify(idempotency).release(guestId, PaymentIdempotencyService.OP_CREATE_ORDER, "key-9");
    }

    @Test
    void createOrder_completedReplayReturnsStoredResponse() {
        var canned = PaymentResponse.builder().razorpayOrderId("order_cached").build();
        when(idempotency.findCompleted(guestId, PaymentIdempotencyService.OP_CREATE_ORDER, "key-1"))
                .thenReturn(Optional.of(new PaymentIdempotencyService.IdempotentResult("{\"cached\":true}", "req-hash")));
        when(idempotency.deserialise("{\"cached\":true}", PaymentResponse.class)).thenReturn(canned);

        PaymentResponse response = service.createOrder(orderRequest(), guestId, "key-1");

        assertThat(response).isEqualTo(canned);
        verify(gateway, never()).createOrder(any(Long.class), any(), any());
        verify(bookingRepository, never()).findById(any());
    }

    @Test
    void createOrder_replayWithDifferentBodyRejected() {
        when(idempotency.findCompleted(guestId, PaymentIdempotencyService.OP_CREATE_ORDER, "key-1"))
                .thenReturn(Optional.of(new PaymentIdempotencyService.IdempotentResult("{}", "OTHER-HASH")));

        assertThrows(BusinessRuleException.class,
                () -> service.createOrder(orderRequest(), guestId, "key-1"));
    }

    @Test
    void createOrder_claimConflictReturnsInFlightIntent() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment inFlight = payment(booking, PaymentStatus.CREATED, "order_inflight");
        when(idempotency.claim(guestId, PaymentIdempotencyService.OP_CREATE_ORDER, "key-1", "req-hash"))
                .thenReturn(false);
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(inFlight));

        PaymentResponse response = service.createOrder(orderRequest(), guestId, "key-1");

        assertThat(response.getRazorpayOrderId()).isEqualTo("order_inflight");
        verify(gateway, never()).createOrder(any(Long.class), any(), any());
    }

    @Test
    void persistOrder_concurrentWinnerReusableIsAdopted() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment winner = payment(booking, PaymentStatus.CREATED, "order_winner");
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId))
                .thenReturn(Optional.empty(), Optional.of(winner));
        when(gateway.createOrder(any(Long.class), any(), any())).thenReturn("order_new_1");
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any())).thenReturn(0);

        PaymentResponse response = service.createOrder(orderRequest(), guestId, "k");

        assertThat(response.getRazorpayOrderId()).isEqualTo("order_winner");
        verify(paymentRepository, never()).saveAndFlush(any(Payment.class));
    }

    @Test
    void persistOrder_concurrentWinnerNotReusableIsRestarted() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment winner = payment(booking, PaymentStatus.FAILED, "order_old");
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId))
                .thenReturn(Optional.empty(), Optional.of(winner));
        when(gateway.createOrder(any(Long.class), any(), any())).thenReturn("order_new_1");
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any())).thenReturn(0);
        when(paymentRepository.saveAndFlush(winner)).thenReturn(winner);

        PaymentResponse response = service.createOrder(orderRequest(), guestId, "k");

        assertThat(response.getRazorpayOrderId()).isEqualTo("order_new_1");
        assertThat(winner.getStatus()).isEqualTo(PaymentStatus.CREATED);
        verify(paymentRepository).saveAndFlush(winner);
    }

    @Test
    void persistOrder_concurrentWinnerVanishesFailsCleanly() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.empty(), Optional.empty());
        when(gateway.createOrder(any(Long.class), any(), any())).thenReturn("order_new_1");
        when(jdbcTemplate.update(anyString(), any(), any(), any(), any(), any(), any())).thenReturn(0);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.createOrder(orderRequest(), guestId, "k"));
        assertThat(ex.getMessage()).contains("already being created");
    }

    @Test
    void createOrder_demoModeWithNonDemoGatewayHasNullSignature() {
        ReflectionTestUtils.setField(service, "demoMode", true);
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment existing = payment(booking, PaymentStatus.CREATED, "order_demo_x");
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(existing));

        PaymentResponse response = service.createOrder(orderRequest(), guestId, "k");

        assertThat(response.getDemoCheckout()).isNotNull();
        assertThat(response.getDemoCheckout().getPaymentId())
                .isEqualTo(DemoPaymentGateway.PAYMENT_PREFIX + existing.getId());
        assertThat(response.getDemoCheckout().getSignature()).isNull(); // mock gateway is not a DemoPaymentGateway
    }

    @Test
    void createOrder_demoModeWithRealDemoGatewaySignsCheckout() {
        DemoPaymentGateway demoGateway = new DemoPaymentGateway("demo-secret");
        PaymentServiceImpl demoService = new PaymentServiceImpl(paymentRepository, refundRepository,
                bookingRepository, providerEventRepository, idempotency, demoGateway, tx, objectMapper, jdbcTemplate);
        ReflectionTestUtils.setField(demoService, "currency", "INR");
        ReflectionTestUtils.setField(demoService, "demoMode", true);
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment existing = payment(booking, PaymentStatus.CREATED, "order_demo_x");
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(existing));

        PaymentResponse response = demoService.createOrder(orderRequest(), guestId, "k");

        String expectedPaymentId = DemoPaymentGateway.PAYMENT_PREFIX + existing.getId();
        assertThat(response.getDemoCheckout().getPaymentId()).isEqualTo(expectedPaymentId);
        assertThat(response.getDemoCheckout().getSignature())
                .isEqualTo(demoGateway.hmac("order_demo_x|" + expectedPaymentId));
    }

    // ── verifyPayment ────────────────────────────────────────────────────────

    @Test
    void verifyPayment_successMarksPaid() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment payment = payment(booking, PaymentStatus.CREATED, "order_1");
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(payment)).thenReturn(payment);
        when(gateway.verifyCheckoutSignature("order_1", "pay_1", "sig_1")).thenReturn(true);

        PaymentResponse response = service.verifyPayment(verifyRequest("order_1"), guestId, "key-1");

        assertThat(response.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(payment.getRazorpayPaymentId()).isEqualTo("pay_1");
        verify(idempotency).complete(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT, "key-1", "{}");
    }

    @Test
    void verifyPayment_badSignatureReleasesKeyAndLeavesPaymentRetryable() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment payment = payment(booking, PaymentStatus.CREATED, "order_1");
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(gateway.verifyCheckoutSignature(any(), any(), any())).thenReturn(false);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.verifyPayment(verifyRequest("order_1"), guestId, "key-1"));

        assertThat(ex.getMessage()).contains("could not be verified");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CREATED);
        verify(idempotency).release(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT, "key-1");
    }

    @Test
    void verifyPayment_alreadyPaidShortCircuits() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment payment = payment(booking, PaymentStatus.PAID, "order_1");
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));

        PaymentResponse response = service.verifyPayment(verifyRequest("order_1"), guestId, "k");

        assertThat(response.getStatus()).isEqualTo(PaymentStatus.PAID);
        verify(gateway, never()).verifyCheckoutSignature(any(), any(), any());
    }

    @Test
    void verifyPayment_refundedRejectedAndOrderMismatchRejected() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment refunded = payment(booking, PaymentStatus.REFUNDED, "order_1");
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(refunded));
        when(paymentRepository.findById(refunded.getId())).thenReturn(Optional.of(refunded));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.verifyPayment(verifyRequest("order_1"), guestId, "k"));
        assertThat(ex.getMessage()).contains("already been refunded");

        Payment byOrder = payment(booking, PaymentStatus.CREATED, "order_1");
        Payment byId = payment(booking, PaymentStatus.CREATED, "order_other");
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(byOrder));
        when(paymentRepository.findById(byOrder.getId())).thenReturn(Optional.of(byId));

        BusinessRuleException mismatch = assertThrows(BusinessRuleException.class,
                () -> service.verifyPayment(verifyRequest("order_1"), guestId, "k"));
        assertThat(mismatch.getMessage()).contains("reference mismatch");
    }

    @Test
    void verifyPayment_unknownOrderThrowsNotFound() {
        when(paymentRepository.findByRazorpayOrderId("order_missing")).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.verifyPayment(verifyRequest("order_missing"), guestId, "k"));
    }

    @Test
    void verifyPayment_replayReturnsStoredAndClaimConflictRejected() {
        var canned = PaymentResponse.builder().status(PaymentStatus.PAID).build();
        when(idempotency.findCompleted(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT, "key-1"))
                .thenReturn(Optional.of(new PaymentIdempotencyService.IdempotentResult("{\"s\":\"PAID\"}", "req-hash")));
        when(idempotency.deserialise("{\"s\":\"PAID\"}", PaymentResponse.class)).thenReturn(canned);

        assertThat(service.verifyPayment(verifyRequest("order_1"), guestId, "key-1")).isEqualTo(canned);
        verify(gateway, never()).verifyCheckoutSignature(any(), any(), any());

        // Claim lost the race on a verify (which carries no booking id): the
        // in-flight helper must refuse rather than guess.
        when(idempotency.findCompleted(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT, "key-2"))
                .thenReturn(Optional.empty());
        when(idempotency.claim(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT, "key-2", "req-hash"))
                .thenReturn(false);
        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.verifyPayment(verifyRequest("order_1"), guestId, "key-2"));
        assertThat(ex.getMessage()).contains("already being processed");
    }

    // ── webhook ──────────────────────────────────────────────────────────────

    private PaymentProviderEvent stubWebhookReceipt() {
        PaymentProviderEvent receipt = PaymentProviderEvent.builder()
                .provider(PaymentProviderEvent.PROVIDER_RAZORPAY)
                .eventId("evt-x").eventType("payment.captured")
                .payloadHash("h").status(PaymentProviderEvent.ProviderEventStatus.RECEIVED)
                .build();
        receipt.stampReceivedAt();
        lenient().when(providerEventRepository.existsByProviderAndEventId(eq("RAZORPAY"), anyString()))
                .thenReturn(false);
        lenient().when(providerEventRepository.saveAndFlush(any(PaymentProviderEvent.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        lenient().when(providerEventRepository.findByProviderAndEventId(eq("RAZORPAY"), anyString()))
                .thenReturn(Optional.of(receipt));
        return receipt;
    }

    private String capturedBody(String orderId) {
        return "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"pay_9\",\"order_id\":\"" + orderId + "\"}}}}";
    }

    @Test
    void webhook_invalidSignatureRejectedBeforeParsing() {
        when(gateway.verifyWebhookSignature("body", "bad")).thenReturn(false);

        var result = service.handleWebhook("body", "bad");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.REJECTED);
        verify(providerEventRepository, never()).saveAndFlush(any());
    }

    @Test
    void webhook_malformedPayloadRejectedAfterValidSignature() {
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);

        var result = service.handleWebhook("this is not json", "sig");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.REJECTED);
        assertThat(result.detail()).isEqualTo("malformed payload");
    }

    @Test
    void webhook_duplicateDeliveryIgnored() {
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        when(providerEventRepository.existsByProviderAndEventId(eq("RAZORPAY"), anyString())).thenReturn(true);

        var result = service.handleWebhook(capturedBody("order_1"), "sig");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.DUPLICATE);
    }

    @Test
    void webhook_capturedAppliesAndRecordsProcessedOutcome() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment payment = payment(booking, PaymentStatus.CREATED, "order_1");
        PaymentProviderEvent receipt = stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(payment)).thenReturn(payment);

        var result = service.handleWebhook(capturedBody("order_1"), "sig");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.PROCESSED);
        assertThat(result.detail()).isEqualTo("applied");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
        assertThat(receipt.getStatus()).isEqualTo(PaymentProviderEvent.ProviderEventStatus.PROCESSED);
    }

    @Test
    void webhook_capturedMissingOrderIdFailsAndMarksEventFailed() {
        PaymentProviderEvent receipt = stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        String body = "{\"event\":\"payment.captured\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_9\"}}}}";

        var result = service.handleWebhook(body, "sig");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.FAILED);
        assertThat(result.detail()).isEqualTo("missing order id");
        assertThat(receipt.getStatus()).isEqualTo(PaymentProviderEvent.ProviderEventStatus.FAILED);
    }

    @Test
    void webhook_unknownOrderIgnoredAndUnsupportedTypeIgnored() {
        stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        when(paymentRepository.findByRazorpayOrderId(any())).thenReturn(Optional.empty());

        var unknown = service.handleWebhook(capturedBody("order_missing"), "sig");
        assertThat(unknown.outcome()).isEqualTo(WebhookProcessingResult.Outcome.IGNORED);

        var unsupported = service.handleWebhook("{\"event\":\"order.paid\",\"payload\":{}}", "sig");
        assertThat(unsupported.outcome()).isEqualTo(WebhookProcessingResult.Outcome.IGNORED);
        assertThat(unsupported.detail()).isEqualTo("unsupported event type");
    }

    @Test
    void webhook_failedEventAppliesAndNeverDowngradesPaid() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment payment = payment(booking, PaymentStatus.CREATED, "order_1");
        stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(payment)).thenReturn(payment);
        String body = "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"pay_9\",\"order_id\":\"order_1\",\"error_description\":\"card declined\"}}}}";

        var applied = service.handleWebhook(body, "sig");
        assertThat(applied.detail()).isEqualTo("applied");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(payment.getFailureReason()).isEqualTo("card declined");

        // A second failed event for an order that is now PAID must be absorbed.
        Payment paid = payment(booking, PaymentStatus.PAID, "order_1");
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(paid));
        when(paymentRepository.findById(paid.getId())).thenReturn(Optional.of(paid));
        var absorbed = service.handleWebhook(body, "sig");
        assertThat(absorbed.detail()).isEqualTo("ignored-PAID");
        assertThat(paid.getStatus()).isEqualTo(PaymentStatus.PAID);
    }

    @Test
    void webhook_failedMissingOrderIdFailsAndUnknownOrderIgnored() {
        stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        String missingOrder = "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_9\"}}}}";
        assertThat(service.handleWebhook(missingOrder, "sig").outcome())
                .isEqualTo(WebhookProcessingResult.Outcome.FAILED);

        when(paymentRepository.findByRazorpayOrderId(any())).thenReturn(Optional.empty());
        String unknownOrder = "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"pay_9\",\"order_id\":\"order_nope\"}}}}";
        assertThat(service.handleWebhook(unknownOrder, "sig").outcome())
                .isEqualTo(WebhookProcessingResult.Outcome.IGNORED);
    }

    @Test
    void webhook_refundEventsLifecycle() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment payment = payment(booking, PaymentStatus.PAID, "order_1");
        Refund refund = Refund.builder()
                .payment(payment).booking(booking).amount(40000L)
                .status(RefundStatus.INITIATED).build();
        refund.setId(UUID.randomUUID());
        stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);

        // Missing refund id -> FAILED
        String missingId = "{\"event\":\"refund.processed\",\"payload\":{\"refund\":{\"entity\":{}}}}";
        assertThat(service.handleWebhook(missingId, "sig").outcome())
                .isEqualTo(WebhookProcessingResult.Outcome.FAILED);

        // Unknown refund -> IGNORED
        when(refundRepository.findByRazorpayRefundId(any())).thenReturn(Optional.empty());
        String unknown = "{\"event\":\"refund.processed\",\"payload\":{\"refund\":{\"entity\":{\"id\":\"rfnd_nope\"}}}}";
        assertThat(service.handleWebhook(unknown, "sig").outcome())
                .isEqualTo(WebhookProcessingResult.Outcome.IGNORED);

        // refund.processed applies
        when(refundRepository.findByRazorpayRefundId("rfnd_1")).thenReturn(Optional.of(refund));
        when(refundRepository.findById(refund.getId())).thenReturn(Optional.of(refund));
        when(refundRepository.saveAndFlush(refund)).thenReturn(refund);
        String processed = "{\"event\":\"refund.processed\",\"payload\":{\"refund\":{\"entity\":{\"id\":\"rfnd_1\"}}}}";
        var applied = service.handleWebhook(processed, "sig");
        assertThat(applied.detail()).isEqualTo("applied");
        assertThat(refund.getStatus()).isEqualTo(RefundStatus.PROCESSED);
        assertThat(refund.getRazorpayRefundId()).isEqualTo("rfnd_1");

        // Replay on the processed refund is a no-op.
        var replay = service.handleWebhook(processed, "sig");
        assertThat(replay.detail()).isEqualTo("already-processed");

        // refund.failed marks a fresh refund failed.
        Refund refund2 = Refund.builder()
                .payment(payment).booking(booking).amount(10000L)
                .status(RefundStatus.INITIATED).build();
        refund2.setId(UUID.randomUUID());
        when(refundRepository.findByRazorpayRefundId("rfnd_2")).thenReturn(Optional.of(refund2));
        when(refundRepository.findById(refund2.getId())).thenReturn(Optional.of(refund2));
        String failedBody = "{\"event\":\"refund.failed\",\"payload\":{\"refund\":{\"entity\":{\"id\":\"rfnd_2\"}}}}";
        assertThat(service.handleWebhook(failedBody, "sig").detail()).isEqualTo("applied");
        assertThat(refund2.getStatus()).isEqualTo(RefundStatus.FAILED);
    }

    @Test
    void webhook_applyFailureReturnsFailedAndMarksEventFailed() {
        PaymentProviderEvent receipt = stubWebhookReceipt();
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment payment = payment(booking, PaymentStatus.CREATED, "order_1");
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        // The transactional re-read blows up (e.g. row vanished concurrently).
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.empty());

        var result = service.handleWebhook(capturedBody("order_1"), "sig");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.FAILED);
        assertThat(receipt.getStatus()).isEqualTo(PaymentProviderEvent.ProviderEventStatus.FAILED);
        assertThat(receipt.getErrorMessage()).contains("NoSuchElementException");
    }

    // ── initiateRefund ───────────────────────────────────────────────────────

    private Payment paidPaymentWith(long amount, String providerPaymentId) {
        Booking booking = booking(BookingStatus.CONFIRMED, amount);
        Payment payment = payment(booking, PaymentStatus.PAID, "order_1");
        payment.setRazorpayPaymentId(providerPaymentId);
        payment.setAmount(amount);
        return payment;
    }

    private Refund existingRefund(Payment payment, long amount, RefundStatus status) {
        Refund refund = Refund.builder()
                .payment(payment).booking(payment.getBooking()).amount(amount).status(status).build();
        refund.setId(UUID.randomUUID());
        return refund;
    }

    @Test
    void initiateRefund_fullRemainingFlipsPaymentToRefunded() {
        Payment payment = paidPaymentWith(100000L, "pay_1");
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(payment));
        when(refundRepository.findByBookingId(bookingId)).thenReturn(List.of(
                existingRefund(payment, 30000L, RefundStatus.PROCESSED),
                existingRefund(payment, 50000L, RefundStatus.FAILED),
                existingRefund(payment, 20000L, RefundStatus.INITIATED)));
        when(gateway.createRefund("pay_1", 50000L, bookingId.toString())).thenReturn("rfnd_1");
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(payment)).thenReturn(payment);
        when(refundRepository.saveAndFlush(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));

        RefundResponse response = service.initiateRefund(bookingId, null, "Guest request", guestId, "k1");

        assertThat(response.getAmount()).isEqualTo(50000L);
        assertThat(response.getRazorpayRefundId()).isEqualTo("rfnd_1");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        verify(idempotency).complete(guestId, PaymentIdempotencyService.OP_REFUND, "k1", "{}");
    }

    @Test
    void initiateRefund_partialLeavesPaymentPaid() {
        Payment payment = paidPaymentWith(100000L, "pay_1");
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(payment));
        when(refundRepository.findByBookingId(bookingId)).thenReturn(List.of());
        when(gateway.createRefund("pay_1", 10000L, bookingId.toString())).thenReturn("rfnd_2");
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(payment)).thenReturn(payment);
        when(refundRepository.saveAndFlush(any(Refund.class))).thenAnswer(inv -> inv.getArgument(0));

        service.initiateRefund(bookingId, 10000L, null, guestId, "k");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PAID);
    }

    @Test
    void initiateRefund_guardsFailBeforeProviderCall() {
        // No payment row at all.
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class,
                () -> service.initiateRefund(bookingId, null, null, guestId, "k"));

        // Payment exists but is not PAID.
        Payment unpaid = payment(booking(BookingStatus.CONFIRMED, 100000L), PaymentStatus.CREATED, "order_1");
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(unpaid));
        assertThrows(BusinessRuleException.class,
                () -> service.initiateRefund(bookingId, null, null, guestId, "k"));

        // PAID but no provider reference.
        Payment noRef = paidPaymentWith(100000L, null);
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(noRef));
        BusinessRuleException noRefEx = assertThrows(BusinessRuleException.class,
                () -> service.initiateRefund(bookingId, null, null, guestId, "k"));
        assertThat(noRefEx.getMessage()).contains("no provider reference");

        // Fully refunded already (remaining = 0).
        Payment paid = paidPaymentWith(100000L, "pay_1");
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(paid));
        when(refundRepository.findByBookingId(bookingId))
                .thenReturn(List.of(existingRefund(paid, 100000L, RefundStatus.PROCESSED)));
        BusinessRuleException fully = assertThrows(BusinessRuleException.class,
                () -> service.initiateRefund(bookingId, null, null, guestId, "k"));
        assertThat(fully.getMessage()).contains("already been fully refunded");

        // Non-positive amount.
        when(refundRepository.findByBookingId(bookingId)).thenReturn(List.of());
        BusinessRuleException zero = assertThrows(BusinessRuleException.class,
                () -> service.initiateRefund(bookingId, 0L, null, guestId, "k"));
        assertThat(zero.getMessage()).contains("greater than zero");

        // Amount exceeds remaining balance.
        BusinessRuleException exceeds = assertThrows(BusinessRuleException.class,
                () -> service.initiateRefund(bookingId, 100001L, null, guestId, "k"));
        assertThat(exceeds.getMessage()).contains("exceeds the remaining");

        verify(gateway, never()).createRefund(any(), any(Long.class), any());
    }

    @Test
    void initiateRefund_providerFailureReleasesKeyAndThrows() {
        Payment payment = paidPaymentWith(100000L, "pay_1");
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(payment));
        when(refundRepository.findByBookingId(bookingId)).thenReturn(List.of());
        when(gateway.createRefund(any(), any(Long.class), any()))
                .thenThrow(new PaymentProviderException("provider down", new RuntimeException("x")));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.initiateRefund(bookingId, null, "r", guestId, "key-r"));
        assertThat(ex.getMessage()).contains("could not process this refund");
        verify(idempotency).release(guestId, PaymentIdempotencyService.OP_REFUND, "key-r");
    }

    @Test
    void initiateRefund_claimConflictRejectedAndReplayShortCircuits() {
        when(idempotency.claim(guestId, PaymentIdempotencyService.OP_REFUND, "k-claim", "req-hash"))
                .thenReturn(false);
        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> service.initiateRefund(bookingId, 100L, "r", guestId, "k-claim"));
        assertThat(ex.getMessage()).contains("already being processed");

        var canned = RefundResponse.builder().amount(777L).build();
        when(idempotency.findCompleted(guestId, PaymentIdempotencyService.OP_REFUND, "k-replay"))
                .thenReturn(Optional.of(new PaymentIdempotencyService.IdempotentResult("{\"a\":777}", "req-hash")));
        when(idempotency.deserialise("{\"a\":777}", RefundResponse.class)).thenReturn(canned);

        assertThat(service.initiateRefund(bookingId, 100L, "r", guestId, "k-replay")).isEqualTo(canned);
        verify(gateway, never()).createRefund(any(), any(Long.class), any());
    }

    // ── getPaymentByBooking ──────────────────────────────────────────────────

    @Test
    void getPaymentByBooking_guestAndHostAllowedStrangerDenied() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        UUID hostId = booking.getHost().getId();
        Payment payment = payment(booking, PaymentStatus.PAID, "order_1");
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.of(payment));

        assertThat(service.getPaymentByBooking(bookingId, guestId)).isPresent();
        assertThat(service.getPaymentByBooking(bookingId, hostId)).isPresent();
        assertThrows(AccessDeniedException.class,
                () -> service.getPaymentByBooking(bookingId, UUID.randomUUID()));
    }

    @Test
    void getPaymentByBooking_notFoundAndUnpaid() {
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.empty());
        assertThrows(ResourceNotFoundException.class,
                () -> service.getPaymentByBooking(bookingId, guestId));

        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        when(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking));
        when(paymentRepository.findByBookingId(bookingId)).thenReturn(Optional.empty());
        assertThat(service.getPaymentByBooking(bookingId, guestId)).isEmpty();
    }

    // ── webhook edge cases (2026-12-10) ──────────────────────────────────────

    @Test
    void webhook_failedWithoutErrorDescriptionUsesDefaultReason() {
        Booking booking = booking(BookingStatus.CONFIRMED, 100000L);
        Payment payment = payment(booking, PaymentStatus.CREATED, "order_1");
        stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        when(paymentRepository.findByRazorpayOrderId("order_1")).thenReturn(Optional.of(payment));
        when(paymentRepository.findById(payment.getId())).thenReturn(Optional.of(payment));
        when(paymentRepository.saveAndFlush(payment)).thenReturn(payment);
        String body = "{\"event\":\"payment.failed\",\"payload\":{\"payment\":{\"entity\":{"
                + "\"id\":\"pay_9\",\"order_id\":\"order_1\"}}}}";

        var result = service.handleWebhook(body, "sig");

        assertThat(result.detail()).isEqualTo("applied");
        assertThat(payment.getFailureReason()).isEqualTo("payment.failed");
    }

    @Test
    void webhook_explicitEventIdsArePreferredForDeduplication() {
        stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);
        when(paymentRepository.findByRazorpayOrderId(any())).thenReturn(Optional.empty());

        service.handleWebhook("{\"id\":\"evt_top\",\"event\":\"payment.captured\",\"event_id\":\"evt_42\","
                + "\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_9\",\"order_id\":\"order_1\"}}}}", "sig");
        service.handleWebhook("{\"id\":\"evt_43\",\"event\":\"payment.captured\","
                + "\"payload\":{\"payment\":{\"entity\":{\"id\":\"pay_9\",\"order_id\":\"order_1\"}}}}", "sig");

        var captor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(providerEventRepository, org.mockito.Mockito.times(2))
                .existsByProviderAndEventId(eq("RAZORPAY"), captor.capture());
        assertThat(captor.getAllValues()).containsExactly(
                "payment.captured:evt_42", "payment.captured:evt_43");
    }

    @Test
    void webhook_missingPayloadNodesFailAsMissingOrderId() {
        stubWebhookReceipt();
        when(gateway.verifyWebhookSignature(any(), any())).thenReturn(true);

        var result = service.handleWebhook("{\"event\":\"payment.captured\",\"payload\":{}}", "sig");

        assertThat(result.outcome()).isEqualTo(WebhookProcessingResult.Outcome.FAILED);
        assertThat(result.detail()).isEqualTo("missing order id");
    }
}
