package com.staynest.api.repository;

import com.staynest.api.entity.PaymentIdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentIdempotencyKeyRepository extends JpaRepository<PaymentIdempotencyKey, UUID> {

    Optional<PaymentIdempotencyKey> findByUserIdAndOperationAndIdempotencyKey(
            UUID userId, String operation, String idempotencyKey);

    /** How many keys this user has claimed. Used to assert ledger behaviour. */
    long countByUserId(UUID userId);
}
