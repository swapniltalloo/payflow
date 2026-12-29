package com.payments.demo.refund.domain;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence gateway for {@link Refund} aggregates, scoped by {@code merchantId} for tenant isolation.
 */
public interface RefundRepository extends JpaRepository<Refund, UUID> {

    Optional<Refund> findByIdAndMerchantId(UUID id, UUID merchantId);

    Optional<Refund> findByMerchantIdAndIdempotencyKey(UUID merchantId, String idempotencyKey);

    Page<Refund> findAllByPaymentIdAndMerchantId(UUID paymentId, UUID merchantId, Pageable pageable);

    boolean existsByPaymentIdAndStatusAndIdNot(UUID paymentId, RefundStatus status, UUID excludedRefundId);

    /**
     * Refunds in the given status and creation window, least recently attempted first.
     */
    @Query("""
            SELECT r FROM Refund r
            WHERE r.status = :status AND r.createdAt >= :notBefore AND r.createdAt <= :notAfter
            ORDER BY r.lastAttemptAt ASC NULLS FIRST, r.createdAt ASC
            """)
    List<Refund> findRecoverable(
            @Param("status") RefundStatus status,
            @Param("notBefore") Instant notBefore,
            @Param("notAfter") Instant notAfter,
            Limit limit
    );

    @Modifying
    @Query("UPDATE Refund r SET r.lastAttemptAt = :attemptedAt WHERE r.id = :id")
    void recordAttempt(@Param("id") UUID id, @Param("attemptedAt") Instant attemptedAt);

    List<Refund> findAllByPaymentId(UUID paymentId);

    long countByStatus(RefundStatus status);
}
