package com.payments.demo.payment.domain;

import com.payments.demo.common.exception.InvalidPaymentStateException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

/**
 * Persistent payment aggregate stored in the {@code payments} table.
 */
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "merchant_id", nullable = false, updatable = false)
    private UUID merchantId;

    @Column(nullable = false)
    private Long amount;

    @Column(name = "refunded_amount", nullable = false)
    private Long refundedAmount = 0L;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentStatus status;

    // Unique per merchant, enforced by the partial index uq_payments_merchant_idempotency_key (V6).
    @Column
    private String idempotencyKey;

    @Column(length = 50)
    private String gateway;

    @Column(name = "gateway_order_id")
    private String gatewayOrderId;

    @Version
    @Column(nullable = false)
    private Long version;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    protected Payment() {
    }

    public Payment(UUID merchantId, Long amount, String currency) {
        this(merchantId, amount, currency, null);
    }

    public Payment(UUID merchantId, Long amount, String currency, String idempotencyKey) {
        this.merchantId = merchantId;
        this.amount = amount;
        this.refundedAmount = 0L;
        this.currency = currency;
        this.idempotencyKey = idempotencyKey;
        this.status = PaymentStatus.CREATED;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.status == null) {
            this.status = PaymentStatus.CREATED;
        }
        if (this.refundedAmount == null) {
            this.refundedAmount = 0L;
        }
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /**
     * Transitions the payment to {@code target} if allowed by {@link PaymentStatus}.
     */
    public void transitionTo(PaymentStatus target) {
        if (!this.status.canTransitionTo(target)) {
            throw new InvalidPaymentStateException(
                    "Cannot transition payment from " + this.status + " to " + target
            );
        }
        this.status = target;
    }

    /**
     * Records the external gateway and order identifier assigned during payment initiation.
     */
    public void assignGatewayOrder(String gateway, String gatewayOrderId) {
        this.gateway = gateway;
        this.gatewayOrderId = gatewayOrderId;
    }

    public Long remainingRefundableAmount() {
        long currentRefunded = this.refundedAmount == null ? 0L : this.refundedAmount;
        return this.amount - currentRefunded;
    }

    /**
     * Validates refund eligibility and reserves {@code refundAmount} against {@code refundedAmount}.
     */
    public void reserveRefund(Long refundAmount) {
        if (this.status != PaymentStatus.SUCCEEDED && this.status != PaymentStatus.PARTIALLY_REFUNDED) {
            throw new InvalidPaymentStateException(
                    "Cannot refund payment in status " + this.status
            );
        }
        if (refundAmount == null || refundAmount <= 0) {
            throw new InvalidPaymentStateException("Refund amount must be positive");
        }
        long remaining = remainingRefundableAmount();
        if (refundAmount > remaining) {
            throw new InvalidPaymentStateException(
                    "Refund amount " + refundAmount + " exceeds remaining refundable amount " + remaining
            );
        }
        this.refundedAmount = (this.refundedAmount == null ? 0L : this.refundedAmount) + refundAmount;
    }

    /**
     * Releases a previously reserved refund amount when a gateway refund call fails.
     */
    public void releaseRefund(Long refundAmount) {
        long current = this.refundedAmount == null ? 0L : this.refundedAmount;
        this.refundedAmount = Math.max(0L, current - refundAmount);
    }

    /**
     * Transitions the payment to {@code PARTIALLY_REFUNDED} or {@code REFUNDED} based on {@code refundedAmount}.
     */
    public void applyRefundCompletionStatus(boolean hasOtherPendingRefunds) {
        long current = this.refundedAmount == null ? 0L : this.refundedAmount;
        PaymentStatus target = (!hasOtherPendingRefunds && current >= this.amount)
                ? PaymentStatus.REFUNDED
                : PaymentStatus.PARTIALLY_REFUNDED;
        transitionTo(target);
    }

    public UUID getId() {
        return id;
    }

    public UUID getMerchantId() {
        return merchantId;
    }

    public Long getAmount() {
        return amount;
    }

    public Long getRefundedAmount() {
        return refundedAmount;
    }

    public String getCurrency() {
        return currency;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getGateway() {
        return gateway;
    }

    public String getGatewayOrderId() {
        return gatewayOrderId;
    }

    public Long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
