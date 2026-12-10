package com.staynest.api.controller;

import com.staynest.api.dto.request.CreatePaymentOrderRequest;
import com.staynest.api.dto.request.VerifyPaymentRequest;
import com.staynest.api.dto.response.PaymentResponse;
import com.staynest.api.dto.response.RefundResponse;
import com.staynest.api.entity.User;
import com.staynest.api.service.PaymentService;
import com.staynest.api.util.ApiResponse;
import com.staynest.api.webhook.WebhookProcessingResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Optional;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
@Tag(name = "Payments", description = "Payment integration — demo mode by default (no Razorpay keys required)")
@SecurityRequirement(name = "bearerAuth")
public class PaymentController {

    private final PaymentService paymentService;

    // -----------------------------------------------------------------------
    // 1. Create Razorpay order
    //
    // The amount is NOT accepted from the client — only a booking id. The
    // server looks up the trusted total, so a tampered request cannot change
    // what is charged.
    // -----------------------------------------------------------------------

    @PostMapping("/orders")
    @PreAuthorize("hasAnyRole('GUEST', 'HOST')")
    @Operation(summary = "Create a Razorpay payment order for a booking "
            + "(amount is calculated server-side from the booking)")
    public ResponseEntity<ApiResponse<PaymentResponse>> createOrder(
            @Valid @RequestBody CreatePaymentOrderRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal User currentUser,
            HttpServletRequest httpRequest) {
        PaymentResponse response = paymentService.createOrder(request, currentUser.getId(), idempotencyKey);
        // 200, not 201: an idempotent replay returns the ORIGINAL order, and
        // reporting "created" for a resource that already existed would be wrong.
        return ResponseEntity.ok()
                .body(ApiResponse.success(response, "Payment order ready", httpRequest.getRequestURI()));
    }

    // -----------------------------------------------------------------------
    // 2. Verify payment signature after Razorpay checkout
    // -----------------------------------------------------------------------

    @PostMapping("/verify")
    @PreAuthorize("hasAnyRole('GUEST', 'HOST')")
    @Operation(summary = "Verify the Razorpay payment signature and mark the payment paid. "
            + "Safe to call more than once.")
    public ResponseEntity<ApiResponse<PaymentResponse>> verifyPayment(
            @Valid @RequestBody VerifyPaymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal User currentUser,
            HttpServletRequest httpRequest) {
        PaymentResponse response = paymentService.verifyPayment(request, currentUser.getId(), idempotencyKey);
        return ResponseEntity.ok()
                .body(ApiResponse.success(response, "Payment verified", httpRequest.getRequestURI()));
    }

    // -----------------------------------------------------------------------
    // 3. Razorpay webhook — PUBLIC, server-to-server
    //
    // Authenticated by the provider's HMAC signature over the raw body, NOT by
    // a session and NOT by CSRF: a browser could never produce this request.
    // CSRF protection remains scoped to /auth/refresh and /auth/logout exactly
    // as in Phase 3.1 — nothing is disabled globally here.
    //
    // Status codes follow the provider's contract rather than blanket 200:
    //   200 — applied, or deliberately ignored (retrying will not help)
    //   400 — signature invalid or body unparseable (never retry)
    //   500 — we could not process it (retrying may help)
    // -----------------------------------------------------------------------

    @PostMapping("/webhook")
    @Operation(summary = "Razorpay webhook endpoint (public; authenticated by provider signature)")
    public ResponseEntity<Void> handleWebhook(
            @RequestBody(required = false) String rawBody,
            @RequestHeader(value = "X-Razorpay-Signature", required = false) String signature) {
        if (rawBody == null || signature == null) {
            return ResponseEntity.badRequest().build();
        }
        WebhookProcessingResult result = paymentService.handleWebhook(rawBody, signature);

        return switch (result.outcome()) {
            case PROCESSED, DUPLICATE, IGNORED -> ResponseEntity.ok().build();
            case REJECTED -> ResponseEntity.badRequest().build();
            case FAILED -> ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        };
    }

    // -----------------------------------------------------------------------
    // 4. Initiate refund — SUPER_ADMIN or SUPPORT_AGENT only
    // -----------------------------------------------------------------------

    @PostMapping("/bookings/{bookingId}/refund")
    @PreAuthorize("hasRole('SUPER_ADMIN') or hasRole('SUPPORT_AGENT')")
    @Operation(summary = "Issue a refund for a booking. Omit `amount` to refund the full "
            + "remaining balance. The amount is validated against what was actually paid.")
    public ResponseEntity<ApiResponse<RefundResponse>> initiateRefund(
            @PathVariable UUID bookingId,
            @RequestParam(required = false) Long amount,
            @RequestParam(required = false) String reason,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @AuthenticationPrincipal User currentUser,
            HttpServletRequest httpRequest) {
        RefundResponse response =
                paymentService.initiateRefund(bookingId, amount, reason, currentUser.getId(), idempotencyKey);
        return ResponseEntity.ok()
                .body(ApiResponse.success(response, "Refund initiated", httpRequest.getRequestURI()));
    }

    // -----------------------------------------------------------------------
    // 5. Get payment for a booking
    // -----------------------------------------------------------------------

    @GetMapping("/bookings/{bookingId}")
    @PreAuthorize("isAuthenticated()")
    @Operation(summary = "Get payment details for a booking (returns empty data if unpaid)")
    public ResponseEntity<ApiResponse<PaymentResponse>> getPaymentByBooking(
            @PathVariable UUID bookingId,
            @AuthenticationPrincipal User currentUser,
            HttpServletRequest httpRequest) {
        Optional<PaymentResponse> payment = paymentService.getPaymentByBooking(bookingId, currentUser.getId());
        String message = payment.isPresent() ? "Payment retrieved" : "No payment for this booking yet";
        return ResponseEntity.ok(ApiResponse.success(payment.orElse(null), message, httpRequest.getRequestURI()));
    }
}
