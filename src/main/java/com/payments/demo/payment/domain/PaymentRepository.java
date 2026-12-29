package com.payments.demo.payment.domain;

import com.payments.demo.payment.api.PaymentSummary;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence gateway for {@link Payment} aggregates, scoped by {@code merchantId} for tenant isolation.
 */
public interface PaymentRepository extends JpaRepository<Payment, UUID> {

    Optional<Payment> findByIdAndMerchantId(UUID id, UUID merchantId);

    /**
     * Loads the payment with {@code SELECT ... FOR UPDATE}, so refund changes to it run one at a time.
     * Must be called inside a short transaction that makes no network calls.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.id = :id AND p.merchantId = :merchantId")
    Optional<Payment> findForUpdate(@Param("id") UUID id, @Param("merchantId") UUID merchantId);

    Optional<Payment> findByMerchantIdAndIdempotencyKey(UUID merchantId, String idempotencyKey);

    @Query("""
            SELECT new com.payments.demo.payment.api.PaymentSummary(
                p.currency, p.status, COUNT(p), SUM(p.amount), SUM(p.refundedAmount))
            FROM Payment p
            WHERE p.merchantId = :merchantId
            GROUP BY p.currency, p.status
            ORDER BY p.currency, p.status
            """)
    List<PaymentSummary> summarize(@Param("merchantId") UUID merchantId);

    boolean existsByMerchantId(UUID merchantId);

    Page<Payment> findAllByMerchantId(UUID merchantId, Pageable pageable);

    Page<Payment> findAllByMerchantIdAndStatus(UUID merchantId, PaymentStatus status, Pageable pageable);

    Optional<Payment> findByGatewayAndGatewayOrderId(String gateway, String gatewayOrderId);
}
