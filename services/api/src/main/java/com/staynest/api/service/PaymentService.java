package com.staynest.api.service;

import com.staynest.api.dto.request.CreatePaymentOrderRequest;
import com.staynest.api.dto.request.VerifyPaymentRequest;
import com.staynest.api.dto.response.PaymentResponse;
import com.staynest.api.dto.response.RefundResponse;
import com.staynest.api.webhook.WebhookProcessingResult;

import java.util.Optional;
import java.util.UUID;

public interface PaymentService {

    /**
     * @param idempotencyKey optional client-supplied key; when present the
     *                       result is durably recorded and replayed on replay
     */
    PaymentResponse createOrder(CreatePaymentOrderRequest request, UUID guestId,
                                String idempotencyKey);

    PaymentResponse verifyPayment(VerifyPaymentRequest request, UUID guestId,
                                  String idempotencyKey);

    /**
     * Processes a provider callback.
     *
     * <p>Never throws for a business-level problem: the provider retries on a
     * non-2xx, and it must not retry an event that was merely uninteresting.
     * The outcome is returned so the caller can log it.
     */
    WebhookProcessingResult handleWebhook(String rawBody, String signature);

    RefundResponse initiateRefund(UUID bookingId, Long amount, String reason, UUID adminId,
                                  String idempotencyKey);

    Optional<PaymentResponse> getPaymentByBooking(UUID bookingId, UUID actorId);
}

