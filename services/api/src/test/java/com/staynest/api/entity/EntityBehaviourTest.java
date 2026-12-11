package com.staynest.api.entity;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Small entity behaviours with no other home: AuditLog's @PrePersist
 * timestamp stamping (idempotent — never overwrites an existing value)
 * and PaymentIdempotencyKey's status transitions.
 */
class EntityBehaviourTest {

    @Test
    void auditLogOnCreateStampsOnlyWhenUnset() {
        AuditLog fresh = AuditLog.builder().action("LOGIN").entityType("User").build();
        assertThat(fresh.getCreatedAt()).isNull();

        fresh.onCreate();

        assertThat(fresh.getCreatedAt()).isNotNull();
        Instant stamped = fresh.getCreatedAt();
        fresh.onCreate();
        assertThat(fresh.getCreatedAt()).isEqualTo(stamped);
    }

    @Test
    void paymentTransitionsGuardTerminalStates() {
        Payment payment = Payment.builder()
                .status(com.staynest.api.enums.PaymentStatus.PAID)
                .razorpayOrderId("order_1").build();

        // A fresh order attempt cannot restart from a terminal PAID state.
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> payment.restartForNewOrder("order_2"));

        payment.markRefunded();
        // A late capture must not resurrect a refunded payment.
        assertThat(payment.markPaid("pay_late", "sig")).isFalse();
        assertThat(payment.getStatus()).isEqualTo(com.staynest.api.enums.PaymentStatus.REFUNDED);
    }

    @Test
    void markRefundedOnlyFromPaid() {
        Payment created = Payment.builder()
                .status(com.staynest.api.enums.PaymentStatus.CREATED).build();

        assertThat(created.markRefunded()).isFalse();
        assertThat(created.getStatus()).isEqualTo(com.staynest.api.enums.PaymentStatus.CREATED);
    }

    @Test
    void markPaidOnAlreadyPaidIsNoOp() {
        Payment payment = Payment.builder()
                .status(com.staynest.api.enums.PaymentStatus.PAID)
                .razorpayPaymentId("pay_original")
                .build();

        assertThat(payment.markPaid("pay_duplicate", "sig")).isFalse();
        assertThat(payment.getRazorpayPaymentId()).isEqualTo("pay_original");
    }

    @Test
    void updateDetailsAppliesAddressLine2AndSkipsNulls() {
        Property property = Property.builder()
                .title("Old").addressLine2("Flat 4B").city("Goa").build();

        property.updateDetails(null, null, null, null, "Suite 9", null, null, null, null,
                null, null, 0, 0, null, 0, 0L, -1L, null, null);

        assertThat(property.getAddressLine2()).isEqualTo("Suite 9");
        assertThat(property.getTitle()).isEqualTo("Old");
        assertThat(property.getCity()).isEqualTo("Goa");
    }

    @Test
    void providerEventTruncatesLongReasons() {
        PaymentProviderEvent event = PaymentProviderEvent.builder()
                .provider("RAZORPAY").eventId("evt").build();

        event.markIgnored("short");
        assertThat(event.getErrorMessage()).isEqualTo("short");

        event.markIgnored("x".repeat(600));
        assertThat(event.getErrorMessage()).hasSize(500);
    }

    @Test
    void idempotencyKeyTransitions() {
        PaymentIdempotencyKey key = PaymentIdempotencyKey.builder()
                .operation("CREATE_ORDER").idempotencyKey("k").requestHash("h")
                .status(PaymentIdempotencyKey.IdempotencyStatus.IN_PROGRESS)
                .build();

        assertThat(key.isCompleted()).isFalse();

        key.markCompleted("{\"ok\":true}");
        assertThat(key.isCompleted()).isTrue();
        assertThat(key.getResponseBody()).isEqualTo("{\"ok\":true}");

        key.markFailed("provider timeout");
        assertThat(key.isCompleted()).isFalse();
        assertThat(key.getStatus()).isEqualTo(PaymentIdempotencyKey.IdempotencyStatus.FAILED);
        assertThat(key.getResponseBody()).isEqualTo("provider timeout");
    }
}
