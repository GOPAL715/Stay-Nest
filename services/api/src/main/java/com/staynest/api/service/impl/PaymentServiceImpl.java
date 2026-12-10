package com.staynest.api.service.impl;

import com.staynest.api.dto.request.CreatePaymentOrderRequest;
import com.staynest.api.dto.request.VerifyPaymentRequest;
import com.staynest.api.dto.response.PaymentResponse;
import com.staynest.api.dto.response.RefundResponse;
import com.staynest.api.entity.Booking;
import com.staynest.api.entity.Payment;
import com.staynest.api.entity.PaymentProviderEvent;
import com.staynest.api.entity.Refund;
import com.staynest.api.enums.BookingStatus;
import com.staynest.api.enums.PaymentStatus;
import com.staynest.api.enums.RefundStatus;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.exception.ResourceNotFoundException;
import com.staynest.api.payment.DemoPaymentGateway;
import com.staynest.api.payment.PaymentGateway;
import com.staynest.api.payment.PaymentProviderException;
import com.staynest.api.repository.BookingRepository;
import com.staynest.api.repository.PaymentProviderEventRepository;
import com.staynest.api.repository.PaymentRepository;
import com.staynest.api.repository.RefundRepository;
import com.staynest.api.service.PaymentIdempotencyService;
import com.staynest.api.service.PaymentService;
import com.staynest.api.webhook.WebhookProcessingResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Payment lifecycle.
 *
 * <h2>Transaction boundaries (the important part)</h2>
 * The previous implementation annotated every public method
 * {@code @Transactional} and then called Razorpay inside it, so a database
 * transaction ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â connection, locks, snapshot ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â was held open across a network
 * round trip to a third party. A slow provider drained the pool; a failed call
 * rolled back the row and orphaned the provider order.
 *
 * <p>Every provider call now happens with NO transaction open:
 * <ol>
 *   <li>transaction ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â validate and compute from trusted server-side data</li>
 *   <li><b>provider call ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â no transaction</b></li>
 *   <li>transaction ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â persist the provider identifier</li>
 * </ol>
 * If the process dies between 2 and 3 the order exists at the provider but not
 * locally; the next attempt reuses the same row, and the partial unique index
 * on {@code booking_id} makes a duplicate row impossible.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentServiceImpl implements PaymentService {

    private final PaymentRepository paymentRepository;
    private final RefundRepository refundRepository;
    private final BookingRepository bookingRepository;
    private final PaymentProviderEventRepository providerEventRepository;
    private final PaymentIdempotencyService idempotency;
    private final PaymentGateway gateway;
    private final TransactionTemplate tx;
    private final ObjectMapper objectMapper;
    private final org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Value("${app.payments.currency:INR}")
    private String currency;

    @Value("${app.payments.demo-mode:true}")
    private boolean demoMode;

    // =======================================================================
    // Create order
    // =======================================================================

    @Override
    public PaymentResponse createOrder(CreatePaymentOrderRequest request, UUID guestId,
                                       String idempotencyKey) {
        String requestHash = idempotency.hashRequest("CREATE_ORDER|" + request.getBookingId());

        Optional<PaymentResponse> replay = replayOrder(guestId, idempotencyKey, requestHash);
        if (replay.isPresent()) {
            return replay.get();
        }
        if (!idempotency.claim(guestId, PaymentIdempotencyService.OP_CREATE_ORDER,
                idempotencyKey, requestHash)) {
            // A concurrent request holds this key. Doing the work again is the
            // double-charge this exists to prevent, so we never do.
            return inFlightOrder(request, guestId, idempotencyKey);
        }
        // -- Step 1: validate, in a short transaction -------------------------
        OrderIntent intent = tx.execute(s -> prepareOrder(request.getBookingId(), guestId));

        if (intent.reusableOrderId() != null) {
            // A live order already exists: this is a retry, not a new order.
            PaymentResponse response =
                    toResponse(intent.reusable(), demoCheckoutFor(intent.reusable()));
            completeOrder(idempotencyKey, guestId, response);
            return response;
        }

        // -- Step 2: provider call, with NO transaction open ------------------
        final String providerOrderId;
        try {
            providerOrderId = gateway.createOrder(
                    intent.amount(), intent.currency(), request.getBookingId().toString());
        } catch (PaymentProviderException e) {
            // Nothing was created at the provider, so no money can have moved.
            // Releasing the key lets an honest retry proceed.
            idempotency.release(guestId, PaymentIdempotencyService.OP_CREATE_ORDER, idempotencyKey);
            log.warn("Provider rejected order creation [bookingId={}]", request.getBookingId());
            throw new BusinessRuleException(
                    "The payment provider could not start this payment. Please try again.");
        }

        // -- Step 3: persist, in a short transaction --------------------------
        Payment payment = tx.execute(s -> persistOrder(intent, providerOrderId));

        PaymentResponse response = toResponse(payment, demoCheckoutFor(payment));
        completeOrder(idempotencyKey, guestId, response);
        log.info("Payment order created [paymentId={}, bookingId={}, providerOrderId={}, amount={}]",
                payment.getId(), payment.getBooking().getId(), providerOrderId, payment.getAmount());
        return response;
    }

    /**
     * What the order needs, derived exclusively from server-side state.
     *
     * @param reusableOrderId non-null when a live order already exists, in
     *                        which case no provider call is needed at all
     */
    private record OrderIntent(
            Booking booking,
            Payment existing,
            Payment reusable,
            long amount,
            String currency,
            String reusableOrderId) {}

    /** Validates the booking and derives the amount. No provider call in here. */
    private OrderIntent prepareOrder(UUID bookingId, UUID guestId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));

        assertGuestOwnsBooking(booking, guestId);

        if (booking.getStatus() != BookingStatus.CONFIRMED) {
            throw new BusinessRuleException(
                    "Payment is only available for confirmed bookings. Current status: "
                            + booking.getStatus());
        }
        if (booking.getTotalAmount() <= 0) {
            // A zero-value order is rejected by the provider and could never be
            // reconciled, so it must not be created.
            throw new BusinessRuleException("This booking has no payable amount");
        }

        Payment payment = paymentRepository.findByBookingId(bookingId).orElse(null);
        if (payment != null && payment.isTerminal()) {
            throw new BusinessRuleException(payment.getStatus() == PaymentStatus.PAID
                    ? "This booking has already been paid"
                    : "This booking has already been refunded");
        }
        boolean reusable = payment != null
                && payment.getStatus() == PaymentStatus.CREATED
                && payment.getRazorpayOrderId() != null;

        // The amount is the booking's, never the client's.
        return new OrderIntent(booking, payment, reusable ? payment : null,
                booking.getTotalAmount(), currency, reusable ? payment.getRazorpayOrderId() : null);
    }

    /**
     * Inserts the payment row, or re-points an existing retryable row at the
     * new provider order.
     *
     * <p>Reusing the row is what fixes the retry bug: the previous code built a
     * SECOND {@code Payment} for the same booking after a failure, which the
     * {@code booking_id} unique constraint rejected with an opaque 500 ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â so a
     * guest whose payment failed could never pay again.
     */
    private Payment persistOrder(OrderIntent intent, String providerOrderId) {
        if (intent.existing() != null) {
            intent.existing().restartForNewOrder(providerOrderId);
            return paymentRepository.saveAndFlush(intent.existing());
        }

        // A native INSERT ... ON CONFLICT DO NOTHING is used rather than
        // catching a constraint violation. In PostgreSQL a violation ABORTS the
        // whole transaction, so the "adopt the winner's row" read below could
        // never execute -- the recovery would itself fail.
        int inserted = jdbcTemplate.update(
                "INSERT INTO payments (id, booking_id, razorpay_order_id, amount, currency, "
                        + " status, provider, version, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, 'CREATED', ?, 0, now(), now()) "
                        + "ON CONFLICT (booking_id) DO NOTHING",
                UUID.randomUUID(), intent.booking().getId(), providerOrderId,
                intent.amount(), intent.currency(), gateway.provider());

        if (inserted == 1) {
            return paymentRepository.findByBookingId(intent.booking().getId()).orElseThrow();
        }

        // Two concurrent first-time requests both saw no row; the unique index
        // settled it. Adopt the winner's row instead of failing the request.
        log.debug("Concurrent order creation for booking [{}]; adopting existing row",
                intent.booking().getId());
        Payment winner = paymentRepository.findByBookingId(intent.booking().getId())
                .orElseThrow(() -> new BusinessRuleException(
                        "A payment for this booking is already being created"));
        if (winner.getStatus() == PaymentStatus.CREATED && winner.getRazorpayOrderId() != null) {
            return winner;
        }
        winner.restartForNewOrder(providerOrderId);
        return paymentRepository.saveAndFlush(winner);
    }

    // =======================================================================
    // Verify payment
    // =======================================================================

    @Override
    public PaymentResponse verifyPayment(VerifyPaymentRequest request, UUID guestId,
                                         String idempotencyKey) {
        String canonical = "VERIFY_PAYMENT|" + request.getRazorpayOrderId()
                + "|" + request.getRazorpayPaymentId() + "|" + request.getRazorpaySignature();
        String requestHash = idempotency.hashRequest(canonical);

        Optional<PaymentResponse> replay =
                idempotency.findCompleted(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT,
                                idempotencyKey)
                        .map(result -> {
                            requireSameRequest(result, requestHash);
                            return idempotency.deserialise(result.responseBody(), PaymentResponse.class);
                        });
        if (replay.isPresent()) {
            return replay.get();
        }
        if (!idempotency.claim(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT,
                idempotencyKey, requestHash)) {
            return inFlightOrder(
                    CreatePaymentOrderRequest.builder().build(), guestId, idempotencyKey);
        }

        // Load the local record and check it belongs to this guest. The
        // Razorpay order id in the request is only a lookup key ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â everything
        // that matters is re-read from the database.
        LoadedPayment loaded = tx.execute(s -> {
            Payment found = paymentRepository.findByRazorpayOrderId(request.getRazorpayOrderId())
                    .orElseThrow(() -> new ResourceNotFoundException(
                            "No payment found for the supplied order reference"));
            assertGuestOwnsBooking(found.getBooking(), guestId);
            return new LoadedPayment(found.getId(), found.getStatus());
        });
        Payment payment = paymentRepository.findById(loaded.id()).orElseThrow();

        // Idempotent by construction: a second call, or a webhook that already
        // confirmed this payment, finds status PAID and changes nothing.
        if (payment.getStatus() == PaymentStatus.PAID) {
            PaymentResponse response = toResponse(payment, null);
            completeVerify(idempotencyKey, guestId, response);
            return response;
        }
        if (payment.getStatus() == PaymentStatus.REFUNDED) {
            throw new BusinessRuleException("This payment has already been refunded");
        }
        if (!payment.getRazorpayOrderId().equals(request.getRazorpayOrderId())) {
            throw new BusinessRuleException("Payment reference mismatch");
        }

        // The signature is the ONLY thing that authorises success. The client's
        // "success" flag, amount and booking id are never consulted.
        boolean signatureValid = gateway.verifyCheckoutSignature(
                request.getRazorpayOrderId(), request.getRazorpayPaymentId(),
                request.getRazorpaySignature());
        if (!signatureValid) {
            // Deliberately NOT marking the payment FAILED here. A bad signature
            // is either an attack or a tampered request; either way the guest
            // must still be able to complete a legitimate payment. The old code
            // poisoned the row, which combined with the duplicate-insert bug
            // to make the booking permanently unpayable.
            log.warn("Payment signature rejected [paymentId={}, orderId={}]",
                    payment.getId(), request.getRazorpayOrderId());
            idempotency.release(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT, idempotencyKey);
            throw new BusinessRuleException("Payment could not be verified");
        }

        Payment paid = tx.execute(s -> applyVerifiedPayment(payment.getId(),
                request.getRazorpayPaymentId(), request.getRazorpaySignature()));

        PaymentResponse response = toResponse(paid, null);
        completeVerify(idempotencyKey, guestId, response);
        log.info("Payment verified [paymentId={}, bookingId={}, providerPaymentId={}]",
                paid.getId(), paid.getBooking().getId(), paid.getRazorpayPaymentId());
        return response;
    }

    /** The identity and status of a payment, read inside a transaction. */
    private record LoadedPayment(UUID id, PaymentStatus status) {}

    /**
     * Applies the PAID transition inside its own transaction.
     *
     * <p>The re-read matters: the row may have been changed by a webhook that
     * landed first, and {@code markPaid} refuses to downgrade a terminal state.
     * The optimistic lock turns a genuine race into a clean retry rather than
     * a lost update.
     */
    private Payment applyVerifiedPayment(UUID paymentId, String providerPaymentId, String signature) {
        Payment managed = paymentRepository.findById(paymentId).orElseThrow();
        if (managed.markPaid(providerPaymentId, signature)) {
            paymentRepository.saveAndFlush(managed);
        }
        return managed;
    }

    // =======================================================================
    // Webhook
    // =======================================================================

    /**
     * Applies one provider callback.
     *
     * <h2>Ordering</h2>
     * Events are NOT applied as "set the status to whatever this event says".
     * {@code Payment.markPaid}/{@code markFailed} encode the legal
     * transitions, so a {@code payment.failed} arriving after a
     * {@code payment.captured} is absorbed, and a replayed
     * {@code payment.captured} can never flip a REFUNDED payment back to PAID.
     */
    @Override
    public WebhookProcessingResult handleWebhook(String rawBody, String signature) {
        // 1. Authenticate BEFORE parsing. The signature covers the raw bytes,
        //    so the body must never be re-serialised before this call.
        if (!gateway.verifyWebhookSignature(rawBody, signature)) {
            log.warn("Rejected webhook with an invalid signature");
            return WebhookProcessingResult.rejected("invalid signature");
        }

        JSONObject event;
        String eventType;
        try {
            event = new JSONObject(rawBody);
            eventType = event.optString("event", "");
        } catch (Exception e) {
            // Verified but unparseable: will not become parseable on retry.
            log.warn("Webhook signature valid but payload could not be parsed");
            return WebhookProcessingResult.rejected("malformed payload");
        }

        // 2. De-duplicate on a stable key. Razorpay re-sends the identical
        //    body when it retries, so hashing it is reliable event identity.
        String eventId = eventIdFor(event, eventType, rawBody);
        String payloadHash = sha256(rawBody);

        if (providerEventRepository.existsByProviderAndEventId(
                PaymentProviderEvent.PROVIDER_RAZORPAY, eventId)) {
            log.info("Ignoring duplicate webhook delivery [eventId={}, type={}]", eventId, eventType);
            return WebhookProcessingResult.duplicate(eventId, eventType);
        }

        // 3. Record receipt BEFORE applying. If the process dies mid-apply the
        //    record survives and the retry is recognised instead of reapplied.
        try {
            PaymentProviderEvent receipt = PaymentProviderEvent.builder()
                    .provider(PaymentProviderEvent.PROVIDER_RAZORPAY)
                    .eventId(eventId)
                    .eventType(eventType)
                    .payloadHash(payloadHash)
                    .status(PaymentProviderEvent.ProviderEventStatus.RECEIVED)
                    .build();
            // The builder bypasses field initialisers, so the NOT NULL receipt
            // time is stamped explicitly rather than left to a default.
            receipt.stampReceivedAt();
            providerEventRepository.saveAndFlush(receipt);
        } catch (DataIntegrityViolationException e) {
            // Concurrent duplicate lost the insert race.
            log.info("Ignoring concurrent duplicate webhook [eventId={}]", eventId);
            return WebhookProcessingResult.duplicate(eventId, eventType);
        }

        try {
            WebhookProcessingResult result = applyWebhookEvent(event, eventType, eventId);
            recordEventOutcome(eventId, result);
            return result;
        } catch (Exception e) {
            log.error("Webhook processing failed [eventId={}, type={}]", eventId, eventType, e);
            providerEventRepository.findByProviderAndEventId(
                            PaymentProviderEvent.PROVIDER_RAZORPAY, eventId)
                    .ifPresent(record -> record.markFailed(e.getClass().getSimpleName()));
            // FAILED so the controller can return a retryable status.
            return WebhookProcessingResult.failed(eventId, eventType, "processing error");
        }
    }

    /**
     * Persists the outcome of a processed event.
     *
     * <p>Runs in its own transaction: the record was written by a completed
     * transaction, so without one the status change would be discarded and the
     * ledger would show every event as RECEIVED.
     */
    private void recordEventOutcome(String eventId, WebhookProcessingResult result) {
        tx.executeWithoutResult(s -> providerEventRepository
                .findByProviderAndEventId(PaymentProviderEvent.PROVIDER_RAZORPAY, eventId)
                .ifPresent(record -> {
                    switch (result.outcome()) {
                        case PROCESSED, DUPLICATE -> record.markProcessed();
                        case IGNORED -> record.markIgnored(result.detail());
                        default -> record.markFailed(result.detail());
                    }
                    providerEventRepository.saveAndFlush(record);
                }));
    }

    private WebhookProcessingResult applyWebhookEvent(JSONObject event, String eventType, String eventId) {
        return switch (eventType) {
            case "payment.captured" -> applyCaptured(event, eventType, eventId);
            case "payment.failed" -> applyFailed(event, eventType, eventId);
            case "refund.processed", "refund.failed" -> applyRefundEvent(event, eventType, eventId);
            // Verified and understood, but not acted on. Acknowledged so the
            // provider does not retry forever against a no-op.
            default -> WebhookProcessingResult.ignored(eventId, eventType, "unsupported event type");
        };
    }

    private WebhookProcessingResult applyCaptured(JSONObject event, String eventType, String eventId) {
        String orderId = stringAt(event, "payload", "payment", "entity", "order_id");
        String providerPaymentId = stringAt(event, "payload", "payment", "entity", "id");
        if (orderId == null) {
            return WebhookProcessingResult.failed(eventId, eventType, "missing order id");
        }

        Payment payment = paymentRepository.findByRazorpayOrderId(orderId).orElse(null);
        if (payment == null) {
            // The browser callback has not committed yet, or the order predates
            // this server's state. Recorded for operator reconciliation.
            log.warn("Webhook for an unknown provider order [orderId={}]", orderId);
            return WebhookProcessingResult.ignored(eventId, eventType, "unknown order");
        }

        String result = tx.execute(s -> {
            Payment managed = paymentRepository.findById(payment.getId()).orElseThrow();
            // markPaid returns false when already PAID or REFUNDED, which is
            // what makes a duplicate or out-of-order event a no-op.
            if (managed.markPaid(providerPaymentId, null)) {
                paymentRepository.saveAndFlush(managed);
                return "applied";
            }
            return "already-" + managed.getStatus();
        });

        log.info("Webhook applied [paymentId={}, bookingId={}, providerPaymentId={}, result={}]",
                payment.getId(), payment.getBooking().getId(), providerPaymentId, result);
        return WebhookProcessingResult.processed(eventId, eventType, result);
    }

    private WebhookProcessingResult applyFailed(JSONObject event, String eventType, String eventId) {
        String orderId = stringAt(event, "payload", "payment", "entity", "order_id");
        String reason = stringAt(event, "payload", "payment", "entity", "error_description");
        if (orderId == null) {
            return WebhookProcessingResult.failed(eventId, eventType, "missing order id");
        }
        Payment payment = paymentRepository.findByRazorpayOrderId(orderId).orElse(null);
        if (payment == null) {
            return WebhookProcessingResult.ignored(eventId, eventType, "unknown order");
        }
        String result = tx.execute(s -> {
            Payment managed = paymentRepository.findById(payment.getId()).orElseThrow();
            // Returns false if the payment already succeeded: a late failure
            // event must not downgrade a captured payment.
            if (managed.markFailed(reason == null ? "payment.failed" : reason)) {
                paymentRepository.saveAndFlush(managed);
                return "applied";
            }
            return "ignored-" + managed.getStatus();
        });
        log.info("Webhook failure handled [paymentId={}, result={}]", payment.getId(), result);
        return WebhookProcessingResult.processed(eventId, eventType, result);
    }

    private WebhookProcessingResult applyRefundEvent(JSONObject event, String eventType, String eventId) {
        String refundId = stringAt(event, "payload", "refund", "entity", "id");
        if (refundId == null) {
            return WebhookProcessingResult.failed(eventId, eventType, "missing refund id");
        }
        Refund refund = refundRepository.findByRazorpayRefundId(refundId).orElse(null);
        if (refund == null) {
            return WebhookProcessingResult.ignored(eventId, eventType, "unknown refund");
        }
        String result = tx.execute(s -> {
            Refund managed = refundRepository.findById(refund.getId()).orElseThrow();
            if (managed.getStatus() == RefundStatus.PROCESSED) {
                return "already-processed";
            }
            if ("refund.processed".equals(eventType)) {
                managed.markProcessed(refundId);
            } else {
                managed.markFailed();
            }
            refundRepository.saveAndFlush(managed);
            return "applied";
        });
        log.info("Refund webhook handled [refundId={}, result={}]", refundId, result);
        return WebhookProcessingResult.processed(eventId, eventType, result);
    }

    // =======================================================================
    // Refund
    // =======================================================================

    /**
     * Issues a refund.
     *
     * <p>{@code amount} may be null, meaning "everything not already refunded".
     * It is never trusted: it is validated against the server's own remaining
     * refundable balance, so an admin cannot refund more than was collected
     * even by asking for it.
     */
    @Override
    public RefundResponse initiateRefund(UUID bookingId, Long requestedAmount, String reason,
                                         UUID adminId, String idempotencyKey) {
        String requestHash = idempotency.hashRequest(
                "REFUND|" + bookingId + "|" + requestedAmount + "|" + (reason == null ? "" : reason));

        Optional<RefundResponse> replay = idempotency
                .findCompleted(adminId, PaymentIdempotencyService.OP_REFUND, idempotencyKey)
                .map(result -> {
                    requireSameRequest(result, requestHash);
                    return idempotency.deserialise(result.responseBody(), RefundResponse.class);
                });
        if (replay.isPresent()) {
            return replay.get();
        }
        if (!idempotency.claim(adminId, PaymentIdempotencyService.OP_REFUND,
                idempotencyKey, requestHash)) {
            throw new BusinessRuleException(
                    "A request with this Idempotency-Key is already being processed");
        }

        RefundPlan plan = tx.execute(s -> planRefund(bookingId, requestedAmount));

        // Provider call, no transaction open.
        final String refundId;
        try {
            refundId = gateway.createRefund(
                    plan.providerPaymentId(), plan.amount(), bookingId.toString());
        } catch (PaymentProviderException e) {
            idempotency.release(adminId, PaymentIdempotencyService.OP_REFUND, idempotencyKey);
            log.warn("Provider rejected refund [bookingId={}]", bookingId);
            throw new BusinessRuleException(
                    "The payment provider could not process this refund. Please try again.");
        }

        Refund refund = tx.execute(s -> recordRefund(plan, refundId, reason));

        RefundResponse response = toRefundResponse(refund);
        idempotency.complete(adminId, PaymentIdempotencyService.OP_REFUND,
                idempotencyKey, idempotency.serialise(response));
        log.info("Refund issued [refundId={}, paymentId={}, bookingId={}, amount={}, adminId={}]",
                refundId, plan.paymentId(), bookingId, plan.amount(), adminId);
        return response;
    }

    /** The refund the server has decided is legitimate. */
    private record RefundPlan(
            Payment payment,
            String providerPaymentId,
            long amount,
            long alreadyRefunded,
            UUID paymentId) {}

    /**
     * Computes the refundable balance from server-side data only.
     *
     * <p>The requested amount is checked against what was actually collected
     * minus what has already been returned. The previous implementation
     * accepted the {@code amount} query parameter verbatim, so the admin
     * endpoint could refund an arbitrary figure ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â more than had been paid.
     */
    private RefundPlan planRefund(UUID bookingId, Long requestedAmount) {
        Payment payment = paymentRepository.findByBookingId(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Payment not found for booking: " + bookingId));

        if (payment.getStatus() != PaymentStatus.PAID) {
            throw new BusinessRuleException(
                    "Only a paid booking can be refunded. Current payment status: "
                            + payment.getStatus());
        }
        if (payment.getRazorpayPaymentId() == null) {
            throw new BusinessRuleException("This payment has no provider reference to refund");
        }

        long alreadyRefunded = refundRepository.findByBookingId(bookingId).stream()
                .filter(r -> r.getStatus() != RefundStatus.FAILED)
                .mapToLong(Refund::getAmount)
                .sum();

        long remaining = payment.getAmount() - alreadyRefunded;
        if (remaining <= 0) {
            throw new BusinessRuleException("This booking has already been fully refunded");
        }

        long amount = requestedAmount == null ? remaining : requestedAmount;
        if (amount <= 0) {
            throw new BusinessRuleException("Refund amount must be greater than zero");
        }
        if (amount > remaining) {
            // Refusing beats silently clamping: a caller asking for more than
            // is owed should be told, not quietly given a different number.
            throw new BusinessRuleException(
                    "Refund amount exceeds the remaining refundable balance of " + remaining);
        }

        return new RefundPlan(payment, payment.getRazorpayPaymentId(), amount,
                alreadyRefunded, payment.getId());
    }

    private Refund recordRefund(RefundPlan plan, String refundId, String reason) {
        Payment payment = paymentRepository.findById(plan.paymentId()).orElseThrow();

        long totalAfter = plan.alreadyRefunded() + plan.amount();
        // Only a refund that returns the whole payment flips it to REFUNDED.
        // A partial one leaves it PAID so the remaining balance stays visible.
        if (totalAfter >= payment.getAmount()) {
            payment.markRefunded();
        }

        Refund refund = refundRepository.saveAndFlush(Refund.builder()
                .payment(payment)
                .booking(payment.getBooking())
                .razorpayRefundId(refundId)
                .amount(plan.amount())
                .reason(reason)
                .status(RefundStatus.INITIATED)
                .build());

        paymentRepository.saveAndFlush(payment);
        return refund;
    }

    // =======================================================================
    // Read
    // =======================================================================

    @Override
    @Transactional(readOnly = true)
    public Optional<PaymentResponse> getPaymentByBooking(UUID bookingId, UUID actorId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Booking not found with id: " + bookingId));

        // Ownership is what prevents an IDOR: knowing a booking id must not be
        // enough to read its payment details.
        if (!booking.getGuest().getId().equals(actorId)
                && !booking.getHost().getId().equals(actorId)) {
            throw new AccessDeniedException("You do not have access to this booking's payment");
        }

        return paymentRepository.findByBookingId(bookingId).map(p -> toResponse(p, null));
    }

    // =======================================================================
    // Helpers
    // =======================================================================

    private void assertGuestOwnsBooking(Booking booking, UUID guestId) {
        if (!booking.getGuest().getId().equals(guestId)) {
            throw new AccessDeniedException("You can only pay for your own bookings");
        }
    }

    /** Rejects a key replay that carries a different body. */
    private void requireSameRequest(PaymentIdempotencyService.IdempotentResult result,
                                    String requestHash) {
        if (!result.requestHash().equals(requestHash)) {
            throw new BusinessRuleException(
                    "This Idempotency-Key was already used for a different request");
        }
    }

    private Optional<PaymentResponse> replayOrder(UUID guestId, String key, String requestHash) {
        return idempotency
                .findCompleted(guestId, PaymentIdempotencyService.OP_CREATE_ORDER, key)
                .map(result -> {
                    requireSameRequest(result, requestHash);
                    return idempotency.deserialise(result.responseBody(), PaymentResponse.class);
                });
    }

    private void completeOrder(String key, UUID guestId, PaymentResponse response) {
        idempotency.complete(guestId, PaymentIdempotencyService.OP_CREATE_ORDER,
                key, idempotency.serialise(response));
    }

    private void completeVerify(String key, UUID guestId, PaymentResponse response) {
        idempotency.complete(guestId, PaymentIdempotencyService.OP_VERIFY_PAYMENT,
                key, idempotency.serialise(response));
    }

    /**
     * A concurrent request holds this key. Its local intent already exists, so
     * returning that is correct ÃƒÆ’Ã‚Â¢ÃƒÂ¢Ã¢â‚¬Å¡Ã‚Â¬ÃƒÂ¢Ã¢â€šÂ¬Ã‚Â re-running the operation is exactly the
     * double-charge the key exists to prevent.
     */
    private PaymentResponse inFlightOrder(CreatePaymentOrderRequest request, UUID guestId, String key) {
        if (request == null || request.getBookingId() == null) {
            throw new BusinessRuleException(
                    "A request with this Idempotency-Key is already being processed");
        }
        // Read inside a transaction so the LAZY guest association is initialised
        // for the ownership check below.
        return tx.execute(s -> {
            Payment intent = paymentRepository.findByBookingId(request.getBookingId())
                    .orElseThrow(() -> new BusinessRuleException(
                            "A payment for this booking is already being created"));
            assertGuestOwnsBooking(intent.getBooking(), guestId);
            return toResponse(intent, demoCheckoutFor(intent));
        });
    }

    /**
     * The identifiers the demo browser must echo back.
     *
     * <p>Null outside demo mode, where Razorpay's own checkout supplies them.
     * Handing these over is what lets the server run the <em>real</em>
     * signature verification path locally instead of trusting the client.
     */
    private PaymentResponse.DemoCheckout demoCheckoutFor(Payment payment) {
        if (!demoMode || payment.getRazorpayOrderId() == null) {
            return null;
        }
        String paymentId = DemoPaymentGateway.PAYMENT_PREFIX + payment.getId();
        String signature = gateway instanceof DemoPaymentGateway demo
                ? demo.hmac(payment.getRazorpayOrderId() + "|" + paymentId)
                : null;
        return PaymentResponse.DemoCheckout.builder()
                .paymentId(paymentId)
                .signature(signature)
                .build();
    }

    private PaymentResponse toResponse(Payment payment, PaymentResponse.DemoCheckout checkout) {
        return PaymentResponse.builder()
                .id(payment.getId())
                .bookingId(payment.getBooking().getId())
                .razorpayOrderId(payment.getRazorpayOrderId())
                .razorpayPaymentId(payment.getRazorpayPaymentId())
                .amount(payment.getAmount())
                .currency(payment.getCurrency())
                .status(payment.getStatus())
                .createdAt(payment.getCreatedAt())
                .demoCheckout(checkout)
                .build();
    }

    private RefundResponse toRefundResponse(Refund refund) {
        return RefundResponse.builder()
                .id(refund.getId())
                .bookingId(refund.getBooking().getId())
                .paymentId(refund.getPayment().getId())
                .razorpayRefundId(refund.getRazorpayRefundId())
                .amount(refund.getAmount())
                .reason(refund.getReason())
                .status(refund.getStatus())
                .createdAt(refund.getCreatedAt())
                .build();
    }

    /**
     * A stable identity for one provider delivery.
     *
     * <p>Razorpay's own event id when present; otherwise a digest of the raw
     * body, which Razorpay re-sends byte-for-byte on every retry. Only the
     * digest is stored, never the payload.
     */
    private String eventIdFor(JSONObject event, String eventType, String rawBody) {
        String explicit = event.optString("event_id", null);
        if (explicit == null || explicit.isBlank()) {
            explicit = event.optString("id", null);
        }
        if (explicit != null && !explicit.isBlank()) {
            return eventType + ":" + explicit;
        }
        return eventType + ":" + sha256(rawBody);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to hash webhook payload", e);
        }
    }

    /** Safe nested string lookup; returns null instead of throwing. */
    private static String stringAt(JSONObject root, String... path) {
        JSONObject current = root;
        for (int i = 0; i < path.length - 1; i++) {
            current = current.optJSONObject(path[i]);
            if (current == null) {
                return null;
            }
        }
        String value = current.optString(path[path.length - 1], null);
        return value == null || value.isBlank() ? null : value;
    }
}

