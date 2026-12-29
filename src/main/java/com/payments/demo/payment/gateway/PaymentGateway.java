package com.payments.demo.payment.gateway;

/**
 * Port abstracting outbound calls to an external payment gateway.
 *
 * <p>Both calls must be idempotent: repeating a request with the same {@code paymentId} or
 * {@code refundId} returns the original result instead of creating a second order or moving money
 * twice. A real adapter does this by sending that ID as the provider's idempotency key. Retries
 * and {@code RefundRecoveryJob} depend on this guarantee.
 */
public interface PaymentGateway {

    String gatewayName();

    GatewayOrderResult createOrder(GatewayOrderRequest request);

    GatewayRefundResult refund(GatewayRefundRequest request);
}
