package com.staynest.api.security;

import com.staynest.api.repository.RefreshTokenRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Kills an entire refresh-token family when token reuse is detected.
 *
 * <h2>Why this needs its own transaction</h2>
 * Detected reuse is reported to the caller as an {@code AuthenticationException},
 * which is a {@link RuntimeException} and therefore rolls the calling
 * transaction back. If the family revocation were done inline it would be
 * rolled back too, leaving the replayed token's whole family usable — the
 * exact situation reuse detection exists to prevent.
 *
 * <p>{@code REQUIRES_NEW} commits the revocation on its own, so it survives the
 * rollback of the request that triggered it.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class RefreshTokenReuseDetector {

    private final RefreshTokenRepository refreshTokenRepository;

    /**
     * Revokes every session in the given rotation family.
     *
     * @param familyId the family to revoke; null is a no-op
     * @return the number of sessions revoked
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int revokeFamilyForReuse(UUID familyId) {
        if (familyId == null) {
            return 0;
        }
        List<com.staynest.api.entity.RefreshToken> family =
                refreshTokenRepository.findByFamilyId(familyId);
        family.stream()
                .filter(session -> !session.isRevoked())
                .forEach(com.staynest.api.entity.RefreshToken::revoke);
        refreshTokenRepository.saveAll(family);
        refreshTokenRepository.flush();
        return family.size();
    }
}
