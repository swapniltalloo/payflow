package com.payments.demo.refund.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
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

    List<Refund> findAllByPaymentIdIn(Collection<UUID> paymentIds);
}
