package com.staynest.api.entity;

import com.staynest.api.enums.PaymentStatus;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.Instant;

@Entity
@Table(name = "payments")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class Payment extends BaseEntity {

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "booking_id", nullable = false, unique = true)
    private Booking booking;

    @Column(name = "razorpay_order_id", length = 100)
    private String razorpayOrderId;

    @Column(name = "razorpay_payment_id", length = 100)
    private String razorpayPaymentId;

    @Column(name = "razorpay_signature", length = 500)
    private String razorpaySignature;

    @Column(name = "amount", nullable = false)
    private long amount;

    @Column(name = "currency", nullable = false, length = 10)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private PaymentStatus status;

    /** Payment provider ("RAZORPAY"). Kept explicit so other providers are additive. */
    @Column(name = "provider", nullable = false, length = 50)
    private String provider = "RAZORPAY";

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "failed_at")
    private Instant failedAt;

    @Column(name = "refunded_at")
    private Instant refundedAt;

    @Column(name = "failure_reason", length = 500)
    private String failureReason;

    /**
     * Optimistic lock. Two writers can legitimately race here — the browser
     * callback and a webhook both confirming the same payment. Without this,
     * the second writer's read-modify-write silently overwrites the first.
     */
    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    // -----------------------------------------------------------------------
    // State transitions
    //
    // These live on the entity so every caller — browser callback, webhook,
    // admin refund — is forced through the same rules. The pre-transition
    // checks are what stop a replayed webhook from downgrading a terminal
    // state; they are the reason the previous
    // `if (status != PAID) markPaid(...)` shape was unsafe.
    // -----------------------------------------------------------------------

    /** Whether this payment may still be attempted or completed. */
    public boolean isTerminal() {
        return status == PaymentStatus.PAID || status == PaymentStatus.REFUNDED;
    }

    /** Whether a new payment attempt may be started for this booking. */
    public boolean isRetryable() {
        return status == PaymentStatus.CREATED || status == PaymentStatus.FAILED;
    }

    /**
     * Re-points this (retryable) payment at a freshly created provider order.
     *
     * <p>The Razorpay order id is cleared first so a stale one can never be
     * matched by a later webhook, and the failure state is reset so the
     * attempt genuinely restarts rather than inheriting a poisoned status.
     */
    public void restartForNewOrder(String newRazorpayOrderId) {
        if (!isRetryable()) {
            throw new IllegalStateException(
                    "Cannot start a new payment attempt from status " + status);
        }
        this.razorpayOrderId = newRazorpayOrderId;
        this.razorpayPaymentId = null;
        this.razorpaySignature = null;
        this.failureReason = null;
        this.failedAt = null;
        this.paidAt = null;
        this.refundedAt = null;
        this.status = PaymentStatus.CREATED;
    }

    /**
     * Transitions to PAID, or returns {@code false} if that is not legal now.
     *
     * <p>Returning false rather than throwing is deliberate: a duplicate
     * webhook or a repeated verify call is a normal occurrence to absorb, not
     * an error to propagate. Anything already PAID (including via an earlier
     * webhook) stays PAID, and a REFUNDED payment is never resurrected —
     * that is the downgrade the old unguarded markPaid permitted.
     */
    public boolean markPaid(String razorpayPaymentId, String razorpaySignature) {
        if (status == PaymentStatus.PAID) {
            return false;
        }
        if (status == PaymentStatus.REFUNDED) {
            // Money was returned. A late capture must not erase that.
            return false;
        }
        this.razorpayPaymentId = razorpayPaymentId;
        this.razorpaySignature = razorpaySignature;
        this.status = PaymentStatus.PAID;
        this.paidAt = Instant.now();
        this.failedAt = null;
        this.failureReason = null;
        return true;
    }

    /**
     * Transitions to FAILED, or returns {@code false} if the payment already
     * reached a state that must not be downgraded.
     *
     * <p>A late {@code payment.failed} must never undo a successful capture,
     * so PAID and REFUNDED both return false.
     */
    public boolean markFailed(String reason) {
        if (status == PaymentStatus.PAID || status == PaymentStatus.REFUNDED) {
            return false;
        }
        this.status = PaymentStatus.FAILED;
        this.failedAt = Instant.now();
        this.failureReason = reason;
        return true;
    }

    /** Transitions to REFUNDED. Only a PAID payment can be refunded. */
    public boolean markRefunded() {
        if (status != PaymentStatus.PAID) {
            return false;
        }
        this.status = PaymentStatus.REFUNDED;
        this.refundedAt = Instant.now();
        return true;
    }
}
