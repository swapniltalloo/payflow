package com.payments.demo.common.exception;

/**
 * Thrown when an operation is invalid for the resource's current lifecycle state.
 */
public class InvalidPaymentStateException extends RuntimeException {

    public InvalidPaymentStateException(String message) {
        super(message);
    }
}
