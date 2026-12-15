package com.paysim.payments.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository
        extends JpaRepository<Payment, UUID>, JpaSpecificationExecutor<Payment> {

    Optional<Payment> findByIdAndMerchantId(UUID id, UUID merchantId);

    List<Payment> findByMerchantIdOrderByCreatedAtAscIdAsc(UUID merchantId);

    long countByMerchantId(UUID merchantId);

    List<Payment> findByStatusAndCreatedAtBeforeOrderByCreatedAtAscIdAsc(
            PaymentStatus status, java.time.Instant createdAt, Pageable pageable);

    @Query("""
            select p from Payment p
            where p.status = :status and p.createdAt < :cutoff
              and (p.createdAt > :cursorCreatedAt
                   or (p.createdAt = :cursorCreatedAt and p.id > :cursorId))
            order by p.createdAt asc, p.id asc
            """)
    List<Payment> findAfterReconciliationCursor(
            @Param("status") PaymentStatus status,
            @Param("cutoff") java.time.Instant cutoff,
            @Param("cursorCreatedAt") java.time.Instant cursorCreatedAt,
            @Param("cursorId") UUID cursorId,
            Pageable pageable);
}
