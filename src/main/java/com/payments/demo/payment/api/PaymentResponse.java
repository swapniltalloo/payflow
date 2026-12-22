package com.payments.demo.payment.api;

import com.payments.demo.payment.domain.Payment;
import com.payments.demo.payment.domain.PaymentStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * Public API representation of a payment.
 */
public record PaymentResponse(
        UUID id,
        UUID merchantId,
        Long amount,
        Long refundedAmount,
        String currency,
        PaymentStatus status,
        String idempotencyKey,
        String gateway,
        String gatewayOrderId,
        Instant createdAt,
        Instant updatedAt
) {
    public PaymentResponse(
            UUID id,
            UUID merchantId,
            Long amount,
            String currency,
            PaymentStatus status,
            String idempotencyKey,
            Instant createdAt,
            Instant updatedAt
    ) {
        this(id, merchantId, amount, 0L, currency, status, idempotencyKey, null, null, createdAt, updatedAt);
    }

    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(
                payment.getId(),
                payment.getMerchantId(),
                payment.getAmount(),
                payment.getRefundedAmount(),
                payment.getCurrency(),
                payment.getStatus(),
                payment.getIdempotencyKey(),
                payment.getGateway(),
                payment.getGatewayOrderId(),
                payment.getCreatedAt(),
                payment.getUpdatedAt()
        );
    }
}
