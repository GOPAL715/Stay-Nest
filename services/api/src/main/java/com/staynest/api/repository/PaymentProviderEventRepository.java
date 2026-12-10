package com.staynest.api.repository;

import com.staynest.api.entity.PaymentProviderEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentProviderEventRepository extends JpaRepository<PaymentProviderEvent, UUID> {

    /** The de-duplication lookup. A hit means this event was already received. */
    Optional<PaymentProviderEvent> findByProviderAndEventId(String provider, String eventId);

    boolean existsByProviderAndEventId(String provider, String eventId);
}
