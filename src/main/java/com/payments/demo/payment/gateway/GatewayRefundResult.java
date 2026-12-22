package com.payments.demo.payment.gateway;

/**
 * Result returned by an external payment gateway after initiating a refund.
 */
public record GatewayRefundResult(
        String gateway,
        String gatewayRefundId
) {
}
