package com.payments.demo.refund.api;

import com.payments.demo.refund.domain.Refund;
import com.payments.demo.refund.domain.RefundStatus;

import java.time.Instant;
import java.util.UUID;

/**
 * Public API representation of a refund.
 */
public record RefundResponse(
        UUID id,
        UUID paymentId,
        UUID merchantId,
        Long amount,
        String currency,
        RefundStatus status,
        String idempotencyKey,
        String gateway,
        String gatewayRefundId,
        String reason,
        String failureReason,
        Instant createdAt,
        Instant updatedAt
) {
    public static RefundResponse from(Refund refund) {
        return new RefundResponse(
                refund.getId(),
                refund.getPaymentId(),
                refund.getMerchantId(),
                refund.getAmount(),
                refund.getCurrency(),
                refund.getStatus(),
                refund.getIdempotencyKey(),
                refund.getGateway(),
                refund.getGatewayRefundId(),
                refund.getReason(),
                refund.getFailureReason(),
                refund.getCreatedAt(),
                refund.getUpdatedAt()
        );
    }
}
