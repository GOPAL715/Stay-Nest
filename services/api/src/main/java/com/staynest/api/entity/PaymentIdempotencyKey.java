package com.staynest.api.entity;

import com.staynest.api.entity.User;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.experimental.SuperBuilder;

import java.time.Instant;

/**
 * A durable Idempotency-Key record.
 *
 * <p>The unique constraint on {@code (user_id, operation, idempotency_key)} is
 * the concurrency guarantee. Two simultaneous requests carrying the same key
 * race to INSERT; exactly one wins, and the loser reads the winner's stored
 * response instead of performing the operation a second time. That is why
 * there is no in-process lock or map anywhere in the payment path — those
 * would neither survive a restart nor work across instances.
 *
 * <p>{@code requestHash} detects the dangerous case of a client reusing a key
 * for a <em>different</em> request, which must be rejected rather than
 * silently answered with the previous result.
 */
@Entity
@Table(name = "payment_idempotency_keys")
@Getter
@Setter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class PaymentIdempotencyKey extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "operation", nullable = false, length = 50)
    private String operation;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    /** SHA-256 of the canonical request, used to detect key reuse. */
    @Column(name = "request_hash", nullable = false, length = 64)
    private String requestHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private IdempotencyStatus status = IdempotencyStatus.IN_PROGRESS;

    /** The original response, replayed verbatim on a duplicate request. */
    @Column(name = "response_body", columnDefinition = "TEXT")
    private String responseBody;

    // created_at / updated_at come from BaseEntity (audited). The ledger does
    // not need its own timestamps: createdAt/updatedAt already track the row.

    public void markCompleted(String responseBody) {
        this.status = IdempotencyStatus.COMPLETED;
        this.responseBody = responseBody;
    }

    public void markFailed(String reason) {
        this.status = IdempotencyStatus.FAILED;
        this.responseBody = reason;
    }

    public boolean isCompleted() {
        return status == IdempotencyStatus.COMPLETED;
    }

    public enum IdempotencyStatus {
        IN_PROGRESS,
        COMPLETED,
        FAILED
    }
}
