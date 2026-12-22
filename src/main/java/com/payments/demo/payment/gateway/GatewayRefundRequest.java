package com.payments.demo.payment.gateway;

import java.util.UUID;

/**
 * Outbound request sent to an external payment gateway to refund a payment.
 */
public record GatewayRefundRequest(
        UUID refundId,
        UUID paymentId,
        String gatewayOrderId,
        Long amount,
        String currency
) {
}
