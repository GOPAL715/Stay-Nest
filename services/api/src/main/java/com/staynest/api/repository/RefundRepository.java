package com.staynest.api.repository;

import com.staynest.api.entity.Refund;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RefundRepository extends JpaRepository<Refund, UUID> {
    List<Refund> findByBookingId(UUID bookingId);

    /** Reconciliation lookup when a provider refund webhook arrives. */
    Optional<Refund> findByRazorpayRefundId(String razorpayRefundId);
}
