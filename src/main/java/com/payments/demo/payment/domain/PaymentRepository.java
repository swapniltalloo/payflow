package com.payments.demo.payment.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

/**
 * Persistence gateway for {@link Payment} aggregates, scoped by {@code merchantId} for tenant isolation.
 */
public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByIdAndMerchantId(UUID id, UUID merchantId);

    Optional<Payment> findByMerchantIdAndIdempotencyKey(UUID merchantId, String idempotencyKey);

    Page<Payment> findAllByMerchantId(UUID merchantId, Pageable pageable);

    Page<Payment> findAllByMerchantIdAndStatus(UUID merchantId, PaymentStatus status, Pageable pageable);

    Optional<Payment> findByGatewayAndGatewayOrderId(String gateway, String gatewayOrderId);
}
