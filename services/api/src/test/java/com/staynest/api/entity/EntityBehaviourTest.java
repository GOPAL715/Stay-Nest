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
