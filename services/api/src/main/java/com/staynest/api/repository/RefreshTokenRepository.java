package com.staynest.api.repository;

import com.staynest.api.entity.RefreshToken;
import com.staynest.api.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    /**
     * Preferred lookup path. Never logs or returns the raw token.
     */
    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /**
     * Legacy lookup retained only so sessions issued before V015 (which were
     * backfilled with a SHA-256 hash rather than the runtime HMAC) keep
     * working. New sessions are always found via {@link #findByTokenHash}.
     */
    Optional<RefreshToken> findByToken(String token);

    /** Every session belonging to one rotation family. */
    List<RefreshToken> findByFamilyId(UUID familyId);

    /**
     * Revokes a whole rotation family in one statement. Used when token reuse
     * is detected, so a stolen token cannot keep rotating the family.
     *
     * <p>{@code clearAutomatically = true} is REQUIRED, not cosmetic: without
     * it the first-level cache still holds the previous state and a token
     * revoked moments ago in this same transaction would still look valid on
     * the next lookup — silently defeating reuse detection.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE RefreshToken rt SET rt.revoked = true, rt.revokedAt = CURRENT_TIMESTAMP "
            + "WHERE rt.familyId = :familyId AND rt.revoked = false")
    int revokeFamily(@org.springframework.data.repository.query.Param("familyId") UUID familyId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Transactional
    @Query("UPDATE RefreshToken rt SET rt.revoked = true, rt.revokedAt = CURRENT_TIMESTAMP "
            + "WHERE rt.user = :user AND rt.revoked = false")
    int revokeAllActiveForUser(User user);

    @Modifying
    @Transactional
    @Query("DELETE FROM RefreshToken rt WHERE rt.user = :user")
    void deleteByUser(User user);

    @Modifying
    @Transactional
    @Query("DELETE FROM RefreshToken rt WHERE rt.user = :user AND rt.revoked = false")
    void deleteAllByUserAndRevokedFalse(User user);
}
