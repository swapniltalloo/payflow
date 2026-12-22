package com.payments.demo.payment.gateway;

/**
 * Port abstracting outbound order creation with an external payment gateway.
 */
public interface PaymentGateway {

    String gatewayName();

    GatewayOrderResult createOrder(GatewayOrderRequest request);

    GatewayRefundResult refund(GatewayRefundRequest request);
}
