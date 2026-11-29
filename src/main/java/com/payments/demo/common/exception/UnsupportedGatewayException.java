package com.payments.demo.common.exception;

/**
 * Thrown when a request targets a payment gateway that is not configured.
 */
public class UnsupportedGatewayException extends RuntimeException {

    public UnsupportedGatewayException(String message) {
        super(message);
    }
}
