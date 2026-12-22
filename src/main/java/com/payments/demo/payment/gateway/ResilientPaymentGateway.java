package com.payments.demo.payment.gateway;

import com.payments.demo.common.exception.GatewayCallBlockedException;
import com.payments.demo.common.exception.GatewayUnavailableException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * Decorates outbound {@link PaymentGateway} calls with a Resilience4j circuit breaker so gateway
 * outages fail fast instead of exhausting worker threads.
 */
@Primary
@Service
public class ResilientPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(ResilientPaymentGateway.class);

    private final PaymentGateway delegate;

    public ResilientPaymentGateway(@Qualifier("mockGatewayAdapter") PaymentGateway delegate) {
        this.delegate = delegate;
    }

    @Override
    public String gatewayName() {
        return delegate.gatewayName();
    }

    @Override
    @CircuitBreaker(name = "paymentGateway", fallbackMethod = "createOrderFallback")
    public GatewayOrderResult createOrder(GatewayOrderRequest request) {
        return delegate.createOrder(request);
    }

    @Override
    @CircuitBreaker(name = "paymentGateway", fallbackMethod = "refundFallback")
    public GatewayRefundResult refund(GatewayRefundRequest request) {
        return delegate.refund(request);
    }

    @SuppressWarnings("unused")
    private GatewayOrderResult createOrderFallback(GatewayOrderRequest request, Throwable ex) {
        throw translateGatewayFailure("payment " + request.paymentId(), ex);
    }

    @SuppressWarnings("unused")
    private GatewayRefundResult refundFallback(GatewayRefundRequest request, Throwable ex) {
        throw translateGatewayFailure("refund " + request.refundId(), ex);
    }

    private GatewayUnavailableException translateGatewayFailure(String target, Throwable ex) {
        if (ex instanceof CallNotPermittedException) {
            log.warn("Payment gateway circuit breaker is OPEN for {}", target);
            return new GatewayCallBlockedException(
                    "Payment gateway is temporarily unavailable (circuit breaker open)",
                    ex
            );
        }
        log.warn("Payment gateway call failed for {}: {}", target, ex.getMessage());
        return new GatewayUnavailableException(
                "Payment gateway call failed: " + ex.getMessage(),
                ex
        );
    }
}
