package com.staynest.api.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "refresh_tokens")
@Getter
@SuperBuilder
@NoArgsConstructor
@AllArgsConstructor
public class RefreshToken extends BaseEntity {

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(name = "token", unique = true, length = 500)
    private String token;

    /**
     * Keyed HMAC-SHA-256 of the refresh token — the value actually used for
     * lookup. The raw {@code token} column is retained for the V015 backfill
     * and is no longer written to for newly issued sessions.
     */
    @Column(name = "token_hash", length = 64)
    private String tokenHash;

    /**
     * Rotation family. Every token produced by a single login shares one
     * family id, so presenting an already-rotated token can revoke the whole
     * family (token-reuse detection).
     */
    @Column(name = "family_id")
    private UUID familyId;

    /** Successor token id in the rotation chain; enables an audit trail. */
    @Column(name = "replaced_by")
    private UUID replacedBy;

    @Column(name = "expiry", nullable = false)
    private Instant expiry;

    @Column(name = "revoked", nullable = false)
    private boolean revoked;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    public void revoke() {
        this.revoked = true;
        this.revokedAt = Instant.now();
    }

    /** Records that this session was rotated into {@code successorId}. */
    public void markReplacedBy(UUID successorId) {
        this.replacedBy = successorId;
    }

    public boolean isExpired() {
        return expiry.isBefore(Instant.now());
    }
}
