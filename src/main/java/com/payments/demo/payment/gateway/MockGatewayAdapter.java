package com.payments.demo.payment.gateway;

import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Test-mode gateway adapter generating deterministic-format order IDs without real network calls.
 */
@Component
public class MockGatewayAdapter implements PaymentGateway {

    public static final String GATEWAY_NAME = "mock";

    @Override
    public String gatewayName() {
        return GATEWAY_NAME;
    }

    @Override
    public GatewayOrderResult createOrder(GatewayOrderRequest request) {
        String orderId = "gw_ord_" + UUID.randomUUID().toString().replace("-", "");
        return new GatewayOrderResult(GATEWAY_NAME, orderId);
    }

    @Override
    public GatewayRefundResult refund(GatewayRefundRequest request) {
        String refundId = "gw_ref_" + UUID.randomUUID().toString().replace("-", "");
        return new GatewayRefundResult(GATEWAY_NAME, refundId);
    }
}
