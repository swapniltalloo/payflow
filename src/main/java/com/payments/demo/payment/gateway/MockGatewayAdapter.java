package com.payments.demo.payment.gateway;

import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Test-mode gateway adapter without real network calls. IDs are derived from our own IDs, so
 * repeated calls are idempotent as {@link PaymentGateway} requires.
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
        String orderId = "gw_ord_" + compact(request.paymentId());
        return new GatewayOrderResult(GATEWAY_NAME, orderId);
    }

    @Override
    public GatewayRefundResult refund(GatewayRefundRequest request) {
        String refundId = "gw_ref_" + compact(request.refundId());
        return new GatewayRefundResult(GATEWAY_NAME, refundId);
    }

    private static String compact(UUID id) {
        return id.toString().replace("-", "");
    }
}
