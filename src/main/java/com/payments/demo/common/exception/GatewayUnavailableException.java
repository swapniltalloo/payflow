package com.payments.demo.common.exception;

/**
 * Thrown when an outbound payment gateway call fails or its circuit breaker is open.
 */
public class GatewayUnavailableException extends RuntimeException {

    public GatewayUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
