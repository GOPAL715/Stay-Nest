package com.staynest.api.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.Instant;

/**
 * One inbound provider callback, recorded so it is applied at most once.
 *
 * <p>Razorpay retries a webhook whenever it does not receive a 2xx, and it can
 * also deliver the same event more than once on its own. Applying the same
 * {@code payment.captured} twice is harmless <em>only</em> because the payment
 * state machine is idempotent — this table is the second, independent line of
 * defence, and it also records events that were ignored, so an operator can see
 * what the provider actually sent.
 *
 * <p>The raw payload is deliberately NOT stored. It can carry customer
 * identifiers and instrument details that have no business in the database;
 * a SHA-256 digest is enough to recognise a repeat delivery.
 */
@Entity
@Table(name = "payment_provider_events")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentProviderEvent extends BaseEntity {

    public static final String PROVIDER_RAZORPAY = "RAZORPAY";

    @Column(name = "provider", nullable = false, length = 50)
    private String provider;

    /**
     * Stable de-duplication key. Either the provider's own event id or a
     * SHA-256 of the raw body, which the provider re-sends byte-for-byte.
     */
    @Column(name = "event_id", nullable = false, length = 128)
    private String eventId;

    @Column(name = "event_type", length = 100)
    private String eventType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private ProviderEventStatus status = ProviderEventStatus.RECEIVED;

    @Column(name = "payload_hash", length = 64)
    private String payloadHash;

    @Column(name = "error_message", length = 500)
    private String errorMessage;

    @Column(name = "received_at", nullable = false)
    private Instant receivedAt;

    @Column(name = "processed_at")
    private Instant processedAt;

    /** Stamps the receipt time; called explicitly because the builder bypasses defaults. */
    public void stampReceivedAt() {
        if (this.receivedAt == null) {
            this.receivedAt = Instant.now();
        }
    }

    public void markProcessed() {
        this.status = ProviderEventStatus.PROCESSED;
        this.processedAt = Instant.now();
    }

    /** Records a deliberate no-op, e.g. an event type this version ignores. */
    public void markIgnored(String reason) {
        this.status = ProviderEventStatus.IGNORED;
        this.errorMessage = truncate(reason);
        this.processedAt = Instant.now();
    }

    public void markFailed(String reason) {
        this.status = ProviderEventStatus.FAILED;
        this.errorMessage = truncate(reason);
        this.processedAt = Instant.now();
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 500 ? value : value.substring(0, 500);
    }

    public enum ProviderEventStatus {
        RECEIVED,
        PROCESSED,
        IGNORED,
        FAILED
    }
}
