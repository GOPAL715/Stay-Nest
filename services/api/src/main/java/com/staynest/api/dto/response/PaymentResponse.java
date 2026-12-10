package com.staynest.api.dto.response;

import com.staynest.api.enums.PaymentStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Builder
@AllArgsConstructor
public class PaymentResponse {
    private UUID id;
    private UUID bookingId;
    private String razorpayOrderId;
    private String razorpayPaymentId;
    private long amount;
    private String currency;
    private PaymentStatus status;
    private Instant createdAt;

    /**
     * Present only in demo mode.
     *
     * <p>There is no real Razorpay checkout to produce a signature, so the
     * server issues the identifiers the browser must echo back. This is NOT a
     * secret: it is the value the client is required to present, exactly as
     * Razorpay's checkout produces one. Handing it over is what allows the
     * server to run the <em>real</em> signature verification path in demo mode
     * instead of trusting whatever the client sends.
     *
     * <p>Always null when {@code app.payments.demo-mode} is false.
     */
    @Builder.Default
    private DemoCheckout demoCheckout;

    /** The payment id + signature the browser echoes back to /verify. */
    @Getter
    @Builder
    @AllArgsConstructor
    public static class DemoCheckout {
        private String paymentId;
        private String signature;
    }
}
