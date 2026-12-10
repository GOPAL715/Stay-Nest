package com.staynest.api.repository;

import com.staynest.api.entity.Property;
import com.staynest.api.enums.PropertyStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import jakarta.persistence.QueryHint;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface PropertyRepository extends JpaRepository<Property, UUID>,
        JpaSpecificationExecutor<Property> {

    Page<Property> findByHostIdOrderByCreatedAtDesc(UUID hostId, Pageable pageable);

    Page<Property> findByHostIdAndStatusOrderByCreatedAtDesc(UUID hostId, PropertyStatus status, Pageable pageable);

    boolean existsByIdAndHostId(UUID id, UUID hostId);

    Page<Property> findByStatus(PropertyStatus status, Pageable pageable);

    long countByStatus(PropertyStatus status);

    long countByHostIdAndStatus(UUID hostId, PropertyStatus status);

    /** Distinct cities with bookable listings — the AI concierge's city vocabulary. */
    @Query("select distinct p.city from Property p where p.status = :status and p.city is not null")
    @QueryHints(@QueryHint(name = "org.hibernate.readOnly", value = "true"))
    List<String> findDistinctCitiesByStatus(@Param("status") PropertyStatus status);
}
