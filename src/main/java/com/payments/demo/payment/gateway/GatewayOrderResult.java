package com.payments.demo.payment.gateway;

/**
 * Identifier returned by an external payment gateway after order creation.
 */
public record GatewayOrderResult(
        String gateway,
        String gatewayOrderId
) {
}
