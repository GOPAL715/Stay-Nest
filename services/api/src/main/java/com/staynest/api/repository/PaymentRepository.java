package com.staynest.api.repository;

import com.staynest.api.entity.Payment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByBookingId(UUID bookingId);
    Optional<Payment> findByRazorpayOrderId(String razorpayOrderId);

    /** Reconciliation lookup for a captured provider payment. */
    Optional<Payment> findByRazorpayPaymentId(String razorpayPaymentId);

    /**
     * Locks the payment row for a booking.
     *
     * <p>Used by the concurrency tests to make two writers collide
     * deterministically. The production paths rely on the optimistic
     * {@code @Version} plus the unique indexes rather than a pessimistic lock,
     * because holding one across a provider call would be exactly the
     * transaction-across-network-I/O problem Phase 4 removes.
     */
    @Query(value = "SELECT * FROM payments WHERE booking_id = :bookingId FOR UPDATE",
            nativeQuery = true)
    Optional<Payment> findByBookingIdForUpdate(@Param("bookingId") UUID bookingId);

    List<Payment> findByStatus(com.staynest.api.enums.PaymentStatus status);
}

