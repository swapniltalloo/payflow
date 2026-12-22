package com.payments.demo.common.exception;

/** The circuit breaker rejected the request before the gateway adapter ran. */
public final class GatewayCallBlockedException extends GatewayUnavailableException {
    public GatewayCallBlockedException(String message, Throwable cause) {
        super(message, cause);
    }
}
