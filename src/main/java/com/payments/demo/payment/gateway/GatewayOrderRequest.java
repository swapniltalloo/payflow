package com.payments.demo.payment.gateway;

import java.util.UUID;

/**
 * Input required by an external payment gateway to create an order.
 */
public record GatewayOrderRequest(
        UUID paymentId,
        Long amount,
        String currency
) {
}
